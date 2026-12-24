package dispatcher.timing;

import java.util.Locale;

/**
 * How long a trip and a stop take, for the brain's predictions AND for our elevator program, so both agree.
 * One profile per running program, chosen once at start-up (before any brain or elevator is built):
 *
 *   OURS      trapezoid motion (TravelModel: 1 m/s2, top speed 2.5 m/s, 3.5 m per floor, 0.5 s start) and 8 s doors
 *   CONTRACT  the group's elevators (elevator-control, Path.java): 1.9 s per floor, flat, and 3 s doors
 *
 * When our brain steers elevators that move like the group's, run it with CONTRACT, so its predictions have the
 * same expectations as the cars. Changing the profile later does not change brains or elevators already built.
 */
public final class Physics {
    public enum Profile { OURS, CONTRACT }

    public static final double CONTRACT_SECONDS_PER_FLOOR = 1.9;
    public static final double CONTRACT_DWELL_SECONDS = 3.0;

    private static volatile Profile profile = Profile.OURS;

    private Physics() { }

    public static void use(Profile p) {
        profile = p;
    }

    public static Profile profile() {
        return profile;
    }

    // "ours" or "contract" (any letter case)
    public static Profile parse(String text) {
        try {
            return Profile.valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown physics '" + text + "': use ours or contract");
        }
    }

    // How long a stop takes (doors open, people move, doors close)
    public static double dwellSeconds() {
        return profile == Profile.OURS ? Dwell.SECONDS : CONTRACT_DWELL_SECONDS;
    }

    // table[n]: seconds to travel n floors (index 0 .. nFloors-1)
    public static double[] travelTable(int nFloors) {
        if (profile == Profile.OURS) return new TravelModel().buildTravelTable(nFloors);
        double[] table = new double[nFloors];
        for (int i = 0; i < nFloors; i++) table[i] = i * CONTRACT_SECONDS_PER_FLOOR;
        return table;
    }
}
