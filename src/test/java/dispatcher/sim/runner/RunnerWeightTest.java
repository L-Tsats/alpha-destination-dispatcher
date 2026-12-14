package dispatcher.sim.runner;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import dispatcher.dispatch.eval.LoadModel;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.sim.traffic.Passenger;

public class RunnerWeightTest {

    // One car. A 500 kg party boards at 3 (going to 20); while its doors are open a 200 kg party calls from 5 (to 10).
    // Before the car leaves 3, both look like ordinary parties, so the plan picks up at 5 on the way.
    private static List<Passenger> heavyThenLight() {
        return List.of(
            new Passenger(3, 3, 20, 1.00, 500.0),   // at 60 s
            new Passenger(1, 5, 10, 1.10, 200.0));  // at 66 s, while the car is at 3
    }

    @Test
    void theOldRuleIsRefusedOnceThenAvoidsTheOverloadFloor() {
        // Old rule: stops at 5 -> 700 kg -> the 200 kg party steps out and presses again.
        // The car reported the overload, so it won't come back to 5 while the 500 kg party is inside
        // (before this, it came back again and again: a livelock).
        Runner runner = new Runner(40);
        runner.setFixedSearchSeconds(0.0);
        PlanEvaluation truth = runner.run(heavyThenLight());

        assertEquals(1, runner.getStepOuts());
        assertEquals(1, runner.getPriorityMatches());          // its re-press was recognised
        assertEquals(2, truth.getDeliveryWaits().size());      // both get there
    }

    @Test
    void theWeightRuleSeesTheReadingAndPlansAgainBeforeGoingToFive() {
        Runner runner = new Runner(40);
        runner.setFixedSearchSeconds(0.0);
        runner.setLoadModel(LoadModel.weight(630, 0.95));
        PlanEvaluation truth = runner.run(heavyThenLight());

        assertTrue(runner.getWeightReplans() >= 1);            // the 500 kg reading broke "pick up at 5 next"
        assertEquals(0, runner.getStepOuts());                 // so nobody had to step out
        assertEquals(2, truth.getDeliveryWaits().size());
    }

    @Test
    void aBlindBrainLoopsAndTheRunnerSaysSo() {
        // No readings, no overload reports: the brain keeps sending the car back to the same refusal
        Runner runner = new Runner(40);
        runner.setFixedSearchSeconds(0.0);
        runner.setLoadModel(LoadModel.weight(630, 0.95));
        runner.setReportLoad(false);
        assertThrows(Runner.LivelockException.class, () -> runner.run(heavyThenLight()));
    }

    @Test
    void aFullCarDropsOffFirstEvenUnderTheOldRule() {
        // 520 kg is over 80% of 630: the car is FULL when it leaves 3, so its next stop must be a drop-off.
        // Without that, it would pick up at 5 (520 + 200 = 720 kg) and someone would step out.
        Runner runner = new Runner(40);
        runner.setFixedSearchSeconds(0.0);
        PlanEvaluation truth = runner.run(List.of(
            new Passenger(3, 3, 20, 1.00, 520.0),
            new Passenger(1, 5, 10, 1.10, 200.0)));

        assertEquals(0, runner.getStepOuts());
        assertTrue(runner.getWeightReplans() >= 1);            // the plan "5 next" was broken by the reading
        assertEquals(2, truth.getDeliveryWaits().size());
    }

    @Test
    void aBelowFullCarStillPicksUpOnTheWay() {
        // 400 kg is under the full line, and 400 + 150 fits: nothing special happens
        Runner runner = new Runner(40);
        runner.setFixedSearchSeconds(0.0);
        PlanEvaluation truth = runner.run(List.of(
            new Passenger(3, 3, 20, 1.00, 400.0),
            new Passenger(1, 5, 10, 1.10, 150.0)));

        assertEquals(0, runner.getStepOuts());
        assertEquals(0, runner.getWeightReplans());
        // the light party is dropped at 10 before the heavy one reaches 20
        assertTrue(truth.getDeliveryWaits().get("r-00002") < truth.getDeliveryWaits().get("r-00001"));
    }
}
