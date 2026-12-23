package dispatcher.sim.live;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import dispatcher.devices.elevator.LoadSensor;

// Who is really inside each car of a LIVE run and what they weigh (the live counterpart of the load
// tracking in sim/runner/Runner, with the same rules). Simulation plumbing only, like DoorBoard:
// passenger threads get on and off here, and each elevator's LoadSensor reading comes from here.
//
// Overload (same as Runner): when the doors are about to close and the load is over the rating, ONE party that
// got on at this stop steps out, then the next check, until it fits. Parties already inside stay (they were
// accepted earlier), and the car is never emptied (a single heavy party may still ride).
public class CarLoads implements LoadSensor {
    public static final double RATED_KG = 630.0;   // the same rating Runner and the brain use

    private final Map<String, Map<String, Double>> inside = new HashMap<>();   // car -> label -> kg (guarded by this)
    private final Map<String, List<String>> newcomers = new HashMap<>();       // car -> labels that got on at this stop
    private final Map<String, Integer> closings = new HashMap<>();             // car -> door closings so far
    private final Random random = new Random(1);   // who steps out: a random newcomer (same seed, same choices)

    // A party gets on. Returns the car's closing count to pass to awaitClosing.
    public synchronized int board(String car, String label, double kg) {
        inside.computeIfAbsent(car, k -> new LinkedHashMap<>()).put(label, kg);
        newcomers.computeIfAbsent(car, k -> new ArrayList<>()).add(label);
        return closings.getOrDefault(car, 0);
    }

    // What is in the car right now (kg), and how many parties
    public synchronized double loadKg(String car) {
        double kg = 0;
        for (double w : inside.getOrDefault(car, Map.of()).values()) kg += w;
        return kg;
    }

    public synchronized int parties(String car) {
        return inside.getOrDefault(car, Map.of()).size();
    }

    // A party gets off
    public synchronized void alight(String car, String label) {
        Map<String, Double> in = inside.get(car);
        if (in != null) in.remove(label);
    }

    // Waits until the car's doors close after the party got on (closing count `seen`).
    // true: still inside, the ride goes on; false: stepped out because of an overload.
    public synchronized boolean awaitClosing(String car, String label, int seen) throws InterruptedException {
        while (closings.getOrDefault(car, 0) == seen) wait();
        return inside.get(car).containsKey(label);
    }

    // The sensor, asked by the elevator after the dwell: newcomers step out while the car is over its rating
    @Override
    public synchronized Reading doorsClosing(String car) {
        Map<String, Double> in = inside.computeIfAbsent(car, k -> new LinkedHashMap<>());
        List<String> boarded = newcomers.computeIfAbsent(car, k -> new ArrayList<>());
        double load = 0;
        for (double kg : in.values()) load += kg;

        Double peak = load > RATED_KG ? load : null;
        int out = 0;
        while (load > RATED_KG && !boarded.isEmpty() && in.size() > 1) {
            String label = boarded.remove(random.nextInt(boarded.size()));
            load -= in.remove(label);
            out++;
        }
        boarded.clear();
        closings.merge(car, 1, Integer::sum);
        notifyAll();   // wake the parties that got on here: they learn whether they are still inside
        return new Reading(load, peak, out);
    }
}
