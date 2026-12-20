package dispatcher.dispatch.brain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dispatcher.dispatch.assign.Insertion;
import dispatcher.dispatch.assign.InsertionAssigner;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.dispatch.eval.Request;
import static dispatcher.dispatch.eval.Status.BOARDED;
import static dispatcher.dispatch.eval.Status.DELIVERED;
import static dispatcher.dispatch.eval.Status.WAITING;
import dispatcher.dispatch.eval.Stop;
import dispatcher.dispatch.search.DirectionalSearch;
import dispatcher.dispatch.search.Search;
import dispatcher.timing.Dwell;
import dispatcher.timing.TravelModel;

public class BrainCore {
    private final int nFloors;
    private final int nCars;
    private final LinkedHashMap<String, CarPlan> carPlans = new LinkedHashMap<>();
    private final Search search;
    private final DirectionalSearch directionalSearch;
    private final InsertionAssigner assigner;

    private int requestCounter = 0;
    private final Map<String, Double> waits = new HashMap<>();
    private final Map<String, Double> journeys = new HashMap<>();


    private int overdueSearches = 0;
    private double totalSearchMs = 0.0;
    private double maxSearchMs = 0.0;
    private int maxPending = 0;
    private double totalAssignMs = 0.0;
    private double maxAssignMs = 0.0;

    private Double fixedSearchSeconds = null;
    private Double budgetOverride = null;   // null = use the real budget
    private boolean reSearchEnabled = true;
    private Double reSearchBudgetOverride = null;
    private boolean useInsertionAssignment = true;
    private final Map<String, Stop> lastStops = new HashMap<>();
    private final Map<String, Double> lastArrivals = new HashMap<>();

    private boolean useDirectionalSearch = false;

    // false (default): a request belongs to the car it was first given (indebting), as the live system does.
    // true: a request may still change cars until a car is handed the stop where it boards.
    private boolean nonImmediate = false;

    // wakes: every idle car that now has work, and when it should first ask for its next stop.
    // Immediate mode wakes at most the picked car; non-immediate can hand work to several cars at once.
    // elevatorId: the car that has the new request right now (in non-immediate mode only a current guess).
    public record Ack(String requestId, String elevatorId, Double wakeAt, Map<String, Double> wakes) {
        public Ack(String requestId, String elevatorId, Double wakeAt) {
            this(requestId, elevatorId, wakeAt, wakeAt == null ? Map.of() : Map.of(elevatorId, wakeAt));
        }
    }
    private record Assignment(CarPlan plan, Insertion interim) {}

    private final double[] travelTable;

    public BrainCore(int nFloors, int nCars) {
        this(nFloors, nCars, "");
    }

    // carSuffix is added to every car id: "2" gives A2, B2, ... (the sector number)
    public BrainCore(int nFloors, int nCars, String carSuffix) {
        this.nFloors = nFloors;
        this.nCars = nCars;
        this.search = new Search(nFloors);
        // An interrupted thread stops its search (an experiment's time limit, or a server shutting down)
        this.search.setCancelCheck(() -> Thread.currentThread().isInterrupted());
        this.directionalSearch = new DirectionalSearch();
        this.assigner = new InsertionAssigner(nFloors);
        travelTable = new TravelModel().buildTravelTable(nFloors);

        for(int i = 0; i < nCars; i++) {
            Car car = new Car((char)('A' + i) + carSuffix, 1);
            carPlans.put(car.getId(), new CarPlan(car, false));
        }
    }

    // Statistics Getters
    public int getOverdueSearches() {
        return overdueSearches;
    }

    public double getTotalSearchMs() {
        return totalSearchMs;
    }

    public double getMaxSearchMs() {
        return maxSearchMs;
    }

    public int getMaxPending() {
        return maxPending;
    }

    public double getTotalAssignMs() {
        return totalAssignMs;
    }

    public double getMaxAssignMs() {
        return maxAssignMs;
    }

    // Configuration setters
    public void setDirectionalSearch(boolean useDirectional) {
        this.useDirectionalSearch = useDirectional;
        if (useDirectional) {
            // Reset directions when switching to DirectionalSearch mode
            directionalSearch.resetAllDirections();
        }
    }
    public void setFixedSearchSeconds(Double fixedSearchSeconds) {
        this.fixedSearchSeconds = fixedSearchSeconds;
    }

    public void setBudgetOverride(Double budgetOverride) {
        this.budgetOverride = budgetOverride;
    }

    public void setReSearchBudgetOverride(Double reSearchBudgetOverride) {
        this.reSearchBudgetOverride = reSearchBudgetOverride;
    }

    public void setUseInsertionAssignment(boolean useInsertionAssignment) {
        this.useInsertionAssignment = useInsertionAssignment;
    }

    public void setReSearchEnabled(boolean reSearchEnabled) {
        this.reSearchEnabled = reSearchEnabled;
    }

    public void setNonImmediate(boolean nonImmediate) {
        this.nonImmediate = nonImmediate;
    }

    // Helpers

    public Stop nextStop(String carId) {
        CarPlan plan = carPlans.get(carId);
        Car car = plan.getCar();
        
        if (plan.getRoute().isEmpty()) {
            car.setIdle(true);
            return null;
        }
        return plan.getRoute().remove(0);
    }

    public Car getCar(String carId) {
        return carPlans.get(carId).getCar();
    }

    public PlanEvaluation result() {
        return new PlanEvaluation(waits, journeys);
    }

    public double arrived(String carId, Stop stop, double arrival) {
        CarPlan plan = carPlans.get(carId);
        Car car = plan.getCar();
        car.setDestFloor(stop.getFloor());

        for(Request r : stop.getBoarding()) {
            waits.put(r.getRequestId(), arrival - r.getArrivalTime());
            r.setStatus(BOARDED);
        }
        for(Request r : stop.getAlighting()) {
            journeys.put(r.getRequestId(), arrival - r.getArrivalTime());
            r.setStatus(DELIVERED);
        }

        car.setNextDecisionTime(arrival + Dwell.SECONDS);

        if(reSearchEnabled && plan.isSearchIncomplete()) {
            long t1 = System.nanoTime();
            double reBudget = reSearchBudgetOverride != null ? reSearchBudgetOverride : Dwell.SECONDS;

            
            List<Stop> result = computeRoute(plan.getRequests(), car.getDestFloor(), arrival, reBudget, carId);
            
            double reMs = (System.nanoTime() - t1) / 1_000_000.0;
            totalSearchMs += reMs;
            maxSearchMs = Math.max(maxSearchMs, reMs);

            if(result != null) {
                plan.setRoute(new ArrayList<>(result));
                // DirectionalSearch never aborts, only Search does
                plan.setSearchIncomplete(!useDirectionalSearch && search.wasAborted());
            }
        }

        return car.getNextDecisionTime();
    }

    public Ack submit(int fromFloor, int toFloor, double clockTime, Double nextEventTime) {

        String id = String.format("r-%05d", ++requestCounter);
        Request newRequest = new Request(id, fromFloor, toFloor, clockTime);

        if (nonImmediate) {
            return submitNonImmediate(newRequest, clockTime, nextEventTime);
        }

        long ta = System.nanoTime();
        Assignment chosen = assign(newRequest, carPlans, clockTime);
        double assignMs = (System.nanoTime() - ta) / 1_000_000.0;
        totalAssignMs += assignMs;
        maxAssignMs = Math.max(maxAssignMs, assignMs);

        CarPlan pickedCarPlan = chosen.plan();
        Car pickedCar = pickedCarPlan.getCar();
        pickedCarPlan.getRequests().add(newRequest);
        pickedCarPlan.setRoute(new ArrayList<>(chosen.interim().getRoute()));
        maxPending = Math.max(maxPending, pickedCarPlan.unfinishedCount());

        double budget = budgetOverride != null
            ? budgetOverride
            : (pickedCar.isIdle() ? 1.0 : pickedCar.getNextDecisionTime() - clockTime);

        long t0 = System.nanoTime();
        List<Stop> result = computeRoute(pickedCarPlan.getRequests(), pickedCar.getDestFloor(), clockTime, budget, pickedCar.getId());
        double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;

        totalSearchMs += elapsedMs;
        maxSearchMs = Math.max(maxSearchMs, elapsedMs);

        double d = fixedSearchSeconds != null ? fixedSearchSeconds : elapsedMs / 1000.0;

        boolean late = nextEventTime != null && clockTime + d > nextEventTime;

        if (late || (result == null && !useDirectionalSearch)) {
            overdueSearches++;
        }

        if (late || result == null) {
            // plan not ready in time or no plan found: keep the interim insertion route
            pickedCarPlan.setSearchIncomplete(true);
        } else {
            pickedCarPlan.setRoute(new ArrayList<>(result));
            // DirectionalSearch never aborts, only Search does
            pickedCarPlan.setSearchIncomplete(!useDirectionalSearch && search.wasAborted());
        }

        Double wakeAt = null;
        if (pickedCar.isIdle()) {
            pickedCar.setIdle(false);
            pickedCar.setNextDecisionTime(clockTime + d);
            wakeAt = clockTime + d;
        }

        return new Ack(id, pickedCar.getId(), wakeAt);
    }

    private Ack submitNonImmediate(Request newRequest, double clockTime, Double nextEventTime) {
        // 1. Every request no car has been handed yet goes back into one pool
        List<Request> unassigned = new ArrayList<>(); // Note: later when non-immediate works, maybe we always keep such a list and update it, rather than re-taking it every time
        for (CarPlan plan : carPlans.values()) {
            Iterator<Request> it = plan.getRequests().iterator();
            while (it.hasNext()) {
                Request r = it.next();
                if (r.getStatus() == WAITING) {
                    unassigned.add(r);
                    it.remove();
                }
            }
        }
        unassigned.add(newRequest);
        unassigned.sort(Comparator.comparingDouble(Request::getArrivalTime));   // longest waiter picks first (not yet necessary, but may be later when we only do partial searches)

        List<CarPlan> cars = new ArrayList<>(carPlans.values());   // any number of cars
        int n = cars.size();
        int r = unassigned.size();

        // One memo per car: subset of the pool -> that car's best route for it (each searched only once)
        List<Map<Set<Request>, Graded>> memo = new ArrayList<>();
        for (int c = 0; c < n; c++) memo.add(new HashMap<>());

        // digits[k] = the car pool request k goes to. Counting in base n (n cars) through r digits
        // visits every possible split exactly once: 00..0, 00..1, ..., (n-1)(n-1)..(n-1).
        int[] digits = new int[r];
        int[] bestDigits = null;
        double bestTotal = Double.POSITIVE_INFINITY;
        double searchMs = 0;

        // For every possible split into the cars:
        do {
            // which pool requests each car gets in this split
            List<List<Request>> chosen = new ArrayList<>();
            for (int c = 0; c < n; c++) chosen.add(new ArrayList<>());
            for (int k = 0; k < r; k++) chosen.get(digits[k]).add(unassigned.get(k));

            // 2. Each car's best route for its share (delivery mean inside the car; memoized)
            // Later TODO: get it to work with pickup means (not yet working, because it doesn't care to deliver people)
            // 3. Total score of the sector's cars (delivery TOTAL: means can't be added across cars)
            double total = 0;
            for (int c = 0; c < n && total < bestTotal; c++) {   // stop early once it's already worse
                Set<Request> key = Set.copyOf(chosen.get(c));
                Graded g = memo.get(c).get(key);
                if (g == null) {
                    long t0 = System.nanoTime();
                    g = grade(cars.get(c), chosen.get(c), clockTime);
                    searchMs += (System.nanoTime() - t0) / 1_000_000.0;
                    memo.get(c).put(key, g);
                }
                total += g.total();
            }

            // ...and keep the best split
            if (total < bestTotal) {
                bestTotal = total;
                bestDigits = digits.clone();   // digits keeps changing: keep our own copy
            }
        } while (nextConfig(digits, n));

        if (bestDigits == null) {   // every split was impossible: shouldn't happen (one request alone always fits)
            throw new IllegalStateException("non-immediate: no feasible split for " + r + " requests");
        }

        totalSearchMs += searchMs;
        maxSearchMs = Math.max(maxSearchMs, searchMs);
        double d = fixedSearchSeconds != null ? fixedSearchSeconds : searchMs / 1000.0;
        if (nextEventTime != null && clockTime + d > nextEventTime) overdueSearches++;

        // 4. Apply the winning split to the real plans (the only place they change)
        String newRequestCar = null;
        Map<String, Double> wakes = new HashMap<>();
        for (int c = 0; c < n; c++) {
            CarPlan plan = cars.get(c);
            Car car = plan.getCar();
            List<Request> mine = new ArrayList<>();
            for (int k = 0; k < r; k++) {
                if (bestDigits[k] == c) {
                    mine.add(unassigned.get(k));
                    if (unassigned.get(k) == newRequest) newRequestCar = car.getId();
                }
            }
            plan.getRequests().addAll(mine);
            Graded g = memo.get(c).get(Set.copyOf(mine));
            plan.setRoute(new ArrayList<>(g.route()));
            plan.setSearchIncomplete(g.aborted());   // cut off by the budget: arrived() searches it again
            maxPending = Math.max(maxPending, plan.unfinishedCount());

            // 5. Wake every idle car that now has work
            if (car.isIdle() && !plan.getRoute().isEmpty()) {
                car.setIdle(false);
                car.setNextDecisionTime(clockTime + d);
                wakes.put(car.getId(), clockTime + d);
            }
        }

        // the new request's car is only a current guess: it may still change until its pickup is handed out
        return new Ack(newRequest.getRequestId(), newRequestCar, null, wakes);
    }

    // A car's best route for (its committed riders + these pool requests), and its delivery total
    // aborted: the search was cut off by its time budget (never happens with budgetOverride set huge)
    private record Graded(List<Stop> route, double total, boolean aborted) { }

    private Graded grade(CarPlan plan, List<Request> extra, double clockTime) {
        Car car = plan.getCar();
        List<Request> requests = new ArrayList<>(plan.getRequests());   // committed (BOARDED) + finished ones
        requests.addAll(extra);
        // a busy car can only start this plan once its current stop is done
        double start = Math.max(clockTime, car.getNextDecisionTime());
        double budget = budgetOverride != null
                ? budgetOverride
                : (car.isIdle() ? 1.0 : Math.max(0.05, car.getNextDecisionTime() - clockTime));

        List<Stop> route = search.searchBestroute(requests, car.getDestFloor(), start, budget);
        if (route == null) return new Graded(null, Double.POSITIVE_INFINITY, search.wasAborted());   // impossible (or cut off)
        return new Graded(route, PlanScorer.deliveryTotal(search.getBestPlanEvaluation()), search.wasAborted());
    }

    // Moves digits to the next split, like adding 1 to a number in base n (digit 0 is the lowest).
    // Returns false after the last split (n-1, n-1, ..., n-1): every split has been visited.
    private static boolean nextConfig(int[] digits, int n) {
        for (int k = 0; k < digits.length; k++) {
            digits[k]++;
            if (digits[k] < n) return true;   // no carry: done
            digits[k] = 0;                    // carry into the next digit
        }
        return false;                         // carried past the last digit
    }

    /**
     * Common route computation method that selects between Search and DirectionalSearch.
     */
    private List<Stop> computeRoute(List<Request> requests, int startFloor, double currentTime, double budget, String carId) {
        if (useDirectionalSearch) {
            return directionalSearch.getSuboptimalStops(requests, startFloor, carId);
        } else {
            return search.searchBestroute(requests, startFloor, currentTime, budget);
        }
    }

    private CarPlan pickCar(Map<String, CarPlan> carPlans) {
        int unfinished = Integer.MAX_VALUE;
        CarPlan best = null;
        for(CarPlan plan : carPlans.values()) {
            if(plan.unfinishedCount() < unfinished) {
                unfinished = plan.unfinishedCount();
                best = plan;
            }
        }
        return best;
    }

    private Assignment assign(Request req, Map<String, CarPlan> carPlans, double clock) {
        if (!useInsertionAssignment) {
            CarPlan p = pickCar(carPlans);
            return new Assignment(p, insertInto(p, req, clock));
        }
        Assignment best = null;
        for (CarPlan p : carPlans.values()) {
            Insertion ins = insertInto(p, req, clock);
            if (best == null || ins.getCost() < best.interim().getCost()) {
                best = new Assignment(p, ins);
            }
        }
        return best;
    }

    private Insertion insertInto(CarPlan p, Request req, double clock) {
        Car c = p.getCar();
        return assigner.best(p.getRoute(), req, c.getDestFloor(), Math.max(clock, c.getNextDecisionTime()));
    }

    public Stop lastStop(String carId){
        return lastStops.get(carId);
    }

    // When the elevator reaches the stop it was last given (the brain's predicted arrival)
    public double lastArrival(String carId) {
        return lastArrivals.get(carId);
    }

    public Integer nextDestination(String carId, double now) {
        Stop nextStop = nextStop(carId);
        if (nextStop == null) {
            return null;
        }

        double arrival = now + travelTable[Math.abs(nextStop.getFloor() - getCar(carId).getDestFloor())];
        arrived(carId, nextStop, arrival);
        lastStops.put(carId, nextStop);
        lastArrivals.put(carId, arrival);
        return nextStop.getFloor();
    }

    public boolean hasElevator(String carId) {
        return carPlans.containsKey(carId);
    }

}
