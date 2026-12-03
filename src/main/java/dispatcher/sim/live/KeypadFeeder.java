package dispatcher.sim.live;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dispatcher.building.Building;
import dispatcher.devices.keypad.Keypad;
import dispatcher.sim.traffic.Passenger;
import dispatcher.timing.RunClock;

// The simulated crowd of a LIVE run (the real-time counterpart of sim/runner/Runner):
// each passenger presses the real keypads at their time, and changes cars at transfer floors
// by watching their car's doors on the DoorBoard.
public class KeypadFeeder {
    private static final long GIVE_UP_PER_LEG_MS = 10 * 60_000L;   // safety: a car that never comes

    private final Map<Integer, Keypad> keypads = new HashMap<>();
    private final List<Passenger> passengers;   // sorted by time
    private final int nFloors;
    private final DoorBoard doorBoard;          // passengers watch their car's doors here

    // brainUrl: the first sector's brain; in the tower sector s listens on that port + s.
    // doorBoard: the same board the elevators announce their door openings to.
    public KeypadFeeder(int nFloors, String brainUrl, List<Passenger> passengers, DoorBoard doorBoard) {
        this.doorBoard = doorBoard;
        // The elevator groups (sectors): a small or medium building is one group over all its floors
        List<Keypad.Group> allGroups = new ArrayList<>();
        if (nFloors == Building.TOWER.floors()) {
            for (int s = 0; s < Building.TOWER.sectorCount(); s++) {
                int min = Building.TOWER.sectorMin(s);
                int max = min + Building.TOWER.sectorFloors(s) - 1;
                allGroups.add(new Keypad.Group(min, max, Building.sectorUrl(brainUrl, s)));
            }
        } else {
            allGroups.add(new Keypad.Group(1, nFloors, brainUrl));
        }
        // Each keypad is wired to the groups that stop on its floor (two on a shared floor like 40)
        for (int floor = 1; floor <= nFloors; floor++) {
            List<Keypad.Group> here = new ArrayList<>();
            for (Keypad.Group g : allGroups) {
                if (floor >= g.minFloor() && floor <= g.maxFloor()) { here.add(g); }
            }
            keypads.put(floor, new Keypad(floor, here));
        }
        this.passengers = passengers;
        this.nFloors = nFloors;
    }

    // Returns when every passenger has pressed their LAST keypad (or given up).
    // Their last ride is then in a brain's hands; Main waits for the elevators to go idle.
    public void run() throws InterruptedException {
        long start = System.nanoTime();
        List<Thread> threads = new ArrayList<>();
        for (Passenger p : passengers) {
            Thread t = new Thread(() -> ride(p, start), "passenger-" + threads.size());
            t.setDaemon(true);
            t.start();
            threads.add(t);
        }
        for (Thread t : threads) {
            t.join();
        }
    }

    private void ride(Passenger p, long start) {
        try {
            // sleep until the passenger shows up in the scenario (p.getTime() is in minutes)
            long arrivalMs = (long) (p.getTime() * 60_000L);
            long sleepMs = arrivalMs - (System.nanoTime() - start) / 1_000_000L;
            if (sleepMs > 0) Thread.sleep(sleepMs);

            int at = p.getFromFloor();

            while (true) {
                // the passenger knows where they are going: they type their destination if this floor's
                // cars reach it, otherwise the transfer floor on the way (e.g. 5 -> 90 types 40, then 80, then 90)
                int hop = Building.nextHop(nFloors, at, p.getToFloor());

                // press the keypad on the floor we are standing on (one person at a time per keypad)
                Keypad keypad = keypads.get(at);
                int seen = doorBoard.count();   // door openings so far: only later ones can be our car
                String car;
                synchronized (keypad) {
                    keypad.press(hop);
                    String goal = hop == p.getToFloor() ? "" : " (going to " + p.getToFloor() + ")";
                    System.out.println(RunClock.stamp() + " Floor " + at + " -> " + hop + goal + ": " + keypad.getScreen());
                    car = keypad.getLastElevatorId();
                }
                if (car == null) return;             // rejected or brain down: this passenger stops here
                if (hop == p.getToFloor()) return;   // no transfer ahead: the brain takes it from here

                // a transfer is ahead: watch our car. Get in when it opens on our floor,
                // get out when it then opens on the transfer floor, and press again there.
                int next = doorBoard.waitFor(car, at, seen, GIVE_UP_PER_LEG_MS);
                if (next < 0) return;                // car never came: give up
                next = doorBoard.waitFor(car, hop, next, GIVE_UP_PER_LEG_MS);
                if (next < 0) return;
                at = hop;   // standing on the transfer floor: press again
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static void main(String[] args) throws InterruptedException {
        List<Passenger> ps = List.of(
            new Passenger(1, 2, 6, 0.0, 80.0),   // at 0 s
            new Passenger(1, 5, 1, 0.1, 80.0),   // at 6 s
            new Passenger(1, 3, 9, 0.2, 80.0));  // at 12 s
        new KeypadFeeder(10, "http://localhost:8080", ps, new DoorBoard()).run();
    }
}
