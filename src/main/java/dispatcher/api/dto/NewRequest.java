package dispatcher.api.dto;

// What a user interface sends to the central: POST /requests {"startFloor": 0, "destinationFloor": 2}
// (wire floors, counted from 0). Integer, not int: a missing field is an error (400), never floor 0.
public record NewRequest(Integer startFloor, Integer destinationFloor) { }
