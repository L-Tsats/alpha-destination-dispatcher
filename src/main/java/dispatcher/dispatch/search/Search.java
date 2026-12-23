package dispatcher.dispatch.search;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import dispatcher.dispatch.eval.Capacity;
import dispatcher.dispatch.eval.Evaluator; // Used for running it's code to supply values while the search is running!
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Riders;
import dispatcher.dispatch.eval.Status;
import dispatcher.dispatch.eval.Stop;
import dispatcher.timing.Dwell;
import dispatcher.timing.TravelModel;

/**
 * Exhaustive tree search over the order of a car's stops (every floor where someone gets on or off),
 * keeping the route with the lowest delivery mean. Exact, but with BRANCH AND BOUND:
 *
 * Along every branch it keeps the clock and the delivery times so far. Before going deeper it adds a
 * lower bound for everyone not delivered yet (riders: straight to their floor; waiting: straight to their
 * floor, one dwell, straight on). If even that can't beat the best route found so far (or the route the
 * brain already has, the "hint"), the whole branch is skipped. Complete routes are still scored by the
 * Evaluator in the same order as before, so the chosen route is exactly the one the full search would pick;
 * it just gets there without looking at routes that can't win.
 */
public class Search {
    private static final double EPS = 1e-7;   // only skip branches that are worse by more than rounding

    private final Evaluator evaluator;
    private final double[] travelTable;       // the same physics the Evaluator uses
    private List<Stop> bestRoute;
    private double bestScore = Double.POSITIVE_INFINITY;
    private PlanEvaluation bestplPlanEvaluation;

    private long deadlineNanos = Long.MAX_VALUE;  // "no limit" by default
    private boolean aborted;

    private BooleanSupplier cancelCheck = () -> false;   // default: never cancel

    private int startFloor;
    private double currentTime;
    private int nRequests;                        // everyone this route delivers (the mean divides by this)
    private double hintScore = Double.POSITIVE_INFINITY;   // delivery mean of a known valid route (skip anything worse)

    // statistics of the last search (for measuring the pruning)
    private long leaves;
    private long pruned;
    private boolean pruning = true;   // false: the plain full search (tests compare the two)

    // The car's load rules (set by the brain before each search): capacity, bypass when full, overload floors
    private Capacity capacity = Capacity.DEFAULT;

    public Search(int nFloors) {
        evaluator  = new Evaluator(nFloors);
        travelTable = new TravelModel().buildTravelTable(nFloors);
    }

    public List<Stop> searchBestroute(List<Request> requests, int startFloor, double currentTime, double budgetSeconds) {
        return searchBestroute(requests, startFloor, currentTime, budgetSeconds, null);
    }

    /**
     * hint: a route the caller already has for exactly these requests (e.g. the insertion route), or null.
     * If it is valid under the car's load rules, nothing worse than it is explored.
     */
    public List<Stop> searchBestroute(List<Request> requests, int startFloor, double currentTime, double budgetSeconds,
                                      List<Stop> hint) {
        bestplPlanEvaluation = null;
        bestScore = Double.POSITIVE_INFINITY;
        bestRoute = null;
        this.startFloor = startFloor;
        this.currentTime = currentTime;
        this.aborted = false;
        this.leaves = 0;
        this.pruned = 0;
        this.deadlineNanos = budgetSeconds > 1e6
                ? Long.MAX_VALUE
                : System.nanoTime() + (long) (budgetSeconds * 1e9);

        List<Request> toPickup = Riders.withStatus(requests, Status.WAITING);
        List<Request> onboard = Riders.withStatus(requests, Status.BOARDED);   // DELIVERED ones are left out
        nRequests = toPickup.size() + onboard.size();
        hintScore = scoreIfValid(hint, toPickup, onboard);

        search(new ArrayList<>(), toPickup, onboard, currentTime, startFloor, 0.0);

        // Safety net: the hint should always be a route this search can build, but if it ever beat every one
        // of them, nothing would have been kept. Then search again without it.
        if (bestRoute == null && !aborted && hintScore < Double.POSITIVE_INFINITY) {
            hintScore = Double.POSITIVE_INFINITY;
            search(new ArrayList<>(), toPickup, onboard, currentTime, startFloor, 0.0);
        }
        // Out of time before anything better than the hint turned up: null, as before (the caller keeps
        // the route it has, which is the hint, and counts the search as overdue)
        return bestRoute;
    }

    public List<Stop> searchBestroute(List<Request> requests, int startFloor, double currentTime) {
        return searchBestroute(requests, startFloor, currentTime, Double.MAX_VALUE);
    }

    // clock: when the car leaves its last stop; floor: where that is; deliveredSum: delivery times so far
    private void search(List<Stop> stopsSoFar, List<Request> toPickup, List<Request> onboard,
                        double clock, int floor, double deliveredSum) {
        if (timeIsUp()) return;

        if(toPickup.isEmpty() && onboard.isEmpty()) {
            leaves++;
            PlanEvaluation planEval = evaluator.evaluate(stopsSoFar, startFloor, currentTime);
            double score = PlanScorer.deliveryMean(planEval);
            if (score < bestScore) {
                bestScore = score;
                bestRoute = List.copyOf(stopsSoFar);
                bestplPlanEvaluation = planEval;
            }

            return;
        }
        recurseValidCases(stopsSoFar, toPickup, onboard, clock, floor, deliveredSum);

    }

    private void recurseValidCases(List<Stop> stopsSoFar, List<Request> toPickup, List<Request> onboard,
                                   double clock, int floor, double deliveredSum) {
        // every floor where something can happen next, each floor once
        Set<Integer> floors = new LinkedHashSet<>();
        for (Request r : toPickup) floors.add(r.getFromFloor());
        for (Request r : onboard)  floors.add(r.getToFloor());

        for (int f : floors) {
            List<Request> boarding = new ArrayList<>();
            List<Request> alighting = new ArrayList<>();

            for(Request r : onboard) {
                if(r.getToFloor() == f) {
                    alighting.add(r);
                }
            }
            List<Request> nextOnboard = new ArrayList<>(onboard);
            nextOnboard.removeAll(alighting);

            List<Request> waitingHere = new ArrayList<>();
            for(Request r : toPickup) {
                if(r.getFromFloor() == f) {
                    waitingHere.add(r);
                }
            }
            boarding.addAll(capacity.boardersAt(f, waitingHere, nextOnboard));
            if (boarding.isEmpty() && alighting.isEmpty()) continue;   // a lobby visit where nobody fits: pointless
            nextOnboard.addAll(boarding);

            // everyone waiting here gets on, so they all have to fit (plus bypass and overload floors: see Capacity)
            if (!capacity.allows(stopsSoFar.isEmpty(), f, boarding, alighting, nextOnboard)) continue;

            List<Request> nextToPickup = new ArrayList<>(toPickup);
            nextToPickup.removeAll(boarding);

            // the clock at this stop, exactly as the Evaluator counts it
            double arrive = clock + travelTable[Math.abs(f - floor)];
            double sum = deliveredSum;
            for (Request r : alighting) sum += arrive - r.getArrivalTime();
            double leave = arrive + Dwell.SECONDS;

            // branch and bound: when even the best case for everyone left can't beat what we already have
            double bound = sum + remainingLowerBound(nextToPickup, nextOnboard, leave, f);
            if (pruning && bound / nRequests > Math.min(bestScore, hintScore) + EPS) {
                pruned++;
                continue;
            }

            List<Stop> nextStops = new ArrayList<>(stopsSoFar);
            nextStops.add(new Stop(f, boarding, alighting));

            search(nextStops, nextToPickup, nextOnboard, leave, f, sum);
        }
    }

    // The least delivery time everyone not delivered yet can still get, leaving `floor` at `clock`.
    // Riders: straight to their floor. Waiting: straight to their floor, a dwell there, straight to their destination.
    // (Extra stops only add time, and one trip over a distance never takes longer than several shorter ones.)
    private double remainingLowerBound(List<Request> toPickup, List<Request> onboard, double clock, int floor) {
        double sum = 0;
        for (Request r : onboard) {
            sum += clock + travelTable[Math.abs(r.getToFloor() - floor)] - r.getArrivalTime();
        }
        for (Request r : toPickup) {
            sum += clock + travelTable[Math.abs(r.getFromFloor() - floor)] + Dwell.SECONDS
                    + travelTable[Math.abs(r.getToFloor() - r.getFromFloor())] - r.getArrivalTime();
        }
        return sum;
    }

    // The hint's delivery mean if it is a route this search could build for these requests; otherwise infinity
    private double scoreIfValid(List<Stop> hint, List<Request> toPickup, List<Request> onboard) {
        if (hint == null || hint.isEmpty()) return Double.POSITIVE_INFINITY;
        Set<Request> boards = new HashSet<>();
        Set<Request> alights = new HashSet<>();
        for (Stop s : hint) {
            boards.addAll(s.getBoarding());
            alights.addAll(s.getAlighting());
        }
        Set<Request> everyone = new HashSet<>(toPickup);
        everyone.addAll(onboard);
        if (!boards.equals(new HashSet<>(toPickup)) || !alights.equals(everyone)) return Double.POSITIVE_INFINITY;
        if (!capacity.allowsRoute(onboard, hint)) return Double.POSITIVE_INFINITY;
        return PlanScorer.deliveryMean(evaluator.evaluate(hint, startFloor, currentTime));
    }


    public List<Stop> getBestRoute() {
        return bestRoute;
    }

    public double getBestScore() {
        return bestScore;
    }

    public PlanEvaluation getBestPlanEvaluation() {
        return bestplPlanEvaluation;
    }

    // How many complete routes the last search scored, and how many branches it skipped (optimization helpers)
    public long getLeaves() { return leaves; }
    public long getPruned() { return pruned; }

    // Branch and bound on (default) or off. Off is only for checking that both pick the same route.
    void setPruning(boolean pruning) { this.pruning = pruning; }

    // Used by every search from now on (default: requests(3), no reading, nothing else)
    public void setCapacity(Capacity capacity) {
        this.capacity = capacity;
    }

    public void setCancelCheck(BooleanSupplier cancelCheck) {
        this.cancelCheck = cancelCheck;
    }

    private boolean timeIsUp() {
        if (!aborted && System.nanoTime() > deadlineNanos || cancelCheck.getAsBoolean()) {
            aborted = true;
        }
        return aborted;
    }

    public boolean wasAborted() { return aborted; }
    
}
