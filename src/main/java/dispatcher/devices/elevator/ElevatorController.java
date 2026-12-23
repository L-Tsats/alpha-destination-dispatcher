package dispatcher.devices.elevator;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

import dispatcher.api.BrainApiClient;
import dispatcher.api.dto.NextDestinationResponse;
import dispatcher.building.Building;
import dispatcher.timing.Dwell;
import dispatcher.timing.RunClock;
import dispatcher.timing.TravelModel;

// One elevator. It runs on its own thread: ask the brain where to go, go there, ask again.
// Start it with: new Thread(new ElevatorController("A", 40, "http://localhost:8080")).start();
public class ElevatorController implements Runnable {
    private final BrainApiClient client;
    private final double[] travelTable;
    private final Elevator elevator;
    private final int sector;              // used to report building floor numbers (log, door events)
    private final DoorListener doorListener; // told when the doors open; null = nobody listening
    private volatile int screen;             // the panel inside the car: the stop it's heading to (building floor number)
    private final LoadSensor loadSensor;     // null = no sensor: the brain is never told the load
    private LoadSensor.Reading reading;      // the last reading, sent with the next question (then cleared)
    private static final double RECHECK_SECONDS = 3.0;   // extra door time per party stepping out (as in Runner)

    public ElevatorController(String id, int nFloors, String brainUrl) {
        this(id, nFloors, brainUrl, 0, null);
    }

    // For a tower sector: nFloors and every floor the brain sends are the sector's own (1-based)
    public ElevatorController(String id, int nFloors, String brainUrl, int sector, DoorListener doorListener) {
        this(id, nFloors, brainUrl, sector, doorListener, null);
    }

    // loadSensor: read after every dwell; its reading goes to the brain with the next next-destination call
    public ElevatorController(String id, int nFloors, String brainUrl, int sector, DoorListener doorListener,
                              LoadSensor loadSensor) {
        this.loadSensor = loadSensor;
        this.elevator = new Elevator(id, 1);   // always starts at floor 1 (the brain assumes it)
        this.client = new BrainApiClient(brainUrl);
        this.travelTable = new TravelModel().buildTravelTable(nFloors);
        this.sector = sector;
        this.doorListener = doorListener;
        this.screen = Building.toGlobal(elevator.getCurrentFloor(), sector);   // before any stop: the floor it stands on
    }

    // The elevator's life: ask the brain where to go, go there, ask again. Forever.
    @Override
    public void run() {
        log("ready at floor " + Building.toGlobal(elevator.getCurrentFloor(), sector));
        while (true) {
            try {
                // ask the brain where to go next (the brain holds the call open up to ~25 s if there is nothing to do)
                // the reading goes once (cleared once the brain answered): asking again after a 204 must not
                // report the same overload twice; if the brain was unreachable it is sent again
                NextDestinationResponse answer = reading == null
                        ? client.getNextDest(elevator.getId())
                        : client.getNextDest(elevator.getId(), reading.loadKg(), reading.peakKg());
                reading = null;
                if (answer == null) {
                    continue;   // HTTP 204: nothing to do yet, ask again
                }
                moveToFloor(answer.nextFloor(), answer.boarding());

            } catch (IOException e) {
                // brain unreachable: wait a bit, then try again
                log("brain unavailable, retrying in 2 s");
                try { Thread.sleep(2000); } catch (InterruptedException stop) { return; }
            } catch (InterruptedException e) {
                return;   // someone stopped this elevator
            }
        }
    }

    // Go to a floor and serve it: travel (if needed), open the doors, wait, close them.
    public void moveToFloor(int targetFloor) throws InterruptedException {
        moveToFloor(targetFloor, null);
    }

    // boarding: who the brain lets on here (passed on to the door listener; null = not known)
    public void moveToFloor(int targetFloor, List<String> boarding) throws InterruptedException {
        screen = Building.toGlobal(targetFloor, sector);   // the inside panel shows the new stop as soon as the car gets it
        // A stop at the floor we are already on still opens the doors (someone may be boarding here)
        if (targetFloor != elevator.getCurrentFloor()) {
            elevator.setCurrentState(ElevatorState.MOVING);
            displayTargetFloor(targetFloor);

            double travelTime = travelTable[Math.abs(elevator.getCurrentFloor() - targetFloor)];
            Thread.sleep((long) (travelTime * 1000));

            elevator.setCurrentFloor(targetFloor);
        }
        int floorInBuilding = Building.toGlobal(targetFloor, sector);
        log("at floor " + floorInBuilding + ", doors open");
        if (doorListener != null) doorListener.doorsOpened(elevator.getId(), floorInBuilding, boarding);

        // Fixed dwell: the same value the brain uses for its predictions
        elevator.setCurrentState(ElevatorState.DOORS_OPEN);
        Thread.sleep((long) (Dwell.SECONDS * 1000));

        // the weight check before closing: on an overload, parties step out (each one holds the doors a bit longer)
        if (loadSensor != null) {
            reading = loadSensor.doorsClosing(elevator.getId());
            if (reading.peakKg() != null) {
                log(String.format(Locale.ROOT, "overloaded (%.0f kg), %d stepped out, leaving with %.0f kg",
                        reading.peakKg(), reading.steppedOut(), reading.loadKg()));
            }
            Thread.sleep((long) (reading.steppedOut() * RECHECK_SECONDS * 1000));
        }

        log("doors closed");
        elevator.setCurrentState(ElevatorState.IDLE);
    }

    // Where the elevator is right now (used by the tests and, later, a GUI)
    public int getCurrentFloor() {
        return elevator.getCurrentFloor();
    }

    public String getId() {
        return elevator.getId();
    }

    // IDLE (waiting for a stop, or doors just closed), MOVING, or DOORS_OPEN
    public ElevatorState getState() {
        return elevator.getCurrentState();
    }

    // What the panel inside the car shows: the stop it's heading to, or (stopped) the floor it's on
    public int getScreen() {
        return screen;
    }

    private void displayTargetFloor(int targetFloor) {
        log("next floor: " + Building.toGlobal(targetFloor, sector));
    }

    // Every line starts with the elevator's id, so several elevators in one console stay readable
    private void log(String message) {
        System.out.println(RunClock.stamp() + " [" + elevator.getId() + "] " + message);
    }
}
