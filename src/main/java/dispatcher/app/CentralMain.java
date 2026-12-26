package dispatcher.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

import dispatcher.api.BrainServer;
import dispatcher.api.Endpoints;
import dispatcher.building.Building;
import dispatcher.dispatch.eval.LoadModel;
import dispatcher.sim.runner.Runner;
import dispatcher.timing.Physics;
import dispatcher.timing.RunClock;

/**
 * The central control system as its own program: only the brain(s), no elevators and no passengers.
 * Elevators and keypads connect to it over HTTP, from other programs (or other teams' programs).
 *
 *   java -cp app.jar dispatcher.app.CentralMain --floors 10 --elevators 3 --port 8080
 *   java -cp app.jar dispatcher.app.CentralMain --building TOWER
 *   java -cp app.jar dispatcher.app.CentralMain --building MIDRISE --mode LOOK
 *
 * --floors and --elevators describe ONE sector (all floors, no transfers): the building of the REST contract.
 * That building also gets the contract's rules by default (12 passengers per car, no lobby queues).
 * --building takes a built-in, a template from buildings/, or the path of a template file, and may have several
 * sectors; sector s then listens on port + s. It keeps our own rules by default (3 parties, lobby queues).
 * --capacity, --lobby and --physics change those rules either way.
 * A wrong argument prints a message and exits with code 2.
 */
public final class CentralMain {
    static final int DEFAULT_FLOORS = 3;       // the same defaults as the group's REST contract
    static final int DEFAULT_ELEVATORS = 2;
    static final int DEFAULT_PORT = Endpoints.CENTRAL_PORT;
    static final int CONTRACT_CAPACITY = 12;   // passengers per elevator in the contract

    static final String USAGE = String.join(System.lineSeparator(),
            "Usage: CentralMain [--floors F] [--elevators K] [--port P] [--mode MCTS|LOOK]",
            "                   [--capacity N] [--lobby on|off] [--physics ours|contract]",
            "       CentralMain --building NAME-or-file.json [--port P] [--mode MCTS|LOOK] [the same three]",
            "  --floors F       floors of the building, " + Building.MIN_FLOORS + "-" + Building.MAX_FLOORS
                    + " (default " + DEFAULT_FLOORS + ")",
            "  --elevators K    elevators, " + Building.MIN_CARS + "-" + Building.MAX_CARS
                    + " (default " + DEFAULT_ELEVATORS + ")",
            "  --building B     SMALL, MEDIUM, TOWER, a template in buildings/, or a .json file (not with --floors/--elevators)",
            "  --port P         the port of the first (or only) sector (default " + DEFAULT_PORT + ")",
            "  --mode M         MCTS (the tree search, default) or LOOK (the simple sweep)",
            "  --capacity N     requests (passengers) allowed in a car at once (default: " + CONTRACT_CAPACITY
                    + " with --floors/--elevators; with --building our own rule: 3 parties, weights counted)",
            "  --lobby on|off   booked lobby queues (default: off with --floors/--elevators, on with --building)",
            "  --physics P      ours (default) or contract: how long trips and stops take in the brain's predictions;",
            "                   use contract when the elevators move like the group's (1.9 s per floor, 3 s doors)",
            "  --assignments A  pull (default: our elevators ask for their stops) or push (POST /assignments to",
            "                   elevators that serve HTTP and order their own stops, e.g. the group's; one sector only)",
            "  --elevator-host H, --elevator-port Q   where push sends: car A on http://H:Q, B on Q+1, ...",
            "                   (default localhost, " + Endpoints.ELEVATOR_FIRST_PORT + ")");

    // What the command line asked for. capacity 0: our own load rule (see LoadModel.DEFAULT)
    // push: our central POSTs each assignment to elevators that serve HTTP (the group's), car A on elevatorPort
    record Options(Building building, int port, boolean look, int capacity, boolean lobbyQueues,
                   Physics.Profile physics, boolean push, String elevatorHost, int elevatorPort) {

        Options(Building building, int port, boolean look, int capacity, boolean lobbyQueues, Physics.Profile physics) {
            this(building, port, look, capacity, lobbyQueues, physics, false, "localhost", Endpoints.ELEVATOR_FIRST_PORT);
        }
    }

    private CentralMain() { }

    // Throws IllegalArgumentException with a plain message for anything wrong
    static Options parse(String[] args) {
        Integer floors = null;
        Integer elevators = null;
        Integer port = null;
        Integer capacity = null;
        Boolean lobby = null;
        String buildingText = null;
        String mode = "MCTS";
        Physics.Profile physics = Physics.Profile.OURS;
        String assignments = "pull";
        String elevatorHost = "localhost";
        Integer elevatorPort = null;

        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (!option.startsWith("--")) throw new IllegalArgumentException("unexpected argument: " + option);
            if (i + 1 >= args.length) throw new IllegalArgumentException(option + " needs a value");
            String value = args[++i];
            switch (option) {
                case "--floors" -> floors = verifyNumber(option, value);
                case "--elevators" -> elevators = verifyNumber(option, value);
                case "--port" -> port = verifyNumber(option, value);
                case "--capacity" -> capacity = verifyNumber(option, value);
                case "--building" -> buildingText = value;
                case "--mode" -> mode = value.toUpperCase(Locale.ROOT);
                case "--lobby" -> lobby = onOff(option, value);
                case "--physics" -> physics = Physics.parse(value);
                case "--assignments" -> assignments = value.trim().toLowerCase(Locale.ROOT);
                case "--elevator-host" -> elevatorHost = value.trim();
                case "--elevator-port" -> elevatorPort = verifyNumber(option, value);
                default -> throw new IllegalArgumentException("unknown option: " + option);
            }
        }

        if (!mode.equals("MCTS") && !mode.equals("LOOK")) {
            throw new IllegalArgumentException("--mode must be MCTS or LOOK, not " + mode);
        }
        if (capacity != null && capacity < 1) {
            throw new IllegalArgumentException("--capacity must be at least 1, not " + capacity);
        }
        Building building;
        boolean contractBuilding = buildingText == null;
        if (buildingText != null) {
            if (floors != null || elevators != null) {
                throw new IllegalArgumentException("--building and --floors/--elevators can't be used together");
            }
            building = Building.parse(buildingText);
        } else {
            building = Building.custom(floors == null ? DEFAULT_FLOORS : floors,
                    elevators == null ? DEFAULT_ELEVATORS : elevators);
        }
        int firstPort = port == null ? DEFAULT_PORT : port;
        if (firstPort < 1 || firstPort + building.sectorCount() - 1 > 65535) {
            throw new IllegalArgumentException("--port must leave room for " + building.sectorCount()
                    + " sector(s) between 1 and 65535, not " + firstPort);
        }
        // the contract's building gets the contract's rules unless told otherwise; ours keeps ours
        int cap = capacity != null ? capacity : (contractBuilding ? CONTRACT_CAPACITY : 0);
        boolean lobbyQueues = lobby != null ? lobby : !contractBuilding;

        if (!assignments.equals("pull") && !assignments.equals("push")) {
            throw new IllegalArgumentException("--assignments must be pull or push, not " + assignments);
        }
        boolean push = assignments.equals("push");
        if (push && building.sectorCount() > 1) {
            throw new IllegalArgumentException("--assignments push works only for a one-sector building");
        }
        if (!push && (elevatorPort != null || !elevatorHost.equals("localhost"))) {
            throw new IllegalArgumentException("--elevator-host and --elevator-port only mean something with --assignments push");
        }
        int portOfA = elevatorPort == null ? Endpoints.ELEVATOR_FIRST_PORT : elevatorPort;
        if (push && (portOfA < 1 || portOfA + building.cars() - 1 > 65535)) {
            throw new IllegalArgumentException("--elevator-port must leave room for " + building.cars() + " elevators");
        }
        if (push && portOfA <= firstPort && firstPort <= portOfA + building.cars() - 1) {
            throw new IllegalArgumentException("--port " + firstPort + " is one of the elevators' ports ("
                    + portOfA + "-" + (portOfA + building.cars() - 1) + ")");
        }
        return new Options(building, firstPort, mode.equals("LOOK"), cap, lobbyQueues, physics,
                push, elevatorHost, portOfA);
    }

    // The same check for the other command-line programs
    static int verifyWholeNumber(String option, String value) {
        return verifyNumber(option, value);
    }

    private static int verifyNumber(String option, String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(option + " must be a whole number, not '" + value + "'");
        }
    }

    private static boolean onOff(String option, String value) {
        switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "on": return true;
            case "off": return false;
            default: throw new IllegalArgumentException(option + " must be on or off, not '" + value + "'");
        }
    }

    // Makes one brain per sector (they are not started yet: the caller starts them).
    // The physics profile must be chosen BEFORE this (Physics.use), because a brain builds its tables when made.
    static List<BrainServer> create(Options o) throws IOException {
        List<BrainServer> servers = new ArrayList<>();
        Building b = o.building();
        for (int s = 0; s < b.sectorCount(); s++) {
            BrainServer server = new BrainServer(o.port() + s, b.sectorFloors(s), b.carsInSector(s), b.firstCar(s));
            server.setDirectionalSearch(o.look());
            if (o.capacity() > 0) server.setLoadModel(LoadModel.requests(o.capacity()));
            if (o.push()) server.setPush(o.elevatorHost(), o.elevatorPort());
            if (o.lobbyQueues()) {
                Set<Integer> lobby = Runner.lobbyFloors(s, b.sectorCount(), b.sectorFloors(s));
                server.setLobbyFloors(lobby);   // booked lobby queues, as in the simulator and the live run
            }
            servers.add(server);
        }
        return servers;
    }

    public static void main(String[] args) throws Exception {
        Options options;
        try {
            options = parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }

        RunClock.start();
        Physics.use(options.physics());
        Building b = options.building();
        if (b.sectorCount() > 1 && Endpoints.overlapsElevatorPorts(options.port(), b.sectorCount())) {
            System.err.println("Warning: sectors 2.. use ports " + (options.port() + 1) + "-"
                    + (options.port() + b.sectorCount() - 1) + ", which the REST contract gives to elevators "
                    + Endpoints.ELEVATOR_FIRST_PORT + "-" + Endpoints.LAST_ELEVATOR_PORT
                    + ". Fine on its own; if other programs run next to it, start it with e.g. --port 8000.");
        }
        List<BrainServer> servers = create(options);
        for (int s = 0; s < servers.size(); s++) {
            servers.get(s).start();
            System.out.println(RunClock.stamp() + " Central " + (s + 1) + "/" + servers.size() + " on port "
                    + (options.port() + s) + ": floors " + b.sectorMin(s) + "-" + b.sectorMax(s) + " (the sector's own 1-"
                    + b.sectorFloors(s) + "), " + b.carsInSector(s) + " elevators"
                    + " (" + b.carName(s, 0) + "-" + b.carName(s, b.carsInSector(s) - 1) + ")"
                    + ", " + (options.look() ? "LOOK" : "MCTS")
                    + ", capacity " + (options.capacity() > 0 ? options.capacity() + " passengers" : "3 parties (weights)")
                    + ", lobby queues " + (options.lobbyQueues() ? "on" : "off")
                    + (options.push() ? ", pushing assignments to " + options.elevatorHost() + ":"
                            + options.elevatorPort() + "+" : ", elevators pull")
                    + ", physics " + options.physics().name().toLowerCase(Locale.ROOT));
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (BrainServer server : servers) server.stop();
        }));
        new CountDownLatch(1).await();   // runs until the program is stopped (Ctrl+C)
    }
}
