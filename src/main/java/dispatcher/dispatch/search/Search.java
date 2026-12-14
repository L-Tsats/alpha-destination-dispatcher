package dispatcher.dispatch.search;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import dispatcher.dispatch.eval.Evaluator; // Used for running it's code to supply values while the search is running!
import dispatcher.dispatch.eval.Capacity;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Riders;
import dispatcher.dispatch.eval.Status;
import dispatcher.dispatch.eval.Stop;

public class Search {
    private final Evaluator evaluator;
    private List<Stop> bestRoute;
    private double bestScore = Double.POSITIVE_INFINITY;
    private PlanEvaluation bestplPlanEvaluation;

    private long deadlineNanos = Long.MAX_VALUE;  // "no limit" by default
    private boolean aborted;

    private BooleanSupplier cancelCheck = () -> false;   // default: never cancel

    private int startFloor;
    private double currentTime;

    // The car's load rules (set by the brain before each search): capacity, bypass when full, overload floors
    private Capacity capacity = Capacity.DEFAULT;
    
    public Search(int nFloors) {
        evaluator  = new Evaluator(nFloors);
    }




    public List<Stop> searchBestroute(List<Request> requests, int startFloor, double currentTime, double budgetSeconds) {
        bestplPlanEvaluation = null;
        bestScore = Double.POSITIVE_INFINITY;
        bestRoute = null;
        this.startFloor = startFloor;
        this.currentTime = currentTime;
        this.aborted = false;
        this.deadlineNanos = budgetSeconds > 1e6
                ? Long.MAX_VALUE
                : System.nanoTime() + (long) (budgetSeconds * 1e9);


        List<Request> toPickup = Riders.withStatus(requests, Status.WAITING);
        List<Request> onboard = Riders.withStatus(requests, Status.BOARDED);   // DELIVERED ones are left out
        search(new ArrayList<>(), toPickup, onboard);

        return bestRoute;
    }

    public List<Stop> searchBestroute(List<Request> requests, int startFloor, double currentTime) {
        return searchBestroute(requests, startFloor, currentTime, Double.MAX_VALUE);
    }

    private void search(List<Stop> stopsSoFar, List<Request> toPickup, List<Request> onboard) {
        if (timeIsUp()) return;

        if(toPickup.isEmpty() && onboard.isEmpty()) {
            PlanEvaluation planEval = evaluator.evaluate(stopsSoFar, startFloor, currentTime);
            double score = PlanScorer.deliveryMean(planEval);
            if (score < bestScore) {
                bestScore = score;
                bestRoute = List.copyOf(stopsSoFar);
                bestplPlanEvaluation = planEval;
            }

            return;
        }  
        recurseValidCases(stopsSoFar, toPickup, onboard);

    }

    private void recurseValidCases(List<Stop> stopsSoFar, List<Request> toPickup, List<Request> onboard) {
        // every floor where something can happen next, each floor once
        Set<Integer> floors = new LinkedHashSet<>();
        for (Request r : toPickup) floors.add(r.getFromFloor());
        for (Request r : onboard)  floors.add(r.getToFloor());

        for (int f : floors) {
            List<Request> boarding = new ArrayList<>();
            List<Request> alighting = new ArrayList<>();

            // TODO 1: add every request in toPickup whose pickup floor is f to boarding
            for(Request r : toPickup) {
                if(r.getFromFloor() == f) {
                    boarding.add(r);
                }
            }
            // TODO 2: add every request in onboard whose destination floor is f to alighting
            for(Request r : onboard) {
                if(r.getToFloor() == f) {
                    alighting.add(r);
                }
            }

            List<Request> nextOnboard = new ArrayList<>(onboard);
            nextOnboard.removeAll(alighting);
            nextOnboard.addAll(boarding);

            // everyone waiting here gets on, so they all have to fit (plus bypass and overload floors: see Capacity)
            if (!capacity.allows(stopsSoFar.isEmpty(), f, boarding, alighting, nextOnboard)) continue;

            List<Stop> nextStops = new ArrayList<>(stopsSoFar);
            nextStops.add(new Stop(f, boarding, alighting));

            List<Request> nextToPickup = new ArrayList<>(toPickup);
            nextToPickup.removeAll(boarding);

            search(nextStops, nextToPickup, nextOnboard);
        }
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
