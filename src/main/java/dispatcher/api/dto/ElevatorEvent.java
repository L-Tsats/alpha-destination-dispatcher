package dispatcher.api.dto;

// What an elevator reports (contract section 6): POST /events
//   {"elevator": "A", "event": "PICKED_UP", "requestId": "1", "floor": 0, "timeMs": 1733140000123}
// event: PICKED_UP (the passenger got in), DROPPED_OFF (got out at the destination), IDLE (all stops done: requestId null).
// floor: wire floor (from 0). timeMs: milliseconds since 1970, the moment of the event, not of the sending.
public record ElevatorEvent(String elevator, String event, String requestId, int floor, long timeMs) {
    public static final String PICKED_UP = "PICKED_UP";
    public static final String DROPPED_OFF = "DROPPED_OFF";
    public static final String IDLE = "IDLE";
}
