package dispatcher.sim.runner;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;

import dispatcher.building.Building;
import dispatcher.dispatch.brain.BrainCore;
import dispatcher.dispatch.eval.LoadModel;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Stop;
import dispatcher.sim.traffic.Passenger;

/**
 * Fast, in-process driver of the brain: it owns the clock and the event queue,
 * plays the passengers and the elevators in virtual time, and asks BrainCore for every decision.
 *
 * It also plays REALITY: true weights, who is really inside each elevator, parties stepping out
 * when the elevator is overweight. run() returns the TRUE waits and journeys (from each party's
 * first keypad press); the brain's own view is available from getBrainResult().
 */
public class Runner {
    private final int nFloors;
    private final int totalCars;
    private final Building building;          // null: one brain with nFloors and totalCars (the old way)
    private BrainCore brain;                  // the first (or only) sector's brain
    private List<BrainCore> brains;           // sector -> its brain
    private Map<String, Integer> sectorOfCar; // car id -> its sector

    // Settings, forwarded to a fresh BrainCore at the start of every run
    private Double fixedSearchSeconds = null;
    private Double budgetOverride = null;   // null = use the real budget
    private Double budgetCap = null;        // null = no cap on real seconds per search
    private boolean reSearchEnabled = true;
    private Double reSearchBudgetOverride = null;
    private boolean useInsertionAssignment = true;
    private boolean nonImmediate = false;   // true: requests may change cars until their pickup is handed out
    private LoadModel loadModel = LoadModel.DEFAULT;   // the brain's capacity rule
    private boolean reportLoad = true;      // cars tell the brain their true load each time their doors close

    // Reality settings (placeholders)
    private double ratingKg = 630.0;           // unverified rating
    private double recheckSeconds = 3.0;       // extra door time per party stepping out
    private double reRequestDelaySeconds = 10.0; // a party that stepped out presses the keypad again after this
    private boolean randomStepOut = true;      // true: a random newcomer steps out; false: the last one in the list
    private long stepOutSeed = 1;              // same seed, same run
    private Random stepOutRandom;

    // Ground-truth stats, sim side only: the brain never sees these
    private int overweightDepartures = 0;      // departures still over the rating (only a single heavy party can cause this)
    private int overweightChecks = 0;          // stops where the load was over the rating before anyone stepped out
    private int repeatRefusals = 0;            // parties that were refused more than once (counted when it reaches 2)
    private Map<Passenger, Integer> refusals = new HashMap<>();   // party -> how many times it stepped out
    private int stepOuts = 0;                  // parties that stepped out
    private double maxLoadKg = 0.0;            // highest load at departure

    // Livelock guard: refusals keep happening while nobody arrives anywhere for this long (simulated seconds).
    // (A count of step-outs misfired: one crowded lobby stop can refuse many parties at once, then move on.)
    private static final double LIVELOCK_SECONDS = 30 * 60;
    private double firstStepOutSinceDelivery = Double.NaN;   // NaN: no step-out since the last arrival

    // Booked queues on lobby floors (see Capacity): the ground floor and the tower's transfer floors
    private boolean lobbyQueues = true;

    // Thrown instead of looping forever (e.g. a weight-blind brain sending a car back to the same refusal)
    public static class LivelockException extends RuntimeException {
        public LivelockException(String message) { super(message); }
    }

    private boolean attachSteppedOutWeight = true;    // forwarded to the brains

    public Runner(int nFloors) {
        this(nFloors, 1);
    }

    public Runner(int nFloors, int totalCars) {
        this.nFloors = nFloors;
        this.totalCars = totalCars;
        this.building = null;
    }

    // One of the three buildings. TOWER runs one brain per sector and passengers change at boundary floors.
    public Runner(Building building) {
        this.nFloors = building.floors();
        this.totalCars = building.cars();
        this.building = building;
    }

    public PlanEvaluation run(List<Passenger> passengers, boolean directionalSearch) {
        brains = new ArrayList<>();
        sectorOfCar = new HashMap<>();
        int sectors = building == null ? 1 : building.sectorCount();
        for (int s = 0; s < sectors; s++) {
            int firstCar = building == null ? 0 : building.firstCar(s);
            int floors = building == null ? nFloors : building.sectorFloors(s);
            int cars = building == null ? totalCars : building.carsInSector(s);
            BrainCore b = new BrainCore(floors, cars, firstCar);
            b.setDirectionalSearch(directionalSearch);
            b.setFixedSearchSeconds(fixedSearchSeconds);
            b.setBudgetOverride(budgetOverride);
            b.setBudgetCap(budgetCap);
            b.setReSearchBudgetOverride(reSearchBudgetOverride);
            b.setReSearchEnabled(reSearchEnabled);
            b.setUseInsertionAssignment(useInsertionAssignment);
            b.setNonImmediate(nonImmediate);
            b.setLoadModel(loadModel);
            b.setAttachSteppedOutWeight(attachSteppedOutWeight);
            if (lobbyQueues) b.setLobbyFloors(lobbyFloors(s, sectors, floors));
            brains.add(b);
            for (int i = 0; i < cars; i++) {
                sectorOfCar.put(String.valueOf((char) ('A' + firstCar + i)), s);
            }
        }
        brain = brains.get(0);

        return executeSimulation(passengers);
    }

    private boolean sectored() {
        return brains.size() > 1;
    }

    // Request ids restart at r-00001 in every sector's brain, so the sim's own keys get the sector in front
    private String key(int sector, String requestId) {
        return sectored() ? "S" + (sector + 1) + " " + requestId : requestId;
    }

    /**
     * Backward-compatible run method that uses the original Search algorithm by default.
     */
    public PlanEvaluation run(List<Passenger> passengers) {
        return run(passengers, false);
    }

    /**
     * Core simulation logic, extracted to avoid duplication.
     */
    private PlanEvaluation executeSimulation(List<Passenger> passengers) {

        PriorityQueue<Event> eventLine = new PriorityQueue<>();
        double clock = 0.0;

        // The sim's view of reality
        Map<String, Passenger> passengerById = new HashMap<>();   // request id -> the party behind it
        Map<String, Set<String>> inside = new HashMap<>();        // elevator -> request ids truly inside
        Map<String, Double> loadKg = new HashMap<>();             // elevator -> true load
        Map<String, Double> peakKg = new HashMap<>();             // elevator -> overload peak at its last stop (if any)
        firstStepOutSinceDelivery = Double.NaN;
        Map<String, Integer> hopOf = new HashMap<>();             // request id -> floor that ride ends on
        Map<Passenger, Integer> standingOn = new HashMap<>();     // party -> transfer floor it is waiting on
        Map<Passenger, Double> legStart = new HashMap<>();        // party -> when it reached its current keypad
        // Per RIDE (what the brains are judged on): keyed by the first request id of that ride,
        // so a party that stepped out and re-requested keeps its first id (and its true wait).
        Map<Passenger, String> rideId = new HashMap<>();          // party -> first request id of its current ride
        Map<String, Double> rideWaits = new HashMap<>();
        Map<String, Double> rideJourneys = new HashMap<>();
        overweightDepartures = 0;
        overweightChecks = 0;
        stepOuts = 0;
        repeatRefusals = 0;
        refusals = new HashMap<>();
        maxLoadKg = 0.0;
        stepOutRandom = new Random(stepOutSeed);

        for (Passenger passenger : passengers) {
            eventLine.add(new Event(passenger.getTime() * 60, passenger, EventType.KEYPAD_REQUEST, null));
        }

        while (!eventLine.isEmpty()) {
            Event nextEvent = eventLine.poll();
            clock = nextEvent.getTime();

            switch (nextEvent.getType()) {
                case KEYPAD_REQUEST -> {
                    Passenger p = nextEvent.getPassenger();

                    // peek BEFORE the idle elevator's event is scheduled (sim-only: used for the late check)
                    Event next = eventLine.peek();
                    Double nextTime = next == null ? null : next.getTime();

                    // Where the party stands now (a transfer floor after an earlier ride) and where this ride goes
                    int from = standingOn.getOrDefault(p, p.getFromFloor());
                    int sector = sectored() ? building.sectorOf(from, p.getToFloor()) : 0;
                    int hop = sectored() ? building.nextHop(from, p.getToFloor()) : p.getToFloor();
                    BrainCore b = brains.get(sector);

                    // a one-sector run (or no building at all) uses the building's floor numbers as they are
                    int localFrom = sectored() ? building.toLocal(from, sector) : from;
                    int localHop = sectored() ? building.toLocal(hop, sector) : hop;
                    BrainCore.Ack ack = b.submit(localFrom, localHop, clock, nextTime);
                    String id = key(sector, ack.requestId());
                    passengerById.put(id, p);
                    hopOf.put(id, hop);
                    rideId.putIfAbsent(p, id);       // a re-request keeps the ride's first id; a transfer starts a new ride

                    // every idle car that got work wakes (immediate mode: at most the picked car)
                    for (var wake : ack.wakes().entrySet()) {
                        eventLine.add(new Event(wake.getValue(), null, EventType.ELEVATOR_REQUEST, wake.getKey()));
                    }
                }
                case ELEVATOR_REQUEST -> {
                    String carId = nextEvent.getCarId();
                    int sector = sectorOfCar.get(carId);
                    BrainCore b = brains.get(sector);
                    // doors just closed: the weight sensor's reading, and the overload peak if there was one at this stop
                    Double sensorKg = reportLoad ? loadKg.getOrDefault(carId, 0.0) : null;
                    Double overloadPeak = peakKg.remove(carId);
                    if (!reportLoad) overloadPeak = null;
                    if (b.nextDestination(carId, clock, sensorKg, overloadPeak) == null) {
                        break; // No more stops, the elevator is now idle
                    }

                    // --- what really happens at this stop ---
                    Stop s = b.lastStop(carId);
                    double arrival = b.lastArrival(carId);
                    Set<String> in = inside.computeIfAbsent(carId, k -> new LinkedHashSet<>());
                    double load = loadKg.getOrDefault(carId, 0.0);

                    // 1. People get off. A stale request (its party stepped out earlier) is not inside: skip it.
                    //    Someone getting off on a transfer floor presses that floor's keypad right away.
                    for (Request r : s.getAlighting()) {
                        String id = key(sector, r.getRequestId());
                        if (in.remove(id)) {
                            Passenger p = passengerById.get(id);
                            load -= p.getWeight();
                            int hop = hopOf.get(id);
                            double since = legStart.getOrDefault(p, p.getTime() * 60);
                            rideJourneys.put(rideId.get(p), arrival - since);   // this ride is done
                            firstStepOutSinceDelivery = Double.NaN;             // progress
                            if (hop != p.getToFloor()) {
                                rideId.remove(p);                               // the next press is a new ride
                                standingOn.put(p, hop);
                                legStart.put(p, arrival);
                                eventLine.add(new Event(arrival, p, EventType.KEYPAD_REQUEST, null));
                            }
                        }
                    }

                    // 2. Everyone waiting here boards
                    List<Request> boarded = new ArrayList<>(s.getBoarding());
                    for (Request r : boarded) {
                        String id = key(sector, r.getRequestId());
                        in.add(id);
                        load += passengerById.get(id).getWeight();
                    }

                    // 3. Overweight: one weight check per pass. If over, ONE newcomer from this floor steps out
                    //    (parties already inside were accepted earlier), wait recheckSeconds, check again.
                    //    Never empty the elevator, or a single heavy party could never ride.
                    if (load > ratingKg) {
                        overweightChecks++;
                        peakKg.put(carId, load);   // the overload alarm: reported with the next reading
                    }
                    int outHere = 0;
                    while (load > ratingKg && !boarded.isEmpty() && in.size() > 1) {
                        int pick = randomStepOut ? stepOutRandom.nextInt(boarded.size()) : boarded.size() - 1;
                        Request out = boarded.remove(pick);
                        String outId = key(sector, out.getRequestId());
                        in.remove(outId);
                        Passenger p = passengerById.get(outId);
                        load -= p.getWeight();
                        outHere++;
                        if (refusals.merge(p, 1, Integer::sum) == 2) repeatRefusals++;   // refused a second time
                    }
                    double departure = b.getCar(carId).getNextDecisionTime() + outHere * recheckSeconds;

                    // 4. Those who stepped out press the keypad again a little later
                    for (Request r : s.getBoarding()) {
                        if (!boarded.contains(r)) {
                            Passenger p = passengerById.get(key(sector, r.getRequestId()));
                            eventLine.add(new Event(departure + reRequestDelaySeconds, p, EventType.KEYPAD_REQUEST, null));
                        }
                    }
                    stepOuts += outHere;
                    if (outHere > 0) {
                        if (Double.isNaN(firstStepOutSinceDelivery)) firstStepOutSinceDelivery = clock;
                        if (clock - firstStepOutSinceDelivery > LIVELOCK_SECONDS) {
                            throw new LivelockException("refusals for " + String.format(Locale.ROOT, "%.0f",
                                    clock - firstStepOutSinceDelivery) + " s without anyone arriving (at "
                                    + String.format(Locale.ROOT, "%.0f", clock) + " s)");
                        }
                    }

                    // 5. True waits for those who really got in, per ride
                    //    (a ride's wait counts from when the party reached its keypad, step-outs included).
                    for (Request r : boarded) {
                        Passenger p = passengerById.get(key(sector, r.getRequestId()));
                        double since = legStart.getOrDefault(p, p.getTime() * 60);
                        rideWaits.put(rideId.get(p), arrival - since);
                    }

                    // 6. What the weight sensor reads when the doors close
                    loadKg.put(carId, load);
                    maxLoadKg = Math.max(maxLoadKg, load);
                    if (load > ratingKg) overweightDepartures++;

                    eventLine.add(new Event(departure, null, EventType.ELEVATOR_REQUEST, carId));
                }

            }
        }

        return new PlanEvaluation(rideWaits, rideJourneys);
    }

    // The brain's own view (includes stale requests of parties that stepped out)
    // With sectors: every ride separately, keyed "S2 r-00001"
    public PlanEvaluation getBrainResult() {
        if (!sectored()) return brain.result();
        Map<String, Double> waits = new HashMap<>();
        Map<String, Double> journeys = new HashMap<>();
        for (int s = 0; s < brains.size(); s++) {
            PlanEvaluation r = brains.get(s).result();
            for (var e : r.getPickupWaits().entrySet()) waits.put(key(s, e.getKey()), e.getValue());
            for (var e : r.getDeliveryWaits().entrySet()) journeys.put(key(s, e.getKey()), e.getValue());
        }
        return new PlanEvaluation(waits, journeys);
    }

    // Getters / Setters (with sectors: totals are summed, maxima are the max over all sectors' brains)
    public int getNFloors() {
        return nFloors;
    }

    public int getOverdueSearches() {
        return brains.stream().mapToInt(BrainCore::getOverdueSearches).sum();
    }

    public double getTotalSearchMs() {
        return brains.stream().mapToDouble(BrainCore::getTotalSearchMs).sum();
    }

    public double getMaxSearchMs() {
        return brains.stream().mapToDouble(BrainCore::getMaxSearchMs).max().orElse(0);
    }

    public int getMaxPending() {
        return brains.stream().mapToInt(BrainCore::getMaxPending).max().orElse(0);
    }

    public double getTotalAssignMs() {
        return brains.stream().mapToDouble(BrainCore::getTotalAssignMs).sum();
    }

    public double getMaxAssignMs() {
        return brains.stream().mapToDouble(BrainCore::getMaxAssignMs).max().orElse(0);
    }

    public int getOverweightDepartures() {
        return overweightDepartures;
    }

    public int getOverweightChecks() {
        return overweightChecks;
    }

    public int getStepOuts() {
        return stepOuts;
    }

    // how many parties were refused (stepped out) more than once
    public int getRepeatRefusals() {
        return repeatRefusals;
    }

    // re-searches because a weight reading broke a car's plan (weight rule only)
    public int getWeightReplans() {
        return brains.stream().mapToInt(BrainCore::getWeightReplans).sum();
    }

    public void setLoadModel(LoadModel loadModel) {
        this.loadModel = loadModel;
    }

    // false: no booked queues anywhere (every floor: everyone booked for the car boards at its first visit)
    public void setLobbyQueues(boolean on) {
        this.lobbyQueues = on;
    }

    // A sector brain's lobby floors, in its own numbering: its bottom floor (the ground floor, or the transfer
    // floor below it) and, except in the top sector, its top floor (the transfer floor above it)
    // (public: the live run, app/Main, gives its brains the same floors)
    public static Set<Integer> lobbyFloors(int sector, int sectors, int sectorFloors) {
        return sector < sectors - 1 ? Set.of(1, sectorFloors) : Set.of(1);
    }

    // false: cars never report their weight or overloads (the brain only has its estimate)
    public void setReportLoad(boolean reportLoad) {
        this.reportLoad = reportLoad;
    }

    // true: a re-request matched to an overload also gets the weight that stepped out (see BrainCore)
    public void setAttachSteppedOutWeight(boolean attach) {
        this.attachSteppedOutWeight = attach;
    }

    // requests recognised as a refused party pressing again (given priority)
    public int getPriorityMatches() {
        return brains.stream().mapToInt(BrainCore::getPriorityMatches).sum();
    }

    public double getMaxLoadKg() {
        return maxLoadKg;
    }

    public void setFixedSearchSeconds(Double fixedSearchSeconds) {
        this.fixedSearchSeconds = fixedSearchSeconds;
    }

    void setReSearchBudgetOverride(Double budget) {
        this.reSearchBudgetOverride = budget;
    }

    void setReSearchEnabled(boolean enabled) {
        this.reSearchEnabled = enabled;
    }

    public void setNonImmediate(boolean on) {
        this.nonImmediate = on;
    }

    void setInsertionAssignment(boolean on) {
        this.useInsertionAssignment = on;
    }

    // true: a random newcomer steps out (default); false: the last one in the stop's boarding list
    void setRandomStepOut(boolean random) {
        this.randomStepOut = random;
    }

    void setStepOutSeed(long seed) {
        this.stepOutSeed = seed;
    }

    // at most this many real seconds per search (null = no cap); long budgets are shortened, short ones kept
    public void setBudgetCap(Double cap) {
        this.budgetCap = cap;
    }

    // forces every search to use this budget (huge = never cut off: accuracy-only runs)
    public void setBudgetOverride(Double budget) {
        this.budgetOverride = budget;
    }
}
