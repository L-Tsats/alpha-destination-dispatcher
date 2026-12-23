package dispatcher.devices.elevator;

// The car's weight sensor (with its overload alarm). Asked once per stop, after the dwell, before the doors close.
// In a real car the alarm makes people step out; in the live simulation sim/live/CarLoads plays the people.
public interface LoadSensor {

    // loadKg: what the car weighs as its doors close.
    // peakKg: the load before anyone stepped out, only if it was overloaded at this stop (else null).
    // steppedOut: how many parties stepped out (each one keeps the doors open a little longer).
    record Reading(double loadKg, Double peakKg, int steppedOut) { }

    Reading doorsClosing(String car);
}
