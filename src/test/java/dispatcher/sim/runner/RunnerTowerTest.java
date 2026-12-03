package dispatcher.sim.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import dispatcher.building.Building;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.scenario.ScenarioFile;
import dispatcher.sim.traffic.Knot;
import dispatcher.sim.traffic.Passenger;
import dispatcher.sim.traffic.TrafficType;

// The Runner with buildings and sectors (tower transfers). Tree search only: LOOK is waiting on a fix.
class RunnerTowerTest {

    // A one-sector building must give exactly what the old Runner(floors, cars) gave
    @Test
    void smallBuildingMatchesTheOldRunner() throws Exception {
        List<Passenger> ps = ScenarioFile.load(Path.of("scenarios", "demo-small.json")).passengers();

        PlanEvaluation viaBuilding = new Runner(Building.SMALL).run(ps, false);
        PlanEvaluation old = new Runner(Building.SMALL.floors(), Building.SMALL.cars()).run(ps, false);

        assertEquals(ps.size(), viaBuilding.getDeliveryWaits().size());
        assertEquals(old.getDeliveryWaits().keySet(), viaBuilding.getDeliveryWaits().keySet());
        // Not exactly equal: the brain adds the search's real (measured) time to its clock,
        // so two runs differ by microseconds. Same plan = same times within a millisecond.
        for (String id : old.getDeliveryWaits().keySet()) {
            assertEquals(old.getPickupWaits().get(id), viaBuilding.getPickupWaits().get(id), 1e-3, id + " wait");
            assertEquals(old.getDeliveryWaits().get(id), viaBuilding.getDeliveryWaits().get(id), 1e-3, id + " journey");
        }
    }

    // demo-tower: 7 passengers, 0 to 2 transfers each = 13 rides, all delivered
    @Test
    void demoTowerDeliversEveryRide() throws Exception {
        List<Passenger> ps = ScenarioFile.load(Path.of("scenarios", "demo-tower.json")).passengers();

        PlanEvaluation rides = new Runner(Building.TOWER).run(ps, false);

        assertEquals(13, rides.getDeliveryWaits().size());
        assertEquals(13, rides.getPickupWaits().size());
        for (String id : rides.getDeliveryWaits().keySet()) {
            double wait = rides.getPickupWaits().get(id);
            double journey = rides.getDeliveryWaits().get(id);
            assertTrue(wait >= 0, id + " has a negative wait");
            assertTrue(journey > wait, id + " arrives before it is picked up");
        }
    }

    // A generated tower scenario with transfers: every ride that was picked up is also delivered
    @Test
    void generatedTowerScenarioFinishesEveryRide() {
        List<Knot> knots = List.of(new Knot(0, 2), new Knot(2, 4));
        List<Passenger> ps = ScenarioFile.generate("t", Building.TOWER, 5, TrafficType.MIXED, knots, 3).passengers();

        Runner runner = new Runner(Building.TOWER);
        PlanEvaluation rides = runner.run(ps, false);

        assertTrue(rides.getDeliveryWaits().size() >= ps.size(), "fewer rides than passengers");
        assertEquals(rides.getPickupWaits().keySet(), rides.getDeliveryWaits().keySet(),
                "some rides were picked up but never delivered");
    }
}
