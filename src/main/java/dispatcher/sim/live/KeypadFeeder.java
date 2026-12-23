package dispatcher.sim.live;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import dispatcher.building.Building;
import dispatcher.devices.keypad.Keypad;
import dispatcher.sim.traffic.Passenger;
import dispatcher.timing.RunClock;

// The simulated crowd of a LIVE run (the real-time counterpart of sim/runner/Runner):
// each passenger presses the real keypads at their time, and changes cars at transfer floors
// by watching their car's doors on the DoorBoard.
// Every log line of a passenger starts with its label (P1, P2, ... from the scenario; M1, M2, ... typed
// by hand with rideNow), so searching the log for "M1 " shows one passenger's whole trip.
public class KeypadFeeder {
    private static final long GIVE_UP_PER_LEG_MS = 10 * 60_000L;   // safety: a car that never comes
    private static final long RE_REQUEST_DELAY_MS = 10_000L;       // a party that stepped out presses again after this (as in Runner)
    private final CarLoads carLoads;                               // who is in which car and their kg (null: no weights)
    private final AtomicInteger steppedOut = new AtomicInteger();  // parties that stepped out because of an overload

    private final Map<Integer, Keypad> keypads = new HashMap<>();
    private final List<Passenger> passengers;   // sorted by time
    private final int nFloors;
    private final DoorBoard doorBoard;          // passengers watch their car's doors here
    private final long start = System.nanoTime();   // the scenario's minute 0 (Main calls run() right after building us)
    private final AtomicInteger manualCount = new AtomicInteger();   // M1, M2, ... (rideNow can be called from any thread)

    // ---------- whole trips, as the passenger lives them (sim side, NOT the brains' numbers) ----------
    // Times are seconds since the scenario's minute 0. NaN = didn't happen (yet).
    // pressed: first keypad press; pickup: first car opens on the origin floor; arrived: doors open on the destination.
    // status: unfinished (run ended before the trip did) / arrived / not-assigned (keypad refused or brain down) / gave-up (car never came)
    public record Trip(String label, int from, int to, int hops, double pressed, double pickup, double arrived, String status) {
        public double waitSeconds() { return pickup - pressed; }
        public double journeySeconds() { return arrived - pressed; }
    }

    private final Map<String, Trip> trips = new ConcurrentHashMap<>();   // label -> latest state (passenger threads write)

    // brainUrl: the first sector's brain; in the tower sector s listens on that port + s.
    // doorBoard: the same board the elevators announce their door openings to.
    public KeypadFeeder(int nFloors, String brainUrl, List<Passenger> passengers, DoorBoard doorBoard) {
        this(nFloors, brainUrl, passengers, doorBoard, null);
    }

    // carLoads: the same object the elevators use as their LoadSensor (null: weights aren't simulated).
    // Without it the elevators would never close on anyone, so never pass one the elevators don't share.
    public KeypadFeeder(int nFloors, String brainUrl, List<Passenger> passengers, DoorBoard doorBoard, CarLoads carLoads) {
        this.carLoads = carLoads;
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

    // Returns when every scenario passenger has arrived (or given up).
    public void run() throws InterruptedException {
        List<Thread> threads = new ArrayList<>();
        for (Passenger p : passengers) {
            String label = "P" + (threads.size() + 1);
            Thread t = new Thread(() -> ride(p, label), "passenger-" + label);
            t.setDaemon(true);
            t.start();
            threads.add(t);
        }
        for (Thread t : threads) {
            t.join();
        }
    }

    // A passenger typed by hand: shows up now on `from`, wants `to`. Returns its label (M1, M2, ...).
    // The ride runs on its own thread, exactly like a scenario passenger's.
    public String rideNow(int from, int to) {
        return rideNow(from, to, 80.0);
    }

    // The same, with the party's weight (e.g. 400 kg of furniture, to see an overload)
    public String rideNow(int from, int to, double kg) {
        return launch(from, to, kg, null);
    }

    // What a keypad showed after a press. typed: the floor pressed (in the tower the transfer floor on the way
    // when the destination is in another sector); car: the car shown, or null if refused or the brain is down.
    public record Press(String label, int floor, int typed, String screen, String car, String requestId) { }

    // Like rideNow, but waits for the keypad's answer (an HTTP call: don't call this on a GUI's event thread).
    // The ride then goes on by itself, like any other passenger's. null only if the ride ended before pressing.
    public Press pressNow(int from, int to, double kg) throws InterruptedException {
        CompletableFuture<Press> answer = new CompletableFuture<>();
        launch(from, to, kg, answer);
        try {
            return answer.get();
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());   // not expected: ride always completes it
        }
    }

    // firstPress: completed with the keypad's answer to the first press (null: nobody waits for it)
    private String launch(int from, int to, double kg, CompletableFuture<Press> firstPress) {
        if (from < 1 || from > nFloors || to < 1 || to > nFloors) {
            throw new IllegalArgumentException("floors must be 1-" + nFloors);
        }
        if (from == to) throw new IllegalArgumentException("from and to are the same floor");
        if (!(kg > 0)) throw new IllegalArgumentException("the weight must be above 0 kg");
        String label = "M" + manualCount.incrementAndGet();
        double nowMinutes = (System.nanoTime() - start) / 60e9;
        Passenger p = new Passenger(1, from, to, nowMinutes, kg);
        Thread t = new Thread(() -> ride(p, label, firstPress), "passenger-" + label);
        t.setDaemon(true);
        t.start();
        return label;
    }

    private void ride(Passenger p, String label) {
        ride(p, label, null);
    }

    private void ride(Passenger p, String label, CompletableFuture<Press> firstPress) {
        try {
            // sleep until the passenger shows up in the scenario (p.getTime() is in minutes)
            long arrivalMs = (long) (p.getTime() * 60_000L);
            long sleepMs = arrivalMs - (System.nanoTime() - start) / 1_000_000L;
            if (sleepMs > 0) Thread.sleep(sleepMs);

            int at = p.getFromFloor();
            int hops = 0;
            double pressed = Double.NaN;
            double pickup = Double.NaN;

            while (true) {
                // the passenger knows where they are going: they type their destination if this floor's
                // cars reach it, otherwise the transfer floor on the way (e.g. 5 -> 90 types 40, then 80, then 90)
                int hop = Building.nextHop(nFloors, at, p.getToFloor());

                // press the keypad on the floor we are standing on (one person at a time per keypad)
                Keypad keypad = keypads.get(at);
                int seen = doorBoard.count();   // door openings so far: only later ones can be our car
                String car;
                String requestId;   // our ticket: we get on at the car's visit that lets this id on
                synchronized (keypad) {
                    keypad.press(hop);
                    String goal = hop == p.getToFloor() ? "" : " (going to " + p.getToFloor() + ")";
                    String id = keypad.getLastRequestId() == null ? "" : " [" + keypad.getLastRequestId() + "]";
                    log(label, "Floor " + at + " -> " + hop + goal + ": " + keypad.getScreen() + id);
                    car = keypad.getLastElevatorId();
                    requestId = keypad.getLastRequestId();
                    if (firstPress != null) {   // someone (a GUI) waits for what the keypad showed
                        firstPress.complete(new Press(label, at, hop, keypad.getScreen(), car, requestId));
                    }
                }
                if (Double.isNaN(pressed)) pressed = now();
                if (car == null) {                   // rejected or brain down: this passenger stops here
                    note(label, p, hops, pressed, pickup, Double.NaN, "not-assigned");
                    return;
                }
                hops++;
                note(label, p, hops, pressed, pickup, Double.NaN, "unfinished");

                // watch our car: get in when it opens on our floor AND it's our turn (on a lobby floor the brain
                // may leave us for its next visit), get out when it then opens on the hop floor
                int next = doorBoard.waitFor(car, at, seen, GIVE_UP_PER_LEG_MS, requestId);
                if (next < 0) {
                    log(label, car + " never came to floor " + at + ", giving up");
                    note(label, p, hops, pressed, pickup, Double.NaN, "gave-up");
                    return;
                }
                // get on, then wait for the doors to close: on an overload we may be the ones stepping out
                // (no CarLoads: weights aren't simulated, everyone fits)
                double boardedAt = now();
                if (carLoads != null && !carLoads.awaitClosing(car, label, carLoads.board(car, label, p.getWeight()))) {
                    log(label, String.format(Locale.ROOT, "stepped out of %s at floor %d (overload, party of %.0f kg), "
                            + "pressing again in %.0f s", car, at, p.getWeight(), RE_REQUEST_DELAY_MS / 1000.0));
                    hops--;                            // that ride didn't happen
                    steppedOut.incrementAndGet();
                    Thread.sleep(RE_REQUEST_DELAY_MS);
                    continue;                          // same floor, same hop: press again
                }
                if (Double.isNaN(pickup)) {
                    pickup = boardedAt;
                    note(label, p, hops, pressed, pickup, Double.NaN, "unfinished");
                }
                log(label, "in " + car + " at floor " + at);
                next = doorBoard.waitFor(car, hop, next, GIVE_UP_PER_LEG_MS);
                if (next < 0) {
                    log(label, car + " never reached floor " + hop + ", giving up");
                    note(label, p, hops, pressed, pickup, Double.NaN, "gave-up");
                    if (carLoads != null) carLoads.alight(car, label);   // leaves the simulation: no ghost weight
                    return;
                }
                if (carLoads != null) carLoads.alight(car, label);

                if (hop == p.getToFloor()) {
                    log(label, "arrived at floor " + hop);
                    note(label, p, hops, pressed, pickup, now(), "arrived");
                    return;
                }
                log(label, "out of " + car + " at floor " + hop + ", changing cars");
                at = hop;   // standing on the transfer floor: press again
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            // never leave pressNow waiting: if the ride ended before any press, it gets null (no effect otherwise)
            if (firstPress != null) firstPress.complete(null);
        }
    }

    // How many times a party stepped out of an overloaded car so far
    public int steppedOut() {
        return steppedOut.get();
    }

    // Seconds since the scenario's minute 0
    private double now() {
        return (System.nanoTime() - start) / 1e9;
    }

    private void note(String label, Passenger p, int hops, double pressed, double pickup, double arrived, String status) {
        trips.put(label, new Trip(label, p.getFromFloor(), p.getToFloor(), hops, pressed, pickup, arrived, status));
    }

    // Every passenger's trip so far (scenario P1, P2, ... first, then manual M1, M2, ...)
    public List<Trip> trips() {
        List<Trip> list = new ArrayList<>(trips.values());
        list.sort(Comparator.comparing((Trip t) -> t.label().charAt(0)).reversed()          // P before M
                .thenComparingInt(t -> Integer.parseInt(t.label().substring(1))));
        return list;
    }

    // One row per passenger, for a data frame: label,from,to,floors,hops,pressed_s,pickup_s,arrived_s,wait_s,journey_s,status
    // Empty cell = didn't happen. Times include every transfer (the whole trip, as the passenger lived it).
    public void writeTrips(Path file) throws IOException {
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8))) {
            out.println("label,from,to,floors,hops,pressed_s,pickup_s,arrived_s,wait_s,journey_s,status");
            for (Trip t : trips()) {
                out.println(String.join(",", t.label(), String.valueOf(t.from()), String.valueOf(t.to()),
                        String.valueOf(Math.abs(t.to() - t.from())), String.valueOf(t.hops()),
                        num(t.pressed()), num(t.pickup()), num(t.arrived()),
                        num(t.waitSeconds()), num(t.journeySeconds()), t.status()));
            }
        }
    }

    private static String num(double v) {
        return Double.isNaN(v) ? "" : String.format(Locale.ROOT, "%.2f", v);
    }

    private static void log(String label, String message) {
        System.out.println(RunClock.stamp() + " " + label + " " + message);
    }

    public static void main(String[] args) throws InterruptedException {
        List<Passenger> ps = List.of(
            new Passenger(1, 2, 6, 0.0, 80.0),   // at 0 s
            new Passenger(1, 5, 1, 0.1, 80.0),   // at 6 s
            new Passenger(1, 3, 9, 0.2, 80.0));  // at 12 s
        new KeypadFeeder(10, "http://localhost:8080", ps, new DoorBoard()).run();
    }
}
