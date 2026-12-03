package dispatcher.api.dto;

// requestId: ask GET /api/requests/{requestId} later to see when the passenger arrives
public record AssignmentResponse(String elevatorID, String requestId) {}
