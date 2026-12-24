package dispatcher.devices.elevator;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import dispatcher.api.BrainApiClient;
import dispatcher.api.Endpoints;
import dispatcher.api.EventSender;
import dispatcher.api.dto.ElevatorEvent;
import dispatcher.api.dto.NextDestinationResponse;
import dispatcher.timing.Physics;
import dispatcher.timing.RunClock;

// One elevator. It runs on its own thread: ask the brain where to go, go there, ask again.
// Start it with: new Thread(new ElevatorController("A", 40, "http://localhost:8080")).start();
//
// Events (the group's contract, section 6): with event senders added, it reports PICKED_UP and DROPPED_OFF for the
// requests the brain lists at each stop (people are assumed to board and leave as listed: this program has no
// passengers of its own), and IDLE when it has finished all its stops.
public class ElevatorController implements Runnable {
    private final BrainApiClient client;
    private final double[] travelTable;
    private final Elevator elevator;
    private final int floorOffset;         // building floor = the sector's own floor + this (0 for the first sector)
    private final DoorListener doorListener; // told when the doors open; null = nobody listening
    private volatile int screen;             // the panel inside the car: the stop it's heading to (building floor number)
    private final LoadSensor loadSensor;     // null = no sensor: the brain is never told the load
    private LoadSensor.Reading reading;      // the last reading, sent with the next question (then cleared)
    private static final double RECHECK_SECONDS = 3.0;   // extra door time per party stepping out (as in Runner)
    private final List<EventSender> eventSenders = new CopyOnWriteArrayList<>();   // central, evaluation: who hears events
    private boolean busy = false;            // true from the first stop it is given until the IDLE event
    private boolean justServed = false;      // the next call, right after a stop, doesn't wait for work

    public ElevatorController(String id, int nFloors, String brainUrl) {
        this(id, nFloors, brainUrl, 0, null);
    }

    // For a building sector: nFloors and every floor the brain sends are the sector's own (1-based).
    // floorOffset: the sector's lowest building floor minus 1 (0 for the first sector), so the elevator can
    // report building floor numbers (log, door events)
    public ElevatorController(String id, int nFloors, String brainUrl, int floorOffset, DoorListener doorListener) {
        this(id, nFloors, brainUrl, floorOffset, doorListener, null);
    }

    // loadSensor: read after every dwell; its reading goes to the brain with the next next-destination call
    public ElevatorController(String id, int nFloors, String brainUrl, int floorOffset, DoorListener doorListener,
                              LoadSensor loadSensor) {
        this.loadSensor = loadSensor;
        this.elevator = new Elevator(id, 1);   // always starts at floor 1 (the brain assumes it)
        this.client = new BrainApiClient(brainUrl);
        this.travelTable = Physics.travelTable(nFloors);
        this.floorOffset = floorOffset;
        this.doorListener = doorListener;
        this.screen = global(elevator.getCurrentFloor());   // before any stop: the floor it stands on
    }

    // The sector's own floor -> the building's floor number
    private int global(int localFloor) {
        return localFloor + floorOffset;
    }

    // Who hears this elevator's events (add the central's and the evaluation's sender before it starts)
    public void addEventSender(EventSender sender) {
        eventSenders.add(sender);
    }

    // The elevator's life: ask the brain where to go, go there, ask again. Forever.
    @Override
    public void run() {
        log("ready at floor " + global(elevator.getCurrentFloor()));
        while (true) {
            try {
                // ask the brain where to go next (the brain holds the call open up to ~25 s if there is nothing to do)
                // the reading goes once (cleared once the brain answered): asking again after a 204 must not
                // report the same overload twice; if the brain was unreachable it is sent again
                // right after a stop, look once WITHOUT waiting, so "no more stops" is known (and reported) at once
                Long waitMs = justServed ? Long.valueOf(0) : null;
                NextDestinationResponse answer = reading == null
                        ? client.getNextDest(elevator.getId(), null, null, waitMs)
                        : client.getNextDest(elevator.getId(), reading.loadKg(), reading.peakKg(), waitMs);
                reading = null;
                justServed = false;
                if (answer == null) {
                    if (busy) {   // nothing more to do after having had work: say so, once
                        busy = false;
                        report(ElevatorEvent.IDLE, null);
                    }
                    continue;   // HTTP 204: nothing to do yet, ask again (now waiting as long as the brain allows)
                }
                if (answer.reset()) {
                    resetToGroundFloor();
                    continue;
                }
                busy = true;
                moveToFloor(answer.nextFloor(), answer.boarding(), answer.alighting());
                justServed = true;

            } catch (IOException e) {
                // brain unreachable: wait a bit, then try again
                log("brain unavailable, retrying in 2 s");
                try { Thread.sleep(2000); } catch (InterruptedException stop) { return; }
            } catch (InterruptedException e) {
                return;   // someone stopped this elevator
            }
        }
    }

    // The central was reset (a new scenario): forget everything, don't report the old requests any more,
    // and go back to the ground floor, where the brain thinks every car starts
    private void resetToGroundFloor() throws InterruptedException {
        for (EventSender sender : eventSenders) sender.clear();
        reading = null;
        busy = false;
        if (elevator.getCurrentFloor() != 1) {
            elevator.setCurrentState(ElevatorState.MOVING);
            Thread.sleep((long) (travelTable[Math.abs(elevator.getCurrentFloor() - 1)] * 1000));
            elevator.setCurrentFloor(1);
        }
        screen = global(1);
        elevator.setCurrentState(ElevatorState.IDLE);
        log("reset: back on the ground floor");
    }

    // Go to a floor and serve it: travel (if needed), open the doors, wait, close them.
    public void moveToFloor(int targetFloor) throws InterruptedException {
        moveToFloor(targetFloor, null, null);
    }

    // boarding: who the brain lets on here (passed on to the door listener; null = not known)
    public void moveToFloor(int targetFloor, List<String> boarding) throws InterruptedException {
        moveToFloor(targetFloor, boarding, null);
    }

    // alighting: who gets off here (reported as DROPPED_OFF; null = not known)
    public void moveToFloor(int targetFloor, List<String> boarding, List<String> alighting)
            throws InterruptedException {
        screen = global(targetFloor);   // the inside panel shows the new stop as soon as the car gets it
        // A stop at the floor we are already on still opens the doors (someone may be boarding here)
        if (targetFloor != elevator.getCurrentFloor()) {
            elevator.setCurrentState(ElevatorState.MOVING);
            displayTargetFloor(targetFloor);

            double travelTime = travelTable[Math.abs(elevator.getCurrentFloor() - targetFloor)];
            Thread.sleep((long) (travelTime * 1000));

            elevator.setCurrentFloor(targetFloor);
        }
        int floorInBuilding = global(targetFloor);
        log("at floor " + floorInBuilding + ", doors open");
        if (doorListener != null) doorListener.doorsOpened(elevator.getId(), floorInBuilding, boarding);

        // Fixed dwell: the same value the brain uses for its predictions
        elevator.setCurrentState(ElevatorState.DOORS_OPEN);
        Thread.sleep((long) (Physics.dwellSeconds() * 1000));

        // people have got off and on by now: tell whoever listens (the ones leaving first, as the doors work)
        if (alighting != null) for (String id : alighting) report(ElevatorEvent.DROPPED_OFF, id);
        if (boarding != null) for (String id : boarding) report(ElevatorEvent.PICKED_UP, id);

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

    // One event to every listener, with the floor and the moment it happens (wire floors count from 0)
    private void report(String event, String requestId) {
        if (eventSenders.isEmpty()) return;
        ElevatorEvent e = new ElevatorEvent(elevator.getId(), event, requestId,
                Endpoints.toWire(global(elevator.getCurrentFloor())), System.currentTimeMillis());
        for (EventSender sender : eventSenders) sender.send(e);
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
        log("next floor: " + global(targetFloor));
    }

    // Every line starts with the elevator's id, so several elevators in one console stay readable
    private void log(String message) {
        System.out.println(RunClock.stamp() + " [" + elevator.getId() + "] " + message);
    }
}
