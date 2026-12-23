package dispatcher.dispatch.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Status;
import dispatcher.dispatch.eval.Stop;

/**
 * Branch and bound must pick exactly the route the full search picks, only faster.
 * Random cases: up to 2 riders already inside and up to 3 waiting (capacity 3), on 20 floors.
 */
public class SearchPruningTest {

    private static List<Request> randomCase(Random rnd) {
        List<Request> requests = new ArrayList<>();
        int riders = rnd.nextInt(3);           // 0-2 inside
        int waiting = 1 + rnd.nextInt(3);      // 1-3 waiting (small enough for the full search to be quick)
        int id = 0;
        for (int i = 0; i < riders; i++) {
            int from = 1 + rnd.nextInt(20), to;
            do { to = 1 + rnd.nextInt(20); } while (to == from);
            Request r = new Request("r" + (id++), from, to, rnd.nextDouble() * 60);
            r.setStatus(Status.BOARDED);
            requests.add(r);
        }
        for (int i = 0; i < waiting; i++) {
            int from = 1 + rnd.nextInt(20), to;
            do { to = 1 + rnd.nextInt(20); } while (to == from);
            requests.add(new Request("r" + (id++), from, to, 60 + rnd.nextDouble() * 30));
        }
        return requests;
    }

    private static List<Integer> floors(List<Stop> route) {
        List<Integer> out = new ArrayList<>();
        for (Stop s : route) out.add(s.getFloor());
        return out;
    }

    @Test
    void pruningPicksTheSameRouteAsTheFullSearch() {
        Random rnd = new Random(7);
        long leavesFull = 0, leavesPruned = 0;
        for (int i = 0; i < 300; i++) {
            List<Request> requests = randomCase(rnd);
            int start = 1 + rnd.nextInt(20);

            Search full = new Search(20);
            full.setPruning(false);
            List<Stop> a = full.searchBestroute(requests, start, 90.0);

            Search fast = new Search(20);
            List<Stop> b = fast.searchBestroute(requests, start, 90.0);

            // a case may have no valid route (4 riders' worth can't fit): then neither finds one
            if (a == null) {
                assertEquals(null, b, "case " + i);
                continue;
            }
            assertNotNull(b, "case " + i);
            assertEquals(full.getBestScore(), fast.getBestScore(), 1e-9, "case " + i);
            assertEquals(floors(a), floors(b), "case " + i);

            // with the full search's own answer as the hint, the answer stays the same too
            Search hinted = new Search(20);
            List<Stop> c = hinted.searchBestroute(requests, start, 90.0, Double.MAX_VALUE, a);
            assertEquals(floors(a), floors(c), "case " + i + " (hint)");

            leavesFull += full.getLeaves();
            leavesPruned += fast.getLeaves();
        }
        assertTrue(leavesPruned < leavesFull, "pruning should score fewer complete routes");
        System.out.println("complete routes scored: full " + leavesFull + ", with pruning " + leavesPruned);
    }
}
