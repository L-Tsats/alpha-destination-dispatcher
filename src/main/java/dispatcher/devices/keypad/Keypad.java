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
    private volatile String screen;     // read by a GUI while a press is waiting on another thread
    private long pollIntervalMs = 2_000;
    private long maxWaitMs = 10 * 60_000;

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
                    if (response.elevatorID() == null) {
                        // every elevator is full: the central queued the request, we ask again with its id
                        setScreen("Waiting for an elevator...");
                        response = waitForElevator(client, response.requestId());
                    }
                    if (response == null) {
                        setScreen("Request lost: please press again");
                    } else {
                        setScreen("Submitted! Await elevator: " + response.elevatorID());
                        lastRequestId = response.requestId();
                        lastElevatorId = response.elevatorID();
                    }
                } catch (IOException e) {
                    setScreen("Brain unavailable");
                } catch (InterruptedException e) {
                    setScreen("Brain unavailable");
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    // Asks the central about a queued request every pollIntervalMs until an elevator is named.
    // null: the central doesn't know the request any more, or it took longer than maxWaitMs
    private AssignmentResponse waitForElevator(BrainApiClient client, String requestId)
            throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(pollIntervalMs);
            AssignmentResponse now = client.requestStatus(requestId);
            if (now == null) return null;
            if (now.elevatorID() != null) return now;
        }
        return null;
    }

    // How often a queued request is asked about (the contract says every 2 s), and when to give up
    public void setWaitPolling(long pollIntervalMs, long maxWaitMs) {
        this.pollIntervalMs = pollIntervalMs;
        this.maxWaitMs = maxWaitMs;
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
