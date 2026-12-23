package dispatcher.dispatch.eval;

import java.util.Set;

/**
 * What a car's weight sensor last said, and who the brain believed was inside at that moment.
 * The brain can't tell the riders apart by weight, so each one counts as an equal share of the total.
 * A party the brain thinks is inside but really stepped out (a "ghost") just lowers everyone's share.
 *
 * NONE: the car never reported (or doesn't report at all): every rider is an unknown party.
 */
public record LoadReading(Set<String> riderIds, double kg) {

    public static final LoadReading NONE = new LoadReading(Set.of(), Double.NaN);

    public LoadReading {
        riderIds = Set.copyOf(riderIds);
    }

    public boolean measured(Request r) { // Request r was included in the kg sum
        return !Double.isNaN(kg) && riderIds.contains(r.getRequestId());
    }

    // Each measured rider's share of the reading
    public double share() {
        return riderIds.isEmpty() || Double.isNaN(kg) ? 0.0 : kg / riderIds.size();
    }
}
