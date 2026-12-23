package dispatcher.api.dto;

import java.util.List;

// nextFloor: where the car goes next.
// boarding: the request ids the brain lets on at that stop (on a lobby floor: whose turn it is, what a lobby
// display would show). Elevators may ignore it; null when the sender didn't include it.
public record NextDestinationResponse(int nextFloor, List<String> boarding) {
    public NextDestinationResponse(int nextFloor) {
        this(nextFloor, null);
    }
}
