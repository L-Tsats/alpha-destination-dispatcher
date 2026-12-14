package dispatcher.dispatch.brain;

import java.util.ArrayList;
import java.util.List;

import dispatcher.dispatch.eval.Capacity;
import dispatcher.dispatch.eval.LoadReading;

public class Car {
    private final String id;
    private int destFloor;
    private boolean idle = true;
    private double nextDecisionTime = 0.0;
    private LoadReading loadReading = LoadReading.NONE;
    private final List<Capacity.OverloadFloor> overloadFloors = new ArrayList<>();   // see Capacity

    public Car(String id, int startFloor) {
        this.id = id;
        destFloor = startFloor;
    }

    public String getId() {
        return id;
    }

    public int getDestFloor() {
        return destFloor;
    }

    public void setDestFloor(int destFloor) {
        this.destFloor = destFloor;
    }

    public void setIdle(boolean idle) {
        this.idle = idle;
    }

    public boolean isIdle() {
        return idle;
    }

    public double getNextDecisionTime() {
        return nextDecisionTime;
    }

    public void setNextDecisionTime(double destinationArrivalTime) {
        this.nextDecisionTime = destinationArrivalTime;
    }

    // The car's last weight reading (NONE until it reports)
    public LoadReading getLoadReading() {
        return loadReading;
    }

    public void setLoadReading(LoadReading loadReading) {
        this.loadReading = loadReading;
    }

    // Floors this car was overloaded on, while someone from then is still inside (the brain adds and clears them)
    public List<Capacity.OverloadFloor> getOverloadFloors() {
        return overloadFloors;
    }

}
