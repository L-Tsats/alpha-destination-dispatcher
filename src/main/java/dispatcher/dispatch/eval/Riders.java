package dispatcher.dispatch.eval;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Small helpers about who is where, shared by the planners (Search, DirectionalSearch, InsertionAssigner)
 * and the brain, so each of them doesn't write its own loop.
 */
public final class Riders {
    private Riders() { }

    // The requests with this status, in their order (e.g. WAITING = still to pick up, BOARDED = inside)
    public static List<Request> withStatus(Collection<Request> requests, Status status) {
        List<Request> out = new ArrayList<>();
        for (Request r : requests) {
            if (r.getStatus() == status) out.add(r);
        }
        return out;
    }

    // Who is inside before a route starts: dropped off somewhere in it, but never picked up in it
    public static List<Request> insideBefore(List<Stop> route) {
        Set<Request> boardingSomewhere = new HashSet<>();
        for (Stop s : route) boardingSomewhere.addAll(s.getBoarding());
        List<Request> inside = new ArrayList<>();
        for (Stop s : route) {
            for (Request r : s.getAlighting()) {
                if (!boardingSomewhere.contains(r) && !inside.contains(r)) inside.add(r);
            }
        }
        return inside;
    }
}
