package dispatcher.timing;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import dispatcher.dispatch.eval.Evaluator;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Stop;
import dispatcher.dispatch.search.Search;

/** Our physics and the group's elevators' physics: one setting, and the brain's predictions follow it. */
class PhysicsTest {

    @AfterEach
    void backToOurs() {
        Physics.use(Physics.Profile.OURS);   // the profile is global: never leave a test's choice behind
    }

    @Test
    void ourPhysicsIsTheTrapezoidModelAndEightSecondDoors() {
        Physics.use(Physics.Profile.OURS);
        double[] ours = new TravelModel().buildTravelTable(20);
        double[] table = Physics.travelTable(20);
        for (int i = 0; i < 20; i++) assertEquals(ours[i], table[i], 1e-12);
        assertEquals(8.0, Physics.dwellSeconds());
    }

    @Test
    void theContractsPhysicsIsFlatPerFloorWithThreeSecondDoors() {
        Physics.use(Physics.Profile.CONTRACT);
        double[] table = Physics.travelTable(10);
        assertEquals(10, table.length);
        assertEquals(0.0, table[0]);
        assertEquals(1.9, table[1], 1e-12);
        assertEquals(17.1, table[9], 1e-9);          // 9 floors
        assertEquals(3.0, Physics.dwellSeconds());
    }

    @Test
    void theProfileIsFoundByName() {
        assertEquals(Physics.Profile.CONTRACT, Physics.parse(" Contract "));
        assertEquals(Physics.Profile.OURS, Physics.parse("ours"));
        assertThrows(IllegalArgumentException.class, () -> Physics.parse("moon"));
    }

    @Test
    void thePlansTimesFollowTheProfile() {
        // one passenger, 3 -> 9, the car starts on floor 1 at time 0, the passenger pressed at time 0
        Request r = new Request("r1", 3, 9, 0.0);
        Stop pickup = new Stop(3, List.of(r), List.of());
        Stop drop = new Stop(9, List.of(), List.of(r));

        Physics.use(Physics.Profile.CONTRACT);
        PlanEvaluation e = new Evaluator(20).evaluate(List.of(pickup, drop), 1, 0.0);
        assertEquals(2 * 1.9, e.getPickupWaits().get("r1"), 1e-9);                  // 2 floors up to the pickup
        assertEquals(2 * 1.9 + 3.0 + 6 * 1.9, e.getDeliveryWaits().get("r1"), 1e-9); // doors 3 s, then 6 floors
    }

    @Test
    void theSearchStillFindsTheBestRouteWithTheContractsPhysics() {
        // two passengers going up: the best route picks the nearer one first, whatever the physics
        Physics.use(Physics.Profile.CONTRACT);
        Request near = new Request("near", 2, 10, 0.0);
        Request far = new Request("far", 15, 20, 0.0);
        List<Stop> route = new Search(20).searchBestroute(List.of(far, near), 1, 0.0);
        assertEquals(2, route.get(0).getFloor());
    }
}
