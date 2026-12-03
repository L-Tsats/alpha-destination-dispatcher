package dispatcher.devices.keypad;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dispatcher.api.BrainApiClient;
import dispatcher.api.dto.AssignmentResponse;
import dispatcher.api.dto.PassengerRequest;

public class Keypad {

    // The sector's floors it's wired to serve + the sector's server
    public record Group(int minFloor, int maxFloor, String brainUrl) {
        boolean serves(int floor) { return floor >= minFloor && floor <= maxFloor; }
        int toBrainFloor(int floor) { return floor - minFloor + 1; }
    }

    private final int keypadFloor;
    private final List<Group> groups;
    private final Map<String, BrainApiClient> clients = new HashMap<>();
    private String screen;

    // What the last accepted press sent (null if the last press was rejected or failed)
    private String lastRequestId;
    private String lastElevatorId;   // the car shown on the screen

    public Keypad(int keypadFloor, List<Group> groups) {
        this.keypadFloor = keypadFloor;
        this.groups = List.copyOf(groups);
    }

    // A floor no assigned group reaches is out of bounds (in the tower: the passenger types the transfer floor instead).
    public void press(int destFloor) {
        lastRequestId = null;
        lastElevatorId = null;
        Group group = groupFor(destFloor);
        FloorCheckResult check = checkFloor(destFloor, group);
        switch(check) {
            // Later TODOs: Add to the below messages (NOT replace, because
            // existing tests use them) with actual GUI screen results
            case OUT_OF_BOUNDS -> {
                setScreen("Invalid destination: Out of bounds");
            }
            case SAME_FLOOR -> {
                setScreen("Invalid destination: Same floor as current");
            }
            case ACCEPTED -> {
                // Speak the group's own floor numbers and send to its brain
                PassengerRequest request = new PassengerRequest(
                        group.toBrainFloor(keypadFloor), group.toBrainFloor(destFloor));
                BrainApiClient client = clients.computeIfAbsent(group.brainUrl(), BrainApiClient::new);
                AssignmentResponse response;
                try {
                    response = client.submitRequest(request);
                    setScreen("Submitted! Await elevator: " + response.elevatorID());
                    lastRequestId = response.requestId();
                    lastElevatorId = response.elevatorID();
                } catch (IOException e) {
                    setScreen("Brain unavailable");
                } catch (InterruptedException e) {
                    setScreen("Brain unavailable");
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    // The group that serves both this floor and the destination, or null if none does
    private Group groupFor(int destFloor) {
        for (Group g : groups) {
            if (g.serves(keypadFloor) && g.serves(destFloor)) return g;
        }
        return null;
    }

    private FloorCheckResult checkFloor(int destFloor, Group group) {
        FloorCheckResult result;
        if(destFloor == keypadFloor) {
            result = FloorCheckResult.SAME_FLOOR;
        } else if(group == null) {
            result = FloorCheckResult.OUT_OF_BOUNDS;
        } else {
            result = FloorCheckResult.ACCEPTED;
        }
        return result;
    }

    private void setScreen(String message) {
        screen = message;
    }

    public String getScreen() {
        return screen;
    }

    // Used by the feeder to follow a passenger's ride (and, later, by a GUI)
    public String getLastRequestId() { return lastRequestId; }
    public String getLastElevatorId() { return lastElevatorId; }
    public int getFloor() { return keypadFloor; }

}
