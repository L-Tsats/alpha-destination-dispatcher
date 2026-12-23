package dispatcher.sim.live;

import java.util.ArrayList;
import java.util.List;

import dispatcher.devices.elevator.DoorListener;

// What a passenger can see from the landing: which car opened its doors on which floor, and (the lobby
// display we assume, see Capacity) whose turn it is to get on.
// Simulation plumbing only (elevators and passengers in the same program); it is NOT part of
// the brain's API. Elevators announce to it, passenger threads wait on it (wait/notifyAll, rung 49).
public class DoorBoard implements DoorListener {

    // boarding: the request ids the brain lets on at this opening (null: not known, anyone may get on)
    private record Opening(String car, int floor, List<String> boarding) { }

    private final List<Opening> openings = new ArrayList<>();   // every door opening, in order (guarded by this)

    // How many openings have happened so far. A passenger notes this BEFORE pressing a keypad,
    // so it can't miss its car arriving straight away.
    public synchronized int count() {
        return openings.size();
    }

    // Called by an elevator when its doors open (building floor numbers)
    @Override
    public void doorsOpened(String car, int floor) {
        doorsOpened(car, floor, null);
    }

    @Override
    public synchronized void doorsOpened(String car, int floor, List<String> boarding) {
        openings.add(new Opening(car, floor, boarding == null ? null : List.copyOf(boarding)));
        notifyAll();                                  // wake the passengers watching
    }

    // Waits until `car` opens its doors on `floor`, in an opening numbered `from` or later.
    // Returns the number to watch from next time, or -1 if it didn't happen within timeoutMs.
    public int waitFor(String car, int floor, int from, long timeoutMs) throws InterruptedException {
        return waitFor(car, floor, from, timeoutMs, null);
    }

    // The same, but only an opening where request `requestId` may get on counts (null: any opening).
    // That is how a passenger waits for their turn: the brain may leave them for the car's next visit.
    public synchronized int waitFor(String car, int floor, int from, long timeoutMs, String requestId)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (true) {
            for (int i = from; i < openings.size(); i++) {
                Opening o = openings.get(i);
                if (!o.car().equals(car) || o.floor() != floor) continue;
                if (requestId == null || o.boarding() == null || o.boarding().contains(requestId)) return i + 1;
            }
            long leftMs = (deadline - System.nanoTime()) / 1_000_000L;
            if (leftMs <= 0) return -1;
            wait(leftMs);                             // releases the lock while sleeping
        }
    }
}
