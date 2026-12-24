package dispatcher.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

class EndpointsTest {

    @Test
    void pathsAreBuiltAndTakenApart() {
        assertEquals("/requests/12", Endpoints.request("12"));
        assertEquals("/elevators/A1/next-destination", Endpoints.nextDestination("A1"));

        assertEquals("A1", Endpoints.elevatorOfNextDestination("/elevators/A1/next-destination"));
        assertNull(Endpoints.elevatorOfNextDestination("/elevators/A1/other"));
        assertNull(Endpoints.elevatorOfNextDestination("/elevators/next-destination"));
        assertNull(Endpoints.elevatorOfNextDestination("/elevators//next-destination"));
        assertNull(Endpoints.elevatorOfNextDestination("/api/elevators/A/next-destination"));
        assertNull(Endpoints.elevatorOfNextDestination("/elevatorsX/A/next-destination"));

        assertEquals("12", Endpoints.requestIdOf("/requests/12"));
        assertNull(Endpoints.requestIdOf("/requests"));
        assertNull(Endpoints.requestIdOf("/requests/"));
        assertNull(Endpoints.requestIdOf("/requests/12/more"));
        assertNull(Endpoints.requestIdOf("/config"));
    }

    @Test
    void floorsChangeNumberingOnlyAtTheWire() {
        assertEquals(0, Endpoints.toWire(1));        // the ground floor
        assertEquals(199, Endpoints.toWire(200));
        assertEquals(1, Endpoints.fromWire(0));
        for (int floor = 1; floor <= 200; floor++) {
            assertEquals(floor, Endpoints.fromWire(Endpoints.toWire(floor)));
        }
    }

    @Test
    void elevatorPortsFollowTheContract() {
        assertEquals(8081, Endpoints.elevatorPort('A'));
        assertEquals(8082, Endpoints.elevatorPort('B'));
        assertEquals(Endpoints.LAST_ELEVATOR_PORT, Endpoints.elevatorPort('T'));   // the 20th elevator
        assertEquals(8080, Endpoints.CENTRAL_PORT);
        assertEquals(8070, Endpoints.EVALUATION_PORT);
    }

    @Test
    void severalSectorsOnTheDefaultPortRunIntoTheElevatorPorts() {
        assertFalse(Endpoints.overlapsElevatorPorts(8080, 1));    // one sector: only the central's own 8080
        assertTrue(Endpoints.overlapsElevatorPorts(8080, 5));     // a tower: 8080..8084
        assertFalse(Endpoints.overlapsElevatorPorts(8000, 5));    // the suggested way out: 8000..8004
        assertFalse(Endpoints.overlapsElevatorPorts(8101, 3));
        assertTrue(Endpoints.overlapsElevatorPorts(8095, 3));     // 8095..8097, inside 8081..8100
    }
}
