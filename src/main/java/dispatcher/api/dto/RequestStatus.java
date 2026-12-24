package dispatcher.api.dto;

// The central's answer about a request: {"requestId": "1", "status": "ASSIGNED", "elevator": "A"}.
// status is ASSIGNED, or WAITING (all elevators full: elevator is null and the user asks again with the id).
public record RequestStatus(String requestId, String status, String elevator) {
    public static final String ASSIGNED = "ASSIGNED";
    public static final String WAITING = "WAITING";
}
