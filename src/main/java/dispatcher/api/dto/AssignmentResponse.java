package dispatcher.api.dto;

// elevatorID: the car that took the request. requestId: this request's id; the brain lists it in the
// "boarding" of the next-destination answer for the stop where the passenger may get on.
public record AssignmentResponse(String elevatorID, String requestId) {}
