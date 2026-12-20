package dispatcher.devices.elevator;

// Whoever wants to know when an elevator's doors open: simulated passengers today, a GUI later.
// The elevator only announces; it doesn't know or care who listens.
public interface DoorListener {
    // car: e.g. "B1"; floor: building floor number (not the sector's own numbering)
    public void doorsOpened(String car, int floor);
}
