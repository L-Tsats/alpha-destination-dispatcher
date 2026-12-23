package dispatcher.dispatch.eval;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Everything a planner must respect about one car's load, in one place (Search, InsertionAssigner,
 * DirectionalSearch and the brain's own plan check all ask allows(...)):
 *
 *  1. the capacity rule (LoadModel) with the car's last weight reading;
 *  2. bypass: a FULL car (last reading at or above the full-load line) must drop someone off at its next stop
 *     (people may still board at that same stop, if they fit once the others are out);
 *  3. overload floors: no pickup at a floor where this car was overloaded, while any rider who was inside
 *     at that moment is still inside (so it can't come back for the same refusal);
 *  4. lobby floors (booked queues): see boardersAt.
 *
 * LOBBY ASSUMPTION (not built, only implied): on a lobby floor (the ground floor, and the tower's transfer floors)
 * there is a queue display / ticket system. Each party booked for a car knows its car AND its turn, and only walks
 * in when that visit is its turn. So a visit there takes the longest-waiting booked parties that fit
 * (first come, first served) and the rest wait for the same car's next visit. Making it real would need: a lobby
 * display ("car A, ticket 14, next trip"), the keypad showing the turn, and live passengers waiting for their turn
 * instead of their car's first door opening. On every other floor: everyone booked for the car tries to board.
 */
public record Capacity(LoadModel model, LoadReading reading, boolean full, List<OverloadFloor> avoid,
                       Set<Integer> lobbyFloors) {

    // Where a car was overloaded, and who the brain believed was inside then (boarders on that floor included)
    public record OverloadFloor(int floor, Set<String> riderIds) {
        public OverloadFloor {
            riderIds = Set.copyOf(riderIds);
        }
    }

    public Capacity {
        avoid = List.copyOf(avoid);
        lobbyFloors = Set.copyOf(lobbyFloors);
    }

    // Only the rule: no reading, not full, nothing to avoid, no lobby floors
    public static Capacity of(LoadModel model) {
        return new Capacity(model, LoadReading.NONE, false, List.of(), Set.of());
    }

    // The default everywhere a planner is used on its own (tests, old callers): the 3-request rule only
    public static final Capacity DEFAULT = of(LoadModel.DEFAULT);

    /**
     * Who boards when the car stops at `floor`, out of the parties waiting there for it. (Selectively, only for lobby floors)
     * ridersAfterAlighting: who is inside once this stop's riders have got off.
     * Ordinary floor: everyone waiting (they all try; allows() then says whether that fits).
     * Lobby floor: the longest-waiting parties, in order, as long as they fit; the first one who doesn't fit and
     * everyone behind them wait for a later visit. An empty car always takes at least the first in line.
     */
    public List<Request> boardersAt(int floor, List<Request> waitingHere, Collection<Request> ridersAfterAlighting) {
        if (!lobbyFloors.contains(floor)) return waitingHere;
        List<Request> line = new ArrayList<>(waitingHere);
        line.sort(Comparator.comparingDouble(Request::getArrivalTime));
        List<Request> riders = new ArrayList<>(ridersAfterAlighting);
        List<Request> boarding = new ArrayList<>();
        for (Request r : line) {
            riders.add(r);
            if (!model.fits(riders, reading)) break;
            boarding.add(r);
        }
        return boarding;
    }

    /**
     * Does a whole route respect the rules, starting with `inside` in the car? (`inside` is not changed.)
     * Used where a finished route has to be checked: the insertion candidates and the brain's plan check.
     */
    public boolean allowsRoute(Collection<Request> inside, List<Stop> route) {
        List<Request> riders = new ArrayList<>(inside);
        for (int i = 0; i < route.size(); i++) {
            Stop s = route.get(i);
            riders.removeAll(s.getAlighting());
            riders.addAll(s.getBoarding());
            if (!allows(i == 0, s.getFloor(), s.getBoarding(), s.getAlighting(), riders)) return false;
        }
        return true;
    }

    /**
     * Is this stop allowed?
     * first: it would be the car's next stop; ridersAfter: who is inside once this stop is done.
     */
    public boolean allows(boolean first, int floor, Collection<Request> boarding, Collection<Request> alighting,
                          Collection<Request> ridersAfter) {
        if (first && full && alighting.isEmpty()) return false;     // bypass: a full car drops off first
        if (boarding.isEmpty()) return true;                         // only dropoffs never overfill
        if (!model.fits(ridersAfter, reading)) return false;
        for (OverloadFloor o : avoid) {
            if (o.floor() != floor) continue;
            for (Request r : ridersAfter) {
                if (o.riderIds().contains(r.getRequestId())) return false;   // someone from the overload is still in
            }
        }
        return true;
    }
}
