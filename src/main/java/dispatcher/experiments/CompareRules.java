package dispatcher.experiments;

import static java.nio.file.StandardOpenOption.APPEND;
import static java.nio.file.StandardOpenOption.CREATE;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dispatcher.building.Building;
import dispatcher.dispatch.eval.LoadModel;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.scenario.ScenarioFile;
import dispatcher.sim.runner.Runner;
import dispatcher.sim.traffic.Knot;
import dispatcher.sim.traffic.Passenger;
import dispatcher.sim.traffic.TrafficType;

/**
 * Long experiment: the brain's capacity rules on the SAME passengers, many seeds, calm to saturated loads.
 * Rules: the old 3-request rule, the weight rule at 99 %, and that plus the stepped-out kg on the re-press.
 * Cars report their true load and overloads in all of them (bypass when full, overload floors, priority).
 * status: ok / timeout / skipped (timed out on an earlier seed) / livelock (refused again and again) / error
 * MCTS, immediate mode, with the normal time budget (what would really run). Reality: 630 kg cars, step-outs.
 * Every finished run appends one CSV row and flushes, so stopping it halfway loses nothing.
 *
 * Run (from the repo root, after  mvn package):
 *   java -cp target\alpha-destination-dispatcher-1.0-SNAPSHOT.jar dispatcher.experiments.CompareRules [seeds] [limitSeconds] [file.csv] [preset]
 *   defaults: 20 seeds, 300 s per run, compare-rules.csv, the full capacity-rule sweep
 *   preset "lobby": only the lobby rush, booked lobby queue off vs on (see applyPreset)
 *   preset "search": our search against the LOOK baseline on the same passengers
 */
public class CompareRules {

    // ---------- what to sweep: edit here ----------
    private static final int MINUTES = 60;
    private static TrafficType[] TRAFFIC = {TrafficType.MIXED, TrafficType.UP_PEAK};
    private static final Map<Building, double[]> LAMBDAS = new LinkedHashMap<>();   // parties per minute (constant)
    // All with cars reporting their load and overloads (bypass when full, overload floors, priority re-press)
    // look: the LOOK baseline (DirectionalSearch) instead of our search
    private record Rule(LoadModel model, boolean attachSteppedOutWeight, boolean lobbyQueues, boolean look) {
        Rule(LoadModel model, boolean attachSteppedOutWeight, boolean lobbyQueues) {
            this(model, attachSteppedOutWeight, lobbyQueues, false);
        }
    }
    private static final Map<String, Rule> RULES = new LinkedHashMap<>();
    static {
        // default sweep: the capacity rules (lobby queues on in all of them)
        LAMBDAS.put(Building.SMALL,  new double[] {1, 2, 3, 4});    // calm -> about saturated (MIXED)
        LAMBDAS.put(Building.MEDIUM, new double[] {2, 4, 6, 8});
        RULES.put("requests3", new Rule(LoadModel.DEFAULT, false, true));
        RULES.put("weight99", new Rule(LoadModel.weight(630, 0.99), false, true));
        RULES.put("weight99+kg", new Rule(LoadModel.weight(630, 0.99), true, true));   // re-press also gets the stepped-out kg
    }

    // Preset "lobby": only the lobby rush at and past saturation, booked lobby queue off vs on (3-request rule).
    // Analyse with the OFF row as the base:  python analyze_rules.py compare-lobby.csv nolobby
    // Preset "lobbyonly": the same loads with only the booked-queue version (the one we would deploy).
    // Preset "slots": the lobby queue with the plain party cap (base) against the same with weighted slots, where a refused
    // party's known weight counts several slots. Analyse with the base:  python analyze_rules.py compare-slots.csv base
    private static void applyPreset(String name) {
        if (name.equals("search")) {
            // our search against the LOOK baseline, same passengers, same rules, both traffic types
            RULES.clear();
            RULES.put("search", new Rule(LoadModel.DEFAULT, false, true, false));
            RULES.put("look", new Rule(LoadModel.DEFAULT, false, true, true));
            return;
        }
        if (!name.equals("lobby") && !name.equals("lobbyonly") && !name.equals("slots")) {
            throw new IllegalArgumentException("unknown preset: " + name + " (try: search, lobby, lobbyonly, slots)");
        }
        TRAFFIC = new TrafficType[] {TrafficType.UP_PEAK};
        LAMBDAS.clear();
        RULES.clear();
        if (name.equals("slots")) {
            LAMBDAS.put(Building.SMALL,  new double[] {4, 5});    // where refusals happen at all
            LAMBDAS.put(Building.MEDIUM, new double[] {6});
            RULES.put("base", new Rule(LoadModel.DEFAULT, false, true));
            RULES.put("slots", new Rule(LoadModel.requests(3, 630), true, true));
            return;
        }
        LAMBDAS.put(Building.SMALL,  new double[] {3, 4, 5});
        LAMBDAS.put(Building.MEDIUM, new double[] {4, 6, 8});
        if (name.equals("lobby")) RULES.put("nolobby", new Rule(LoadModel.DEFAULT, false, false));
        RULES.put("lobby", new Rule(LoadModel.DEFAULT, false, true));
    }
    // Every decision costs the sim the real time its search took (searches are milliseconds now),
    // and no search may take more than BUDGET_CAP_SECONDS of real time
    private static final Double FIXED_SEARCH_SECONDS = null;
    private static final double BUDGET_CAP_SECONDS = 1.0;

    private static final String HEADER = "seed,building,traffic,lambda,minutes,rule,status,passengers,delivered,"
            + "waitMean,waitMax,journeyMean,journeyMax,stepOuts,overweightChecks,overweightDepartures,weightReplans,"
            + "priorityMatches,realSeconds,searchTotalMs,searchMaxMs,overdueSearches,repeatRefusals";

    private record Result(String status, PlanEvaluation e, Runner r, double realSeconds) { }

    public static void main(String[] args) throws Exception {
        int seeds = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        long limitSeconds = args.length > 1 ? Long.parseLong(args[1]) : 300;
        Path out = Path.of(args.length > 2 ? args[2] : "compare-rules.csv");
        if (args.length > 3) applyPreset(args[3]);

        boolean newFile = !Files.exists(out);
        Set<String> blownUp = new HashSet<>();   // settings that already hit the limit: not worth retrying

        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(out, StandardCharsets.UTF_8, CREATE, APPEND))) {
            if (newFile) {
                csv.println(HEADER);
                csv.flush();
            }
            // seeds outermost: stopping early still leaves every setting covered, just with fewer seeds
            for (int seed = 1; seed <= seeds; seed++) {
                for (TrafficType traffic : TRAFFIC) {
                    for (var entry : LAMBDAS.entrySet()) {
                        Building b = entry.getKey();
                        for (double lambda : entry.getValue()) {
                            List<Passenger> ps = ScenarioFile.generate("cmp", b, MINUTES, traffic,
                                    List.of(new Knot(0, lambda)), seed).passengers();
                            for (var rule : RULES.entrySet()) {
                                String setting = b + "/" + traffic + "/" + lambda + "/" + rule.getKey();
                                Result res = blownUp.contains(setting)
                                        ? new Result("skipped", null, null, 0)
                                        : runOne(ps, b, rule.getValue(), limitSeconds);
                                if (res.status().equals("timeout")) blownUp.add(setting);

                                String line = row(seed, b, traffic, lambda, rule.getKey(), ps.size(), res);
                                csv.println(line);
                                csv.flush();                       // on disk now, whatever happens next
                                System.out.println(line);
                            }
                        }
                    }
                }
            }
        }
        System.out.println("done: " + out.toAbsolutePath());
    }

    // One scenario with one rule, on its own thread, stopped if it takes longer than limitSeconds
    private static Result runOne(List<Passenger> ps, Building b, Rule rule, long limitSeconds)
            throws InterruptedException {
        Runner runner = new Runner(b);
        runner.setLoadModel(rule.model());
        runner.setAttachSteppedOutWeight(rule.attachSteppedOutWeight());
        runner.setLobbyQueues(rule.lobbyQueues());
        runner.setFixedSearchSeconds(FIXED_SEARCH_SECONDS);
        runner.setBudgetCap(BUDGET_CAP_SECONDS);

        TimedRun.Outcome<PlanEvaluation> o = TimedRun.run(() -> runner.run(ps, rule.look()), limitSeconds);
        return new Result(o.status(), o.value(), o.value() == null ? null : runner, o.realSeconds());
    }

    private static String row(int seed, Building b, TrafficType traffic, double lambda, String rule, int passengers, Result r) {
        String head = String.format(Locale.ROOT, "%d,%s,%s,%.1f,%d,%s,%s,%d,", seed, b, traffic, lambda, MINUTES, rule, r.status(), passengers);
        if (r.e() == null) {
            return head + ",,,,,,,,,," + String.format(Locale.ROOT, "%.1f", r.realSeconds()) + ",,,,";
        }
        PlanEvaluation e = r.e();
        Runner x = r.r();
        return head + String.format(Locale.ROOT, "%d,%.2f,%.2f,%.2f,%.2f,%d,%d,%d,%d,%d,%.1f,%.1f,%.2f,%d,%d",
                e.getDeliveryWaits().size(),
                PlanScorer.pickupMean(e), PlanScorer.maxPickupWait(e),
                PlanScorer.deliveryMean(e), PlanScorer.maxDeliveryWait(e),
                x.getStepOuts(), x.getOverweightChecks(), x.getOverweightDepartures(), x.getWeightReplans(),
                x.getPriorityMatches(), r.realSeconds(), x.getTotalSearchMs(), x.getMaxSearchMs(),
                x.getOverdueSearches(), x.getRepeatRefusals());
    }
}
