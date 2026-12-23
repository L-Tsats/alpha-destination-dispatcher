package dispatcher.dispatch.assign;

import java.util.ArrayList;
import java.util.List;

import dispatcher.dispatch.eval.Capacity;
import dispatcher.dispatch.eval.Evaluator;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Riders;
import dispatcher.dispatch.eval.Stop;

public class InsertionAssigner {
    private final Evaluator evaluator; // nFloors will be set in evaluateRoute
    private static final double OVER_CAPACITY_PENALTY = 1_000_000.0; // Large enough that any route that fits always wins over one that doesn't
    private static final double FULL_CAR_PENALTY = 100_000.0;        // a car that isn't full always wins over a full one


    public InsertionAssigner(int nFloors) {
        this.evaluator = new Evaluator(nFloors);
    }

    public Insertion best(List<Stop> route, Request req, int startFloor, double startTime) {
        return best(route, req, startFloor, startTime, Capacity.DEFAULT, 1.0);
    }

    /**
     * capacity: the car's load rules (see Capacity). A full car gets FULL_CAR_PENALTY, so new requests go to
     * cars that aren't full whenever there is one, but a full car is never refused (if all are full, it still wins).
     * priority: 1 = normal. Above 1 (a party that was just refused by an overloaded car), the request's own
     * pickup wait counts `priority` times, so it goes to the car that can pick it up soonest.
     */
    public Insertion best(List<Stop> route, Request req, int startFloor, double startTime, Capacity capacity, double priority) {
        int m = route.size();
        double oldTotal = PlanScorer.deliveryTotal(evaluator.evaluate(route, startFloor, startTime));

        Stop pickup = new Stop(req.getFromFloor(), new ArrayList<>(List.of(req)), new ArrayList<>());
        Stop dropoff = new Stop(req.getToFloor(), new ArrayList<>(), new ArrayList<>(List.of(req)));

        List<Stop> bestRoute = null;
        double bestCost = Double.POSITIVE_INFINITY;

        for (int i = 0; i <= m; i++) {          // pickup goes before original stop i (m = at the end)
            for (int j = i; j <= m; j++) {      // dropoff goes before original stop j, after the pickup
                List<Stop> candidate = new ArrayList<>();
                for (int k = 0; k <= m; k++) {
                    if (k == i) candidate.add(pickup);
                    if (k == j) candidate.add(dropoff);
                    if (k < m) candidate.add(route.get(k));
                }
                candidate = mustBoard(candidate, capacity);
                if (candidate == null) continue;   // someone would never board (lobby line) or never get off

                PlanEvaluation eval = evaluator.evaluate(candidate, startFloor, startTime);
                double cost = PlanScorer.deliveryTotal(eval) - oldTotal;
                if (!capacity.allowsRoute(Riders.insideBefore(candidate), candidate)) cost += OVER_CAPACITY_PENALTY;
                if (capacity.full()) cost += FULL_CAR_PENALTY;
                if (priority > 1.0) {
                    Double wait = eval.getPickupWaits().get(req.getRequestId());
                    if (wait != null) cost += (priority - 1.0) * wait;
                }

                if (cost < bestCost) {          // strict <, so ties keep the earliest position
                    bestCost = cost;
                    bestRoute = candidate;
                }
            }
        }
        return new Insertion(bestRoute, bestCost);
    }

    // Rebuilds a route the way it really plays out: at each stop's floor everyone riding there gets off, then
    // everyone waiting there boards (on a lobby floor: the front of the line that fits, see Capacity.boardersAt).
    // Stops left with nobody are dropped. null: someone never boards or never gets off in this order.
    private List<Stop> mustBoard(List<Stop> stops, Capacity capacity) {
        List<Request> waiting = new ArrayList<>();   // will board somewhere in this route
        List<Request> onboard = new ArrayList<>();   // already in the car before the route starts
        for (Stop s : stops) waiting.addAll(s.getBoarding());
        for (Stop s : stops) {
            for (Request r : s.getAlighting()) {
                if (!waiting.contains(r) && !onboard.contains(r)) onboard.add(r);
            }
        }

        List<Stop> result = new ArrayList<>();
        for (Stop s : stops) {
            int f = s.getFloor();
            List<Request> boarding = new ArrayList<>();
            List<Request> alighting = new ArrayList<>();

            for (Request r : onboard) {
                if (r.getToFloor() == f) alighting.add(r);
            }
            List<Request> afterAlighting = new ArrayList<>(onboard);
            afterAlighting.removeAll(alighting);
            List<Request> waitingHere = new ArrayList<>();
            for (Request r : waiting) {
                if (r.getFromFloor() == f) waitingHere.add(r);
            }
            boarding.addAll(capacity.boardersAt(f, waitingHere, afterAlighting));

            if (boarding.isEmpty() && alighting.isEmpty()) continue;   // nothing happens here any more

            onboard.removeAll(alighting);
            waiting.removeAll(boarding);
            onboard.addAll(boarding);
            result.add(new Stop(f, boarding, alighting));
        }
        if (!waiting.isEmpty() || !onboard.isEmpty()) return null;
        return result;
    }


}
