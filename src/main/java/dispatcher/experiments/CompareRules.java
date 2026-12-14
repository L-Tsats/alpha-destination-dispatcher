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
 *   java -cp target\alpha-destination-dispatcher-1.0-SNAPSHOT.jar dispatcher.experiments.CompareRules [seeds] [limitSeconds] [file.csv]
 *   defaults: 20 seeds, 300 s per run, compare-rules.csv
 */
public class CompareRules {

    // ---------- what to sweep: edit here ----------
    private static final int MINUTES = 60;
    private static final TrafficType[] TRAFFIC = {TrafficType.MIXED, TrafficType.UP_PEAK};
    private static final Map<Building, double[]> LAMBDAS = new LinkedHashMap<>();   // parties per minute (constant)
    static {
        LAMBDAS.put(Building.SMALL,  new double[] {1, 2, 3, 4});    // calm -> about saturated (MIXED)
        LAMBDAS.put(Building.MEDIUM, new double[] {2, 4, 6, 8});
    }
    // All with cars reporting their load and overloads (bypass when full, overload floors, priority re-press)
    private record Rule(LoadModel model, boolean attachSteppedOutWeight) { }
    private static final Map<String, Rule> RULES = new LinkedHashMap<>();
    static {
        RULES.put("requests3", new Rule(LoadModel.DEFAULT, false));
        RULES.put("weight99", new Rule(LoadModel.weight(630, 0.99), false));
        RULES.put("weight99+kg", new Rule(LoadModel.weight(630, 0.99), true));   // re-press also gets the stepped-out kg
    }
    private static final double FIXED_SEARCH_SECONDS = 0.1;   // simulated cost of every decision

    private static final String HEADER = "seed,building,traffic,lambda,minutes,rule,status,passengers,delivered,"
            + "waitMean,waitMax,journeyMean,journeyMax,stepOuts,overweightChecks,overweightDepartures,weightReplans,"
            + "priorityMatches,realSeconds,searchTotalMs,searchMaxMs";

    private record Result(String status, PlanEvaluation e, Runner r, double realSeconds) { }

    public static void main(String[] args) throws Exception {
        int seeds = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        long limitSeconds = args.length > 1 ? Long.parseLong(args[1]) : 300;
        Path out = Path.of(args.length > 2 ? args[2] : "compare-rules.csv");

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
        runner.setFixedSearchSeconds(FIXED_SEARCH_SECONDS);

        TimedRun.Outcome<PlanEvaluation> o = TimedRun.run(() -> runner.run(ps, false), limitSeconds);
        return new Result(o.status(), o.value(), o.value() == null ? null : runner, o.realSeconds());
    }

    private static String row(int seed, Building b, TrafficType traffic, double lambda, String rule, int passengers, Result r) {
        String head = String.format(Locale.ROOT, "%d,%s,%s,%.1f,%d,%s,%s,%d,", seed, b, traffic, lambda, MINUTES, rule, r.status(), passengers);
        if (r.e() == null) {
            return head + ",,,,,,,,,," + String.format(Locale.ROOT, "%.1f", r.realSeconds()) + ",,";
        }
        PlanEvaluation e = r.e();
        Runner x = r.r();
        return head + String.format(Locale.ROOT, "%d,%.2f,%.2f,%.2f,%.2f,%d,%d,%d,%d,%d,%.1f,%.1f,%.2f",
                e.getDeliveryWaits().size(),
                PlanScorer.pickupMean(e), PlanScorer.maxPickupWait(e),
                PlanScorer.deliveryMean(e), PlanScorer.maxDeliveryWait(e),
                x.getStepOuts(), x.getOverweightChecks(), x.getOverweightDepartures(), x.getWeightReplans(),
                x.getPriorityMatches(), r.realSeconds(), x.getTotalSearchMs(), x.getMaxSearchMs());
    }
}
