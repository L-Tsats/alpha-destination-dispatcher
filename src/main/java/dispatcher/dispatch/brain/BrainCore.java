package dispatcher.dispatch.brain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dispatcher.dispatch.assign.Insertion;
import dispatcher.dispatch.assign.InsertionAssigner;
import dispatcher.dispatch.eval.Capacity;
import dispatcher.dispatch.eval.LoadModel;
import dispatcher.dispatch.eval.LoadReading;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Riders;
import static dispatcher.dispatch.eval.Status.BOARDED;
import static dispatcher.dispatch.eval.Status.DELIVERED;
import static dispatcher.dispatch.eval.Status.WAITING;
import dispatcher.dispatch.eval.Stop;
import dispatcher.dispatch.search.DirectionalSearch;
import dispatcher.dispatch.search.Search;
import dispatcher.timing.Physics;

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
    private Double budgetCap = null;        // null = no cap (see setBudgetCap)
    private boolean reSearchEnabled = true;
    private Double reSearchBudgetOverride = null;
    private boolean useInsertionAssignment = true;
    private final Map<String, Stop> lastStops = new HashMap<>();
    private final Map<String, Double> lastArrivals = new HashMap<>();

    private boolean useDirectionalSearch = false;

    // The capacity rule every planner uses (default: the old 3-request rule)
    private LoadModel loadModel = LoadModel.DEFAULT;
    private Set<Integer> lobbyFloors = Set.of();   // floors with a booked queue (this brain's own floor numbers)
    private int weightReplans = 0;   // re-searches because a weight reading broke the plan

    // Overload handling (needs cars that report their load). See Capacity for the planner side.
    private double ratedKg = 630.0;
    private double fullFraction = 0.8;              // a reading at or above 80% of the rating: the car is FULL (bypass)
    private double priorityWindowSeconds = 30.0;    // a matching request this soon after an overload is the refused party
    private static final double DEPARTURE_REPLAN_SECONDS = 0.2;   // budget of a re-plan while the car waits to leave
    private double priorityWeight = 2.0;            // its pickup wait counts this many times when choosing its car
    private boolean attachSteppedOutWeight = true;  // also give it the weight that stepped out (on by default)
    private int priorityMatches = 0;

    // An overload the brain heard about: where, when, where everyone inside was going, and how much stepped out
    private record OverloadEvent(int floor, double time, Set<Integer> destinations, double steppedOutKg) { }
    private final List<OverloadEvent> overloads = new ArrayList<>();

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
        this(nFloors, nCars, 0);
    }

    // firstCar: how many cars come before this brain's in the building, so the letters carry on across sectors:
    // 0 names the cars A, B, C, ..., 4 names them E, F, G, ... (the first four belong to another sector)
    public BrainCore(int nFloors, int nCars, int firstCar) {
        this.nFloors = nFloors;
        this.nCars = nCars;
        this.search = new Search(nFloors);
        // An interrupted thread stops its search (an experiment's time limit, or a server shutting down)
        this.search.setCancelCheck(() -> Thread.currentThread().isInterrupted());
        this.directionalSearch = new DirectionalSearch();
        this.assigner = new InsertionAssigner(nFloors);
        travelTable = Physics.travelTable(nFloors);

        for(int i = 0; i < nCars; i++) {
            Car car = new Car(String.valueOf((char) ('A' + firstCar + i)), 1);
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

    // At most this many real seconds per search, whatever the budget would be (null = no cap).
    // Unlike budgetOverride (which stops a search mid-way in the runner because anew even occured), it only shortens long budgets.
    public void setBudgetCap(Double budgetCap) {
        this.budgetCap = budgetCap;
    }

    private double capped(double budget) {
        return budgetCap == null ? budget : Math.min(budget, budgetCap);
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

    public void setLoadModel(LoadModel loadModel) {
        this.loadModel = loadModel;
    }

    public int getWeightReplans() {
        return weightReplans;
    }

    public int getPriorityMatches() {
        return priorityMatches;
    }

    public void setAttachSteppedOutWeight(boolean attach) {
        this.attachSteppedOutWeight = attach;
    }

    // The car's load rules right now (what every planner gets)
    private Capacity capacity(Car car) {
        LoadReading reading = car.getLoadReading();
        boolean full = !Double.isNaN(reading.kg()) && !reading.riderIds().isEmpty()
                && reading.kg() >= fullFraction * ratedKg;
        return new Capacity(loadModel, reading, full, car.getOverloadFloors(), lobbyFloors); // Either party-cap or weight-cap
    }

    // For tests: the load rules the planners would get for this car right now
    Capacity capacityFor(String carId) {
        return capacity(getCar(carId));
    }

    // Floors with a booked queue (see Capacity): the ground floor, and in the tower the transfer floors.
    // Empty (the default): no lobby rule anywhere, everyone waiting at a floor boards at the car's first visit.
    public void setLobbyFloors(Set<Integer> lobbyFloors) {
        this.lobbyFloors = Set.copyOf(lobbyFloors);
    }

    // A new request from an overload floor, soon after, going where someone inside was going: the refused party.
    // Each overload matches at most once. Returns the request's priority (1 = normal).
    private double matchOverload(Request r, double now) {
        overloads.removeIf(o -> now - o.time() > priorityWindowSeconds);
        for (var it = overloads.iterator(); it.hasNext(); ) {
            OverloadEvent o = it.next();
            if (o.floor() == r.getFromFloor() && o.destinations().contains(r.getToFloor())) {
                it.remove();
                priorityMatches++;
                if (attachSteppedOutWeight) r.setKnownKg(o.steppedOutKg());   // all that stepped out: on the safe side
                return priorityWeight;
            }
        }
        return 1.0;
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

    // What the brain believes about one car right now: a prediction, not a measurement.
    // floor: the last floor it sent the car to (where the car is or is heading); nextFloor: the stop after that,
    // null if none; booked: parties given to this car and not delivered yet
    public record CarSummary(String id, int floor, boolean idle, Integer nextFloor, int booked) { }

    // One summary per car, in car order
    public List<CarSummary> carSummaries() {
        List<CarSummary> list = new ArrayList<>();
        for (CarPlan plan : carPlans.values()) {
            Car car = plan.getCar();
            Integer next = plan.getRoute().isEmpty() ? null : plan.getRoute().get(0).getFloor();
            list.add(new CarSummary(car.getId(), car.getDestFloor(), car.isIdle(), next, plan.unfinishedCount()));
        }
        return list;
    }

    // How many parties (passengers) the capacity rule lets into a car at once; 0 for the weight rule
    public int requestCap() {
        return loadModel.maxRequests();
    }

    // ---------- push mode: the elevator orders its own stops and only tells us what happened ----------
    // Its events replace the brain's own model of the car: where it is, who got in, who got out. The brain still
    // keeps a planned route for the car, so the cost of giving it a new request can be estimated (approximately:
    // the elevator may visit the stops in another order).

    // An event from a car. pickedUp: true for PICKED_UP, false for DROPPED_OFF; requestId null for IDLE.
    // floor: the brain's own floor number (from 1). Repeated or unknown events change nothing.
    public void reported(String carId, String requestId, boolean pickedUp, int floor, double now) {
        CarPlan plan = carPlans.get(carId);
        if (plan == null) return;
        Car car = plan.getCar();
        car.setDestFloor(floor);
        car.setNextDecisionTime(now);
        if (requestId != null) {
            for (Request r : plan.getRequests()) {
                if (!r.getRequestId().equals(requestId)) continue;
                if (pickedUp && r.getStatus() == WAITING) {
                    waits.put(r.getRequestId(), now - r.getArrivalTime());
                    r.setStatus(BOARDED);
                } else if (!pickedUp && r.getStatus() != DELIVERED) {
                    waits.putIfAbsent(r.getRequestId(), now - r.getArrivalTime());   // a pickup we never heard of
                    journeys.put(r.getRequestId(), now - r.getArrivalTime());
                    r.setStatus(DELIVERED);
                }
            }
        }
        refreshAfterReport(plan, now);
    }

    // A request whose assignment never reached its car: forget it (no wait or journey is recorded)
    public void abandon(String carId, String requestId, double now) {
        CarPlan plan = carPlans.get(carId);
        if (plan == null) return;
        for (Request r : plan.getRequests()) {
            if (r.getRequestId().equals(requestId)) r.setStatus(DELIVERED);
        }
        refreshAfterReport(plan, now);
    }

    // After an event: the car is idle if nothing is left for it, otherwise its route is planned again from where it is
    private void refreshAfterReport(CarPlan plan, double now) {
        if (plan.unfinishedCount() == 0) {
            plan.setRoute(new ArrayList<>());
            plan.getCar().setIdle(true);
        } else {
            plan.getCar().setIdle(false);
            replan(plan, now, DEPARTURE_REPLAN_SECONDS);
        }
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

        car.setNextDecisionTime(arrival + Physics.dwellSeconds());

        // the last search for this car was cut short: try again while the doors are open
        if(reSearchEnabled && plan.isSearchIncomplete()) {
            replan(plan, arrival, Physics.dwellSeconds());   // the doors are open for this long anyway
        }

        return car.getNextDecisionTime();
    }

    public Ack submit(int fromFloor, int toFloor, double clockTime, Double nextEventTime) {

        String id = String.format("r-%05d", ++requestCounter);
        Request newRequest = new Request(id, fromFloor, toFloor, clockTime);

        if (nonImmediate) {
            return submitNonImmediate(newRequest, clockTime, nextEventTime);
        }

        double priority = matchOverload(newRequest, clockTime);
        long ta = System.nanoTime();
        Assignment chosen = assign(newRequest, carPlans, clockTime, priority);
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

        Timed timed = timedRoute(pickedCarPlan, clockTime, budget);
        List<Stop> result = timed.route();
        double elapsedMs = timed.ms();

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

        search.setCapacity(capacity(car));
        List<Stop> route = search.searchBestroute(requests, car.getDestFloor(), start, capped(budget));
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

    // ---------- planning one car's route ----------

    private record Timed(List<Stop> route, double ms) { }

    // The car's best route from where it will be (its destination floor), with Search or DirectionalSearch,
    // under its load rules. The time it took is added to the search statistics. null: no plan came out.
    private Timed timedRoute(CarPlan plan, double startTime, double budget) {
        budget = capped(budget);
        Car car = plan.getCar();
        Capacity cap = capacity(car);
        long t0 = System.nanoTime();
        List<Stop> route;
        if (useDirectionalSearch) {
            route = directionalSearch.getSuboptimalStops(plan.getRequests(), car.getDestFloor(), car.getId(), cap);
        } else {
            search.setCapacity(cap);
            // the car's current route (e.g. the insertion route) lets the search skip everything worse than it
            route = search.searchBestroute(plan.getRequests(), car.getDestFloor(), startTime, budget, plan.getRoute());
        }
        double ms = (System.nanoTime() - t0) / 1_000_000.0;
        totalSearchMs += ms;
        maxSearchMs = Math.max(maxSearchMs, ms);
        return new Timed(route, ms);
    }

    // Plans the car's route again. Keeps the old route if no plan came out.
    // budget: seconds the search may take (reSearchBudgetOverride replaces it when set)
    private void replan(CarPlan plan, double startTime, double budget) {
        if (reSearchBudgetOverride != null) budget = reSearchBudgetOverride;
        List<Stop> result = timedRoute(plan, startTime, budget).route();
        if (result != null) {
            plan.setRoute(new ArrayList<>(result));
            // DirectionalSearch never aborts, only Search does
            plan.setSearchIncomplete(!useDirectionalSearch && search.wasAborted());
        }
    }

    // Does the car's remaining route still respect its load rules (latest reading, full, overload floors)?
    private boolean routeFits(CarPlan plan) {
        List<Request> inside = Riders.withStatus(plan.getRequests(), BOARDED);
        return capacity(plan.getCar()).allowsRoute(inside, plan.getRoute());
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

    private Assignment assign(Request req, Map<String, CarPlan> carPlans, double clock, double priority) {
        if (!useInsertionAssignment) {
            CarPlan p = pickCar(carPlans);
            return new Assignment(p, insertInto(p, req, clock, priority));
        }
        Assignment best = null;
        for (CarPlan p : carPlans.values()) {
            Insertion ins = insertInto(p, req, clock, priority);
            if (best == null || ins.getCost() < best.interim().getCost()) {
                best = new Assignment(p, ins);
            }
        }
        return best;
    }

    private Insertion insertInto(CarPlan p, Request req, double clock, double priority) {
        Car c = p.getCar();
        return assigner.best(p.getRoute(), req, c.getDestFloor(), Math.max(clock, c.getNextDecisionTime()),
                capacity(c), priority);
    }

    public Stop lastStop(String carId){
        return lastStops.get(carId);
    }

    // When the elevator reaches the stop it was last given (the brain's predicted arrival)
    public double lastArrival(String carId) {
        return lastArrivals.get(carId);
    }

    public Integer nextDestination(String carId, double now) {
        return nextDestination(carId, now, null, null);
    }

    public Integer nextDestination(String carId, double now, Double loadKg) {
        return nextDestination(carId, now, loadKg, null);
    }

    /**
     * loadKg: what the car's weight sensor reads as its doors close (null: the car doesn't report).
     * peakKg: only if the car was overloaded at the stop it is leaving: the load before anyone stepped out.
     * Both are matched with who the brain believes is inside right now (before the next stop's changes).
     */
    public Integer nextDestination(String carId, double now, Double loadKg, Double peakKg) {
        if (loadKg != null) {
            CarPlan plan = carPlans.get(carId);
            recordReading(plan, now, loadKg, peakKg);

            // The reading may break the plan (a heavy party got in, the car is full, an overload floor is next).
            // Plan again BEFORE handing out the next stop, otherwise that stop would already be on its way.
            if (!routeFits(plan)) {
                weightReplans++;
                replan(plan, now, DEPARTURE_REPLAN_SECONDS);   // the car is ready to leave: keep it short
            }
        }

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

    // The car's doors just closed with loadKg inside (and peakKg before anyone stepped out, if it was overloaded).
    // Matched with who the brain believes is inside now. Updates the reading and the car's overload floors.
    private void recordReading(CarPlan plan, double now, double loadKg, Double peakKg) {
        Car car = plan.getCar();
        Set<String> riders = new HashSet<>();
        Set<Integer> destinations = new HashSet<>();
        for (Request r : Riders.withStatus(plan.getRequests(), BOARDED)) {
            riders.add(r.getRequestId());
            destinations.add(r.getToFloor());
        }
        car.setLoadReading(new LoadReading(riders, loadKg));

        // An overload here: remember the floor for this car (no pickups there while these riders are inside),
        // and expect the refused party to press again soon (we don't know who got out: everyone's destination counts)
        if (peakKg != null) {
            int floor = car.getDestFloor();
            car.getOverloadFloors().add(new Capacity.OverloadFloor(floor, riders));
            overloads.add(new OverloadEvent(floor, now, destinations, peakKg - loadKg));
        }
        // forget overload floors once everyone who was inside then has got out
        car.getOverloadFloors().removeIf(o -> Collections.disjoint(o.riderIds(), riders));
    }

    public boolean hasElevator(String carId) {
        return carPlans.containsKey(carId);
    }

}
