package dispatcher.sim.runner;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.sim.traffic.Passenger;

public class RunnerLobbyTest {

    // One car. First someone at floor 20 -> 30 (r-00001, at 30 s) sends the car away; while it is busy,
    // 5 single 80 kg passengers press at floor 1 within 4 s (r-00002 .. r-00006), all going up.
    // So all 5 are booked for the car's lobby visit before it gets there.
    private static List<Passenger> rushOfFive() {
        List<Passenger> ps = new ArrayList<>();
        ps.add(new Passenger(1, 20, 30, 0.5, 80.0));
        for (int i = 0; i < 5; i++) ps.add(new Passenger(1, 1, 10 + i, 1.0 + i / 60.0, 80.0));
        return ps;
    }

    @Test
    void theLobbyLineTakesWhoFitsInPressOrder() {
        Runner runner = new Runner(40);
        runner.setFixedSearchSeconds(0.0);
        PlanEvaluation truth = runner.run(rushOfFive());

        assertEquals(6, truth.getDeliveryWaits().size());       // everyone gets there
        assertTrue(runner.getMaxLoadKg() <= 240.0 + 1e-9);       // never more than 3 parties inside
        assertEquals(0, runner.getStepOuts());
        // the two who pressed last ride on a later trip: they wait longer than the first three
        double latestOfFirstThree = Math.max(truth.getPickupWaits().get("r-00002"),
                Math.max(truth.getPickupWaits().get("r-00003"), truth.getPickupWaits().get("r-00004")));
        assertTrue(truth.getPickupWaits().get("r-00005") > latestOfFirstThree + 30);
        assertTrue(truth.getPickupWaits().get("r-00006") > latestOfFirstThree + 30);
    }

    @Test
    void withoutTheLineEveryoneBookedSqueezesInAtOnce() {
        Runner runner = new Runner(40);
        runner.setFixedSearchSeconds(0.0);
        runner.setLobbyQueues(false);
        PlanEvaluation truth = runner.run(rushOfFive());

        assertEquals(6, truth.getDeliveryWaits().size());
        assertTrue(runner.getMaxLoadKg() > 240.0 + 1e-9);        // more than 3 inside: the plan broke its own cap
    }

    @Test
    void lobbyFloorsAreTheGroundFloorAndTheTransferFloors() {
        assertEquals(Set.of(1), Runner.lobbyFloors(0, 1, 40));      // one-sector building: ground floor only
        assertEquals(Set.of(1, 40), Runner.lobbyFloors(0, 5, 40));  // tower bottom sector: ground + floor 40
        assertEquals(Set.of(1, 41), Runner.lobbyFloors(2, 5, 41));  // middle sector: both transfer floors
        assertEquals(Set.of(1), Runner.lobbyFloors(4, 5, 41));      // top sector: only the one below it
    }
}
