package dispatcher.devices.elevator;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import dispatcher.api.BrainApiClient;
import dispatcher.api.BrainServer;
import dispatcher.api.EventSender;
import dispatcher.api.dto.ElevatorEvent;
import dispatcher.api.dto.PassengerRequest;

// End-to-end over real HTTP, in real time (takes about 25 s)
class ElevatorControllerTest {

    @Test
    void elevatorServesARequestFromItsOwnFloorAndArrives() throws Exception {
        BrainServer server = new BrainServer(0, 10, 1);
        server.setPollTimeoutMs(500);   // short long-poll, so idle waits are quick
        server.start();
        String url = "http://localhost:" + server.port();

        ElevatorController elevator = new ElevatorController("A", 10, url);
        elevator.addEventSender(new EventSender(url).start());   // the central hears the events too
        Thread thread = new Thread(elevator);
        thread.setDaemon(true);
        thread.start();
        try {
            // nothing to do yet: the elevator keeps asking (204s) without crashing
            Thread.sleep(1500);
            assertTrue(thread.isAlive());
            assertEquals(1, elevator.getCurrentFloor());
            assertEquals(0, server.recentEvents().size());      // it never had work: no IDLE either

            // a pickup at the elevator's OWN floor (1): doors must open there, then it travels to 4
            assertEquals("A", new BrainApiClient(url).submitRequest(new PassengerRequest(1, 4)).elevatorID());

            // expected: doors at 1 (8 s), then 3 floors of travel (7.2 s), so about 15.2 s
            long deadline = System.currentTimeMillis() + 30_000;
            while (elevator.getCurrentFloor() != 4 && System.currentTimeMillis() < deadline) {
                Thread.sleep(200);
            }
            assertEquals(4, elevator.getCurrentFloor());
            assertTrue(thread.isAlive());

            // the doors at 4 stay open 8 s, then the drop-off is reported, and after it the car says it is idle
            deadline = System.currentTimeMillis() + 30_000;
            while (server.recentEvents().size() < 3 && System.currentTimeMillis() < deadline) {
                Thread.sleep(200);
            }
            List<ElevatorEvent> events = server.recentEvents();
            assertEquals(3, events.size(), events.toString());
            assertEquals(ElevatorEvent.PICKED_UP, events.get(0).event());
            assertEquals("1", events.get(0).requestId());
            assertEquals(0, events.get(0).floor());               // wire floors: the ground floor is 0
            assertEquals(ElevatorEvent.DROPPED_OFF, events.get(1).event());
            assertEquals("1", events.get(1).requestId());
            assertEquals(3, events.get(1).floor());               // floor 4 is 3 on the wire
            assertEquals(ElevatorEvent.IDLE, events.get(2).event());
            assertNull(events.get(2).requestId());
            assertTrue(events.get(0).timeMs() > 1_000_000_000_000L, "a real time in milliseconds");
            assertTrue(events.get(1).timeMs() >= events.get(0).timeMs());
        } finally {
            thread.interrupt();
            server.stop();
        }
    }
}
