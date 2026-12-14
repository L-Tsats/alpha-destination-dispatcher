package dispatcher.dispatch.eval;

import java.util.ArrayList;
import java.util.Collection;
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
 *     at that moment is still inside (so it can't come back for the same refusal).
 */
public record Capacity(LoadModel model, LoadReading reading, boolean full, List<OverloadFloor> avoid) {

    // Where a car was overloaded, and who the brain believed was inside then (boarders on that floor included)
    public record OverloadFloor(int floor, Set<String> riderIds) {
        public OverloadFloor {
            riderIds = Set.copyOf(riderIds);
        }
    }

    public Capacity {
        avoid = List.copyOf(avoid);
    }

    // Only the rule: no reading, not full, nothing to avoid
    public static Capacity of(LoadModel model) {
        return new Capacity(model, LoadReading.NONE, false, List.of());
    }

    // The default everywhere a planner is used on its own (tests, old callers): the 3-request rule only
    public static final Capacity DEFAULT = of(LoadModel.DEFAULT);

    /**
     * Is this stop allowed?
     * first: it would be the car's next stop; ridersAfter: who is inside once this stop is done.
     */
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

    public boolean allows(boolean first, int floor, Collection<Request> boarding, Collection<Request> alighting,
                          Collection<Request> ridersAfter) {
        if (first && full && alighting.isEmpty()) return false;     // bypass: a full car drops off first
        if (boarding.isEmpty()) return true;                         // only getting off never overfills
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
