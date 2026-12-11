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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dispatcher.building.Building;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.scenario.ScenarioFile;
import dispatcher.sim.runner.Runner;
import dispatcher.sim.traffic.Knot;
import dispatcher.sim.traffic.Passenger;
import dispatcher.sim.traffic.TrafficType;

/**
 * Long experiment: immediate vs non-immediate on the SAME passengers, many seeds, rising loads,
 * longer scenarios. Accuracy only: no search cut-off, fixed simulated search time.
 * Every finished run appends one CSV row and flushes, so stopping it halfway loses nothing.
 *
 * Run (from the repo root, after  mvn package -DskipTests):
 *   java -cp target\alpha-destination-dispatcher-1.0-SNAPSHOT.jar dispatcher.experiments.CompareModes [seeds] [limitSeconds] [file.csv]
 *   defaults: 20 seeds, 300 s per run, compare-modes.csv
 */
public class CompareModes {

    // ---------- what to sweep: edit here ----------
    private static final int[] MINUTES = {10, 30};                       // scenario lengths
    private static final Map<Building, double[]> LAMBDAS = new LinkedHashMap<>();   // passengers per minute (constant)
    static {
        LAMBDAS.put(Building.SMALL,  new double[] {1, 2, 3, 4, 6});
        LAMBDAS.put(Building.MEDIUM, new double[] {2, 4, 6, 8, 12});
    }
    private static final double FIXED_SEARCH_SECONDS = 0.1;   // simulated cost of every decision
    private static final double NO_CAP = 1e9;                  // search budget: never cut off

    private static final String HEADER = "seed,building,lambda,minutes,mode,status,passengers,delivered,"
            + "waitMean,waitMax,journeyMean,journeyMax,realSeconds,searchTotalMs,searchMaxMs,maxPending";

    // status: ok / timeout (hit the per-run limit) / skipped (same setting timed out on an earlier seed) / error
    private record Result(String status, PlanEvaluation e, double realSeconds,
                          double searchTotalMs, double searchMaxMs, int maxPending) { }

    public static void main(String[] args) throws Exception {
        int seeds = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        long limitSeconds = args.length > 1 ? Long.parseLong(args[1]) : 300;
        Path out = Path.of(args.length > 2 ? args[2] : "compare-modes.csv");

        boolean newFile = !Files.exists(out);
        Set<String> blownUp = new HashSet<>();   // settings that already hit the limit: not worth retrying

        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(out, StandardCharsets.UTF_8, CREATE, APPEND))) {
            if (newFile) {
                csv.println(HEADER);
                csv.flush();
            }
            // seeds outermost: stopping early still leaves every load covered, just with fewer seeds
            for (int seed = 1; seed <= seeds; seed++) {
                for (int minutes : MINUTES) {
                    for (var entry : LAMBDAS.entrySet()) {
                        Building b = entry.getKey();
                        for (double lambda : entry.getValue()) {
                            List<Passenger> ps = ScenarioFile.generate("cmp", b, minutes, TrafficType.MIXED,
                                    List.of(new Knot(0, lambda)), seed).passengers();
                            for (boolean nonImmediate : new boolean[] {false, true}) {
                                String mode = nonImmediate ? "non-immediate" : "immediate";
                                String setting = b + "/" + lambda + "/" + minutes + "/" + mode;

                                Result res = blownUp.contains(setting)
                                        ? new Result("skipped", null, 0, 0, 0, 0)
                                        : runOne(ps, b, nonImmediate, limitSeconds);
                                if (res.status().equals("timeout")) blownUp.add(setting);

                                String line = row(seed, b, lambda, minutes, mode, ps.size(), res);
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

    // One scenario in one mode, on its own thread, stopped if it takes longer than limitSeconds
    private static Result runOne(List<Passenger> ps, Building b, boolean nonImmediate, long limitSeconds)
            throws InterruptedException {
        Runner runner = new Runner(b);
        runner.setNonImmediate(nonImmediate);
        runner.setBudgetOverride(NO_CAP);
        runner.setFixedSearchSeconds(FIXED_SEARCH_SECONDS);

        FutureTask<PlanEvaluation> task = new FutureTask<>(() -> runner.run(ps, false));
        Thread t = new Thread(task, "experiment-run");
        t.setDaemon(true);                 // an abandoned run can never keep the program alive
        long t0 = System.nanoTime();
        t.start();
        try {
            PlanEvaluation e = task.get(limitSeconds, TimeUnit.SECONDS);
            double real = (System.nanoTime() - t0) / 1e9;
            return new Result("ok", e, real, runner.getTotalSearchMs(), runner.getMaxSearchMs(), runner.getMaxPending());
        } catch (TimeoutException tooSlow) {
            task.cancel(true);             // interrupts the thread: its searches stop at once
            t.join(30_000);                // give it a moment to wind down
            return new Result("timeout", null, limitSeconds, 0, 0, 0);
        } catch (ExecutionException crashed) {
            System.err.println("run failed: " + crashed.getCause());
            return new Result("error", null, (System.nanoTime() - t0) / 1e9, 0, 0, 0);
        }
    }

    private static String row(int seed, Building b, double lambda, int minutes, String mode, int passengers, Result r) {
        String head = String.format(Locale.ROOT, "%d,%s,%.1f,%d,%s,%s,%d,", seed, b, lambda, minutes, mode, r.status(), passengers);
        if (r.e() == null) {
            return head + ",,,,," + String.format(Locale.ROOT, "%.1f", r.realSeconds()) + ",,,";
        }
        PlanEvaluation e = r.e();
        return head + String.format(Locale.ROOT, "%d,%.2f,%.2f,%.2f,%.2f,%.1f,%.1f,%.2f,%d",
                e.getDeliveryWaits().size(),
                PlanScorer.pickupMean(e), PlanScorer.maxPickupWait(e),
                PlanScorer.deliveryMean(e), PlanScorer.maxDeliveryWait(e),
                r.realSeconds(), r.searchTotalMs(), r.searchMaxMs(), r.maxPending());
    }
}
