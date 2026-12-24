package dispatcher.api.dto;

import java.util.List;

// nextFloor: where the car goes next.
// boarding: the request ids the brain lets on at that stop (on a lobby floor: whose turn it is, what a lobby
//           display would show). alighting: the request ids that get off there. Elevators may ignore both;
//           null when the sender didn't include them.
// reset: the central was reset: the car forgets its stops and its pending events, goes to the ground floor, and asks
//        again (nextFloor, boarding and alighting mean nothing then).
public record NextDestinationResponse(int nextFloor, List<String> boarding, List<String> alighting, boolean reset) {

    public NextDestinationResponse(int nextFloor) {
        this(nextFloor, null, null, false);
    }

    public NextDestinationResponse(int nextFloor, List<String> boarding) {
        this(nextFloor, boarding, null, false);
    }

    // "Start again": see reset above
    public static NextDestinationResponse resetOrder() {
        return new NextDestinationResponse(0, List.of(), List.of(), true);
    }
}
