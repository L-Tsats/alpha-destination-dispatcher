package dispatcher.api;

/**
 * Every address and number of the REST contract in one place (docs/rest-api.md of the group), so no other class
 * spells out a path or a port, and the floor numbering of the wire is converted in exactly one place.
 *
 * Floors on the wire count from 0 (the ground floor) to C-1. Inside a brain they count from 1 to C, so every
 * floor that crosses the wire goes through toWire / fromWire.
 *
 * Ports: the contract gives the central 8080, elevator A 8081, B 8082, ... (up to T 8100) and the evaluation 8070.
 * Our own buildings with several sectors put sector s on (first port + s), which would run into the elevator ports
 * if other teams' elevators ran next to them. Interop buildings have ONE sector, so only the first port is used;
 * for a several-sector building next to other programs, start it with --port (e.g. 8000).
 */
public final class Endpoints {
    public static final int CENTRAL_PORT = 8080;
    public static final int ELEVATOR_FIRST_PORT = 8081;
    public static final int LAST_ELEVATOR_PORT = 8100;
    public static final int EVALUATION_PORT = 8070;

    // The contract's central (from users and the evaluation)
    public static final String REQUESTS = "/requests";
    public static final String CONFIG = "/config";
    public static final String ELEVATORS = "/elevators";
    public static final String RESET = "/reset";
    public static final String EVENTS = "/events";     // elevators report here (central and evaluation)

    // Ours, between our elevators and our central: the elevator asks where to go next (long polling)
    private static final String NEXT_DESTINATION = "next-destination";

    private Endpoints() { }

    // "/requests/12"
    public static String request(String requestId) {
        return REQUESTS + "/" + requestId;
    }

    // "/elevators/A/next-destination"
    public static String nextDestination(String elevatorId) {
        return ELEVATORS + "/" + elevatorId + "/" + NEXT_DESTINATION;
    }

    // Is this path "/elevators/{id}/next-destination"? Returns the id, or null if the path is something else.
    public static String elevatorOfNextDestination(String path) {
        String[] parts = path.split("/");
        if (parts.length != 4 || !parts[0].isEmpty() || !("/" + parts[1]).equals(ELEVATORS)
                || parts[2].isEmpty() || !parts[3].equals(NEXT_DESTINATION)) {
            return null;
        }
        return parts[2];
    }

    // The id in "/requests/12", or null if the path is not a request's (or has more after the id)
    public static String requestIdOf(String path) {
        String prefix = REQUESTS + "/";
        if (!path.startsWith(prefix)) return null;
        String id = path.substring(prefix.length());
        return (id.isEmpty() || id.contains("/")) ? null : id;
    }

    // The port of elevator 'A', 'B', ... in the contract
    public static int elevatorPort(char letter) {
        return ELEVATOR_FIRST_PORT + (letter - 'A');
    }

    // Do `count` consecutive ports from `first` touch the contract's elevator ports?
    public static boolean overlapsElevatorPorts(int first, int count) {
        return first <= LAST_ELEVATOR_PORT && first + count - 1 >= ELEVATOR_FIRST_PORT;
    }

    // Floors: inside a brain 1..C, on the wire 0..C-1
    public static int toWire(int floor) {
        return floor - 1;
    }

    public static int fromWire(int wireFloor) {
        return wireFloor + 1;
    }
}
