package dispatcher.experiments;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dispatcher.sim.runner.Runner;

/**
 * Runs one experiment run on its own daemon thread and stops it after a time limit (shared by the harnesses).
 * status: ok / timeout (hit the limit; the thread is interrupted, so its searches stop) /
 *         livelock (the Runner saw refusals over and over with nobody arriving) / error (anything else)
 */
final class TimedRun {
    private TimedRun() { }

    record Outcome<T>(String status, T value, double realSeconds) { }

    static <T> Outcome<T> run(Callable<T> work, long limitSeconds) throws InterruptedException {
        FutureTask<T> task = new FutureTask<>(work);
        Thread t = new Thread(task, "experiment-run");
        t.setDaemon(true);                 // an abandoned run can never keep the program alive
        long t0 = System.nanoTime();
        t.start();
        try {
            T value = task.get(limitSeconds, TimeUnit.SECONDS);
            return new Outcome<>("ok", value, seconds(t0));
        } catch (TimeoutException tooSlow) {
            task.cancel(true);             // interrupts the thread: its searches stop at once
            t.join(30_000);                // give it a moment to wind down
            return new Outcome<>("timeout", null, limitSeconds);
        } catch (ExecutionException crashed) {
            if (crashed.getCause() instanceof Runner.LivelockException) {
                return new Outcome<>("livelock", null, seconds(t0));
            }
            System.err.println("run failed: " + crashed.getCause());
            return new Outcome<>("error", null, seconds(t0));
        }
    }

    private static double seconds(long t0) {
        return (System.nanoTime() - t0) / 1e9;
    }
}
