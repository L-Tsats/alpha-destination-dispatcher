package dispatcher.dispatch.eval;

import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The brain's capacity rule: can these riders be in the car at the same time?
 * One class for Search, InsertionAssigner and DirectionalSearch, so the three can't drift apart.
 *
 * Two rules:
 *  - requests(3): at most 3 requests (parties) on board, whatever they weigh (the old rule).
 *  - weight(630, 0.95): measured riders count with their share of the last weight reading; every other party
 *    (not measured yet: picked up later in the plan, or the car never reported) is unknown. The plan is allowed
 *    if the measured kg plus what k unknown parties weigh with probability `probability` stays within ratedKg.
 *
 * The unknown parties' weights come from the same simple data the scenarios are made of (Generator):
 * party size 1, 2 or 3 people with chances 0.70 / 0.21 / 0.09, each person about N(80, 12) kg, at least 40 kg.
 * NOTE: the brain borrowing the generator's rules is a modelling shortcut; a real building would learn them.
 *
 * A car with at most one party on board always fits: otherwise a heavy party could never be planned at all
 * (the sim lets a single party ride even over the rating, too).
 */
public final class LoadModel {
    private static final int MAX_PARTIES = 20;          // the most unknown parties the table covers
    private static final int SAMPLES = 20_000;          // per party count
    private static final Map<Double, double[]> TABLES = new ConcurrentHashMap<>();   // probability -> table (built once)

    private final int maxRequests;      // > 0: the request rule
    private final double ratedKg;
    private final double probability;
    private final double[] unknownKg;   // unknownKg[k]: k unknown parties weigh at most this, with `probability`

    private LoadModel(int maxRequests, double ratedKg, double probability, double[] unknownKg) {
        this.maxRequests = maxRequests;
        this.ratedKg = ratedKg;
        this.probability = probability;
        this.unknownKg = unknownKg;
    }

    // The rule used unless something else is set: at most 3 requests on board (the original rule)
    public static final LoadModel DEFAULT = requests(3);

    public static LoadModel requests(int maxRequests) {
        if (maxRequests < 1) throw new IllegalArgumentException("maxRequests must be at least 1");
        return new LoadModel(maxRequests, Double.NaN, Double.NaN, null);
    }

    public static LoadModel weight(double ratedKg, double probability) {
        if (ratedKg <= 0) throw new IllegalArgumentException("ratedKg must be above 0");
        if (probability <= 0 || probability >= 1) throw new IllegalArgumentException("probability must be between 0 and 1");
        return new LoadModel(0, ratedKg, probability, TABLES.computeIfAbsent(probability, LoadModel::buildTable));
    }

    public boolean usesWeight() { return maxRequests == 0; }
    public double ratedKg() { return ratedKg; }
    public double probability() { return probability; }

    // What k unknown parties weigh at most, with this model's probability (weight rule only)
    public double unknownKg(int k) {
        if (k == 0) return 0.0;
        if (k >= unknownKg.length) return Double.POSITIVE_INFINITY;
        return unknownKg[k];
    }

    // Can all of these riders be in the car at once?
    public boolean fits(Collection<Request> riders, LoadReading reading) {
        if (riders.size() <= 1) return true;
        if (!usesWeight()) return riders.size() <= maxRequests;

        double knownKg = 0;   // measured riders' shares, plus parties whose weight the brain learned
        int unknown = 0;
        for (Request r : riders) {
            if (reading.measured(r)) knownKg += reading.share();
            else if (!Double.isNaN(r.getKnownKg())) knownKg += r.getKnownKg();
            else unknown++;
        }
        return knownKg + unknownKg(unknown) <= ratedKg;
    }

    @Override
    public String toString() {
        return usesWeight() ? "weight(" + ratedKg + " kg, " + probability + ")" : "requests(" + maxRequests + ")";
    }

    // Simulates k parties many times and keeps the weight that `probability` of them stay under
    private static double[] buildTable(double probability) {
        Random random = new Random(12345);   // fixed: every brain gets the same table
        double[] table = new double[MAX_PARTIES + 1];
        double[] sums = new double[SAMPLES];
        for (int k = 1; k <= MAX_PARTIES; k++) {
            for (int s = 0; s < SAMPLES; s++) {
                double kg = 0;
                for (int party = 0; party < k; party++) kg += partyKg(random);
                sums[s] = kg;
            }
            Arrays.sort(sums);
            table[k] = sums[(int) Math.ceil(probability * SAMPLES) - 1];
        }
        return table;
    }

    // Same rules as Generator.simulate / samplePartySize
    private static double partyKg(Random random) {
        int count = 1;
        while (count < 3 && random.nextDouble() < 0.3) count++;
        double kg = 0;
        for (int i = 0; i < count; i++) {
            double w;
            do { w = 80.0 + 12.0 * random.nextGaussian(); } while (w < 40);
            kg += w;
        }
        return kg;
    }
}
