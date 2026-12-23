package dispatcher.devices.elevator;

import java.util.List;

// Whoever wants to know when an elevator's doors open: simulated passengers today, a GUI later.
// The elevator only announces; it doesn't know or care who listens.
public interface DoorListener {
    // car: e.g. "B1"; floor: building floor number (not the sector's own numbering)
    public void doorsOpened(String car, int floor);

    // The same, plus the request ids the brain lets on at this stop (null: not known, anyone may get on).
    // Listeners that don't care about it get the 2-argument call.
    public default void doorsOpened(String car, int floor, List<String> boarding) {
        doorsOpened(car, floor);
    }
}
