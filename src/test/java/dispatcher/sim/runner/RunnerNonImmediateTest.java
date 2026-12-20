package dispatcher.sim.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import dispatcher.building.Building;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.scenario.ScenarioFile;
import dispatcher.sim.traffic.Knot;
import dispatcher.sim.traffic.Passenger;
import dispatcher.sim.traffic.TrafficType;

// Immediate vs non-immediate on the SAME passengers, accuracy only:
// no search cut-off (huge budget) and a fixed simulated search time, so real search speed changes nothing.
class RunnerNonImmediateTest {

    private static final double NO_CAP = 1e9;
    private static final double FIXED_SEARCH = 0.1;

    private PlanEvaluation run(List<Passenger> ps, Building building, boolean nonImmediate) {
        Runner r = new Runner(building);
        r.setNonImmediate(nonImmediate);
        r.setBudgetOverride(NO_CAP);
        r.setFixedSearchSeconds(FIXED_SEARCH);
        long t0 = System.nanoTime();
        PlanEvaluation e = r.run(ps, false);
        System.out.printf(Locale.ROOT,
                "%-14s %-7s rides %3d  wait mean %6.1f p-max %6.1f  journey mean %6.1f max %6.1f  search total %8.1f ms max %7.2f ms  (%.1f s real)%n",
                nonImmediate ? "non-immediate" : "immediate", building, e.getDeliveryWaits().size(),
                PlanScorer.pickupMean(e), PlanScorer.maxPickupWait(e),
                PlanScorer.deliveryMean(e), PlanScorer.maxDeliveryWait(e),
                r.getTotalSearchMs(), r.getMaxSearchMs(), (System.nanoTime() - t0) / 1e9);
        return e;
    }

    @Test
    void bothModesDeliverEveryoneAndPrintTheComparison() {
        List<Knot> knots = List.of(new Knot(0, 2), new Knot(3, 4));
        for (Building b : List.of(Building.SMALL, Building.MEDIUM)) {
            for (int seed = 1; seed <= 3; seed++) {
                List<Passenger> ps = ScenarioFile.generate("cmp", b, 6, TrafficType.MIXED, knots, seed).passengers();
                PlanEvaluation imm = run(ps, b, false);
                PlanEvaluation non = run(ps, b, true);
                assertEquals(ps.size(), imm.getDeliveryWaits().size(), "immediate lost someone");
                assertEquals(ps.size(), non.getDeliveryWaits().size(), "non-immediate lost someone");
            }
        }
    }
}
