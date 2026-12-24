package dispatcher.sim.live;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dispatcher.api.BrainServer;
import dispatcher.api.Endpoints;
import dispatcher.building.Building;
import dispatcher.devices.elevator.ElevatorController;
import dispatcher.devices.elevator.ElevatorState;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.sim.runner.Runner;
import dispatcher.sim.traffic.Passenger;
import dispatcher.timing.RunClock;

/**
 * A whole LIVE run in one object: one brain (HTTP server) per sector, the elevators on their own threads, and the
 * simulated passengers. app/Main uses it for the console; a GUI uses exactly the same calls:
 *
 *   LiveSystem live = LiveSystem.start(Building.SMALL, passengers, false);
 *   live.press(1, 7, 80)   -> what the floor-1 keypad shows (and that person then rides)    [blocks: HTTP]
 *   live.car("A")          -> a snapshot of car A: floor, next stop, doors, load             [instant]
 *
 * Threads: press() waits for a brain over HTTP, so call it off the GUI's event thread (SwingWorker).
 * Everything else only reads, is safe from any thread, and is meant to be polled (e.g. a javax.swing.Timer).
 * Floors are building floor numbers (1 = ground floor) everywhere here.
 */
public final class LiveSystem {
    public static final int FIRST_PORT = Endpoints.CENTRAL_PORT;   // sector s's brain listens on FIRST_PORT + s

    private final Building building;
    private final String mode;
    private final List<BrainServer> servers = new ArrayList<>();
    private final Map<String, ElevatorController> cars = new LinkedHashMap<>();   // A, B, C, ... (one letter per car)
    private final CarLoads carLoads = new CarLoads();
    private final KeypadFeeder feeder;

    // A car right now. floor: where it is; target: the stop it's heading to (its inside panel; the floor it
    // stands on before its first stop); state: IDLE, MOVING or DOORS_OPEN; loadKg and parties: who is inside.
    public record CarView(String id, int floor, int target, ElevatorState state, double loadKg, int parties) { }

    private LiveSystem(Building building, List<Passenger> passengers, boolean look, int firstPort) throws IOException {
        this.building = building;
        this.mode = look ? "LOOK" : "MCTS";
        DoorBoard doorBoard = new DoorBoard();   // elevators post their door openings here; passengers watch it
        String url = "http://localhost:" + firstPort;
        int sectors = building.sectorCount();
        for (int s = 0; s < sectors; s++) {
            int port = firstPort + s;
            int sectorFloors = building.sectorFloors(s);
            int sectorCars = building.carsInSector(s);
            BrainServer server = new BrainServer(port, sectorFloors, sectorCars, building.firstCar(s));   // cars A, B, ... across the building
            server.setDirectionalSearch(look);
            // booked lobby queues, as in the simulator (passengers get on at the visit that lets them on)
            server.setLobbyFloors(Runner.lobbyFloors(s, sectors, sectorFloors));
            server.setEventLog(Path.of(sectors == 1 ? "events.jsonl" : "events-" + (s + 1) + ".jsonl"));
            server.start();
            servers.add(server);
            int min = building.sectorMin(s);
            System.out.println(RunClock.stamp() + " Brain " + (s + 1) + " running on port " + port
                    + " (floors " + min + "-" + (min + sectorFloors - 1) + ", " + sectorCars
                    + " elevators, " + mode + " dispatcher)");

            for (int i = 0; i < sectorCars; i++) {
                String id = building.carName(s, i);
                ElevatorController car = new ElevatorController(id, sectorFloors, Building.sectorUrl(url, s), min - 1,
                        doorBoard, carLoads);
                cars.put(id, car);
                Thread t = new Thread(car, "elevator-" + id);
                t.setDaemon(true);   // daemon: these threads don't keep the program alive at the end
                t.start();
            }
        }
        // the scenario's minute 0 is now: call runScenario() straight after start()
        feeder = new KeypadFeeder(building, url, passengers, doorBoard, carLoads);
    }

    // Starts the brains and the elevators. passengers: the scenario (may be empty: only people pressed by hand).
    // look: true = LOOK-like DirectionalSearch, false = the tree search.
    public static LiveSystem start(Building building, List<Passenger> passengers, boolean look) throws IOException {
        return new LiveSystem(building, passengers, look, FIRST_PORT);
    }

    // The same with the first brain on another port (sector s on firstPort + s): tests, or 8080 already taken
    public static LiveSystem start(Building building, List<Passenger> passengers, boolean look, int firstPort)
            throws IOException {
        return new LiveSystem(building, passengers, look, firstPort);
    }

    // Lets the scenario's passengers ride; returns when every one of them has arrived (or given up)
    public void runScenario() throws InterruptedException {
        feeder.run();
    }

    // ---------- for the GUIs ----------

    public Building building() { return building; }
    public int floors() { return building.floors(); }
    public String mode() { return mode; }

    // Every car id, sector by sector (A, B, C, D, then E, F, G, H, ... in the tower)
    public List<String> carIds() {
        return List.copyOf(cars.keySet());
    }

    // A snapshot of one car (throws for an unknown id)
    public CarView car(String id) {
        ElevatorController c = cars.get(id);
        if (c == null) throw new IllegalArgumentException("no car " + id + ", cars: " + cars.keySet());
        int sector = building.sectorOfCar(id);
        return new CarView(id, building.toGlobal(c.getCurrentFloor(), sector), c.getScreen(), c.getState(),
                carLoads.loadKg(id), carLoads.parties(id));
    }

    // Someone at `floor` types `to` on that floor's keypad (a party of kg). Returns what the keypad showed;
    // that person then rides like any scenario passenger (log label M1, M2, ...).
    // Blocks for the brain's HTTP answer: not on the GUI's event thread. Bad floors: IllegalArgumentException.
    public KeypadFeeder.Press press(int floor, int to, double kg) throws InterruptedException {
        return feeder.pressNow(floor, to, kg);
    }

    // The same without waiting for the keypad (the console uses it). Returns the passenger's label.
    public String rideNow(int floor, int to, double kg) {
        return feeder.rideNow(floor, to, kg);
    }

    // Every passenger's whole trip so far (see KeypadFeeder.Trip)
    public List<KeypadFeeder.Trip> trips() { return feeder.trips(); }
    public int steppedOut() { return feeder.steppedOut(); }

    // ---------- the end of a run ----------

    // true when every car has nothing left to do (use once no more passengers can come)
    public boolean allIdle() {
        for (BrainServer server : servers) {
            if (!server.allIdle()) return false;
        }
        return true;
    }

    // Each sector brain's own waits and journeys (index = sector)
    public List<PlanEvaluation> sectorResults() {
        List<PlanEvaluation> out = new ArrayList<>();
        for (BrainServer server : servers) out.add(server.results());
        return out;
    }

    public void writeTrips(Path file) throws IOException {
        feeder.writeTrips(file);
    }

    // Stops the brains (the elevator threads are daemons: they end with the program)
    public void stop() {
        for (BrainServer server : servers) server.stop();
    }
}
