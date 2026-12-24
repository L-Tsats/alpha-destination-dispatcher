package dispatcher.sim.live;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import dispatcher.building.Building;

/**
 * The object the GUIs use, end to end: real brain over HTTP, real elevator threads, a simulated person.
 * Runs on port 18080 (not 8080), so a live run on the same computer doesn't clash with the test.
 * It takes about 20 s: the doors really stay open 8 s at each stop.
 */
class LiveSystemTest {
    private static final int PORT = 18080;

    @Test
    void aPressedRideIsServedAndTheCarsCanBeWatched() throws Exception {
        LiveSystem live = LiveSystem.start(Building.SMALL, List.of(), false, PORT);
        try {
            assertEquals(20, live.floors());
            assertEquals(List.of("A", "B"), live.carIds());
            assertEquals(1, live.car("A").floor());                        // every car starts on the ground floor
            assertEquals(0.0, live.car("A").loadKg(), 1e-9);
            assertThrows(IllegalArgumentException.class, () -> live.car("Z"));

            // bad presses are refused before anything is sent
            assertThrows(IllegalArgumentException.class, () -> live.press(1, 1, 80));     // same floor
            assertThrows(IllegalArgumentException.class, () -> live.press(1, 99, 80));    // no such floor
            assertThrows(IllegalArgumentException.class, () -> live.press(1, 3, 0));      // no weight

            // a good press: what the keypad shows, and which car to wait for
            var press = live.press(1, 3, 80);
            assertNotNull(press);
            assertTrue(press.screen().startsWith("Submitted!"), press.screen());
            assertTrue(live.carIds().contains(press.car()), "car " + press.car());
            assertEquals(3, press.typed());
            assertNotNull(press.requestId());

            // the person rides by themselves: wait (up to 90 s) until their trip is over
            long deadline = System.currentTimeMillis() + 90_000;
            String status = "";
            while (System.currentTimeMillis() < deadline) {
                var trips = live.trips();
                if (!trips.isEmpty()) status = trips.get(0).status();
                if (status.equals("arrived")) break;
                Thread.sleep(250);
            }
            assertEquals("arrived", status);
            assertEquals(0, live.steppedOut());                            // 80 kg: nothing to step out for

            var trip = live.trips().get(0);
            assertEquals(1, trip.from());
            assertEquals(3, trip.to());
            assertTrue(trip.journeySeconds() > 0);
            assertEquals(0.0, live.car(press.car()).loadKg(), 1e-9);       // they got out again
        } finally {
            live.stop();
        }
    }
}
