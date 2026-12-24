package dispatcher.sim.live;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import dispatcher.devices.elevator.LoadSensor;

/** The live run's people: same overload rules as Runner (630 kg, newcomers step out, never empty the car). */
class CarLoadsTest {

    @Test
    void underTheRatingNobodySteppedOut() {
        CarLoads loads = new CarLoads();
        loads.board("A1", "p1", 300);
        loads.board("A1", "p2", 300);

        LoadSensor.Reading r = loads.doorsClosing("A1");

        assertEquals(600.0, r.loadKg(), 1e-9);
        assertNull(r.peakKg());                  // no overload: no peak
        assertEquals(0, r.steppedOut());
        assertEquals(2, loads.parties("A1"));
        assertEquals(600.0, loads.loadKg("A1"), 1e-9);
    }

    @Test
    void aNewcomerStepsOutWhenTheCarIsOver() {
        CarLoads loads = new CarLoads();
        loads.board("A1", "x", 500);
        loads.doorsClosing("A1");                // x rode off earlier: accepted, not a newcomer any more
        loads.board("A1", "y", 200);             // 700 kg now: over 630

        LoadSensor.Reading r = loads.doorsClosing("A1");

        assertEquals(500.0, r.loadKg(), 1e-9);   // y stepped out, x (already inside) stays
        assertEquals(700.0, r.peakKg(), 1e-9);   // the load before anyone stepped out
        assertEquals(1, r.steppedOut());
        assertEquals(1, loads.parties("A1"));
    }

    @Test
    void oneHeavyPartyAloneStillRides() {
        CarLoads loads = new CarLoads();
        loads.board("A1", "heavy", 800);         // alone: never empty the car, or it could never ride

        LoadSensor.Reading r = loads.doorsClosing("A1");

        assertEquals(800.0, r.loadKg(), 1e-9);
        assertEquals(800.0, r.peakKg(), 1e-9);   // over the rating: the alarm is reported, nobody to step out
        assertEquals(0, r.steppedOut());
        assertEquals(1, loads.parties("A1"));
    }

    @Test
    void severalStepOutOneByOneUntilItFits() {
        CarLoads loads = new CarLoads();
        loads.board("A1", "a", 400);
        loads.board("A1", "b", 400);
        loads.board("A1", "c", 400);             // 1200 kg: two must go, one may stay (a party never empties the car)

        LoadSensor.Reading r = loads.doorsClosing("A1");

        assertEquals(1200.0, r.peakKg(), 1e-9);
        assertEquals(2, r.steppedOut());
        assertEquals(400.0, r.loadKg(), 1e-9);
        assertEquals(1, loads.parties("A1"));
    }

    @Test
    void alightingFreesTheWeightAndCarsAreIndependent() {
        CarLoads loads = new CarLoads();
        loads.board("A1", "p1", 300);
        loads.board("B1", "p2", 100);
        loads.doorsClosing("A1");
        loads.doorsClosing("B1");

        loads.alight("A1", "p1");

        assertEquals(0.0, loads.loadKg("A1"), 1e-9);
        assertEquals(0, loads.parties("A1"));
        assertEquals(100.0, loads.loadKg("B1"), 1e-9);   // the other car is untouched
        assertEquals(0.0, loads.loadKg("C1"), 1e-9);     // a car nobody boarded
    }

    @Test
    void aPassengerLearnsAtTheClosingWhetherTheyAreStillInside() throws Exception {
        CarLoads loads = new CarLoads();
        loads.board("A1", "x", 500);
        loads.doorsClosing("A1");
        int seen = loads.board("A1", "y", 200);  // the closing count when y got on

        CompletableFuture<Boolean> stillIn = CompletableFuture.supplyAsync(() -> {
            try {
                return loads.awaitClosing("A1", "y", seen);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        Thread.sleep(100);
        assertFalse(stillIn.isDone());           // the doors have not closed yet: y is still waiting

        loads.doorsClosing("A1");                // over the rating: y steps out

        assertFalse(stillIn.get(5, TimeUnit.SECONDS));
    }

    @Test
    void aPassengerWhoStaysIsToldSo() throws Exception {
        CarLoads loads = new CarLoads();
        int seen = loads.board("A1", "p1", 100);
        loads.doorsClosing("A1");                // the closing happened before p1 even asked: no waiting

        assertTrue(loads.awaitClosing("A1", "p1", seen));
    }
}
