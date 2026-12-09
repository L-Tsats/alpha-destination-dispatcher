package dispatcher.dispatch.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Status;
import dispatcher.dispatch.eval.Stop;

public class DirectionalSearch {
    
    // Store direction per elevator to persist between replanning operations
    private final Map<String, Integer> elevatorDirections = new HashMap<>();
    private static final int CAPACITY = 8;
    private static final int MAX_BOARD_PER_STOP = 3;
    /**
     * Calculates a directional route for the given requests.
     * This is a simpler alternative to exhaustive search that serves requests
     * in directional order (UP then DOWN or vice versa).
     * 
     * CURRENT BEHAVIOR: "Collective" pickup - picks up all passengers at a floor
     * regardless of their travel direction. This differs from strict LOOK algorithm
     * which only picks up passengers going the same direction as the elevator.
     * 
     * DIRECTION PERSISTENCE: Stores the direction of the FIRST move, not the final
     * state. This ensures correct replanning when a new request arrives mid-sweep.
     * 
     * @param requests List of requests to serve (mix of WAITING and BOARDED)
     * @param startFloor Current floor of the elevator
     * @param elevatorId Identifier for the elevator (to persist direction between calls)
     * @return List of stops in the order they should be visited
     */
    public List<Stop> getSuboptimalStops(List<Request> requests, int startFloor, String elevatorId) {
        List<Stop> route = new ArrayList<>();

        // Create working copies to avoid modifying original request statuses
        List<Request> toPickup = new ArrayList<>();
        List<Request> onboard = new ArrayList<>();

        // Split requests by status - ignore already DELIVERED
        for (Request r : requests) {
            if (r.getStatus() == Status.WAITING) {
                toPickup.add(r);
            } else if (r.getStatus() == Status.BOARDED) {
                onboard.add(r);
            }
            // DELIVERED requests are ignored
        }

        // If no work to do, return empty route
        if (toPickup.isEmpty() && onboard.isEmpty()) {
            return route;
        }

        int currentFloor = startFloor;
        // Get persisted direction for this elevator, default to UP
        int direction = elevatorDirections.getOrDefault(elevatorId, 1);
        
        // Track the first move's direction to persist correctly
        // This is the ACTUAL direction the elevator moves, not the final state
        Integer firstMoveDirection = null;
        
        // Track the last visited floor to prevent duplicate consecutive stops
        Integer lastVisitedFloor = null;

        int iterations = 0;
        int maxIterations = (toPickup.size() + onboard.size()) * 50; // Safety limit
        int consecutiveNoProgress = 0; // Track when we're stuck
        int lastToPickupSize = toPickup.size();
        int lastOnboardSize = onboard.size();

        // Continue until all passengers are delivered
        while (!toPickup.isEmpty() || !onboard.isEmpty()) {
            if (++iterations > maxIterations) {
                // FIX Problem C: Log incomplete route instead of silently returning
                System.err.println("WARNING: DirectionalSearch iteration limit reached for elevator " + elevatorId);
                System.err.println("  Unserved passengers: " + toPickup.size() + ", Still onboard: " + onboard.size());
                // Return what we have - better to serve some than fail completely
                break;
            }

            // Detect if we're stuck (no progress for multiple iterations)
            if (toPickup.size() == lastToPickupSize && onboard.size() == lastOnboardSize) {
                consecutiveNoProgress++;
                if (consecutiveNoProgress > 5) {
                    System.err.println("WARNING: DirectionalSearch stuck (no progress) for elevator " + elevatorId);
                    System.err.println("  Unserved passengers: " + toPickup.size() + ", Still onboard: " + onboard.size());
                    break;
                }
            } else {
                consecutiveNoProgress = 0;
            }
            lastToPickupSize = toPickup.size();
            lastOnboardSize = onboard.size();

            ArrayList<Integer> floorsAbove = new ArrayList<>();
            ArrayList<Integer> floorsBelow = new ArrayList<>();

            // FIX Problem B: Check if we can board anyone (capacity available)
            int currentLoad = onboard.size();
            boolean hasCapacity = currentLoad < CAPACITY;

            // Collect pickup floors only if we have capacity
            if (hasCapacity) {
                for (Request r : toPickup) {
                    int targetFloor = r.getFromFloor();
                    // FIX Problem A: Don't add floor we just visited (prevent consecutive duplicates)
                    if (lastVisitedFloor != null && targetFloor == lastVisitedFloor) {
                        continue;
                    }
                    if (targetFloor >= currentFloor) {
                        if (!floorsAbove.contains(targetFloor)) {
                            floorsAbove.add(targetFloor);
                        }
                    } else {
                        if (!floorsBelow.contains(targetFloor)) {
                            floorsBelow.add(targetFloor);
                        }
                    }
                }
            }

            // Floors where passengers must alight (dropoff) - ALWAYS collect these
            for (Request r : onboard) {
                int targetFloor = r.getToFloor();
                if (targetFloor >= currentFloor) {
                    if (!floorsAbove.contains(targetFloor)) {
                        floorsAbove.add(targetFloor);
                    }
                } else {
                    if (!floorsBelow.contains(targetFloor)) {
                        floorsBelow.add(targetFloor);
                    }
                }
            }

            floorsAbove.sort(Comparator.naturalOrder());
            floorsBelow.sort(Comparator.reverseOrder());

            int nextFloor;

            // Priority: serve current floor first if there's activity here
            if (!floorsAbove.isEmpty() && floorsAbove.get(0) == currentFloor) {
                nextFloor = floorsAbove.remove(0);
            } else if (!floorsBelow.isEmpty() && floorsBelow.get(0) == currentFloor) {
                nextFloor = floorsBelow.remove(0);
            } else if (direction == 1 && !floorsAbove.isEmpty()) {
                // Going UP and there are floors above
                nextFloor = floorsAbove.remove(0);
            } else if (direction == -1 && !floorsBelow.isEmpty()) {
                // Going DOWN and there are floors below
                nextFloor = floorsBelow.remove(0);
            } else if (!floorsAbove.isEmpty()) {
                // Switch to UP
                direction = 1;
                nextFloor = floorsAbove.remove(0);
            } else if (!floorsBelow.isEmpty()) {
                // Switch to DOWN
                direction = -1;
                nextFloor = floorsBelow.remove(0);
            } else {
                // No more floors to visit
                break;
            }
            
            // Capture the first ACTUAL move's direction (where the elevator physically moves)
            // This is critical for correct replanning during a sweep
            if (firstMoveDirection == null && nextFloor != currentFloor) {
                firstMoveDirection = Integer.signum(nextFloor - currentFloor);
            }

            List<Request> boarding = new ArrayList<>();
            List<Request> alighting = new ArrayList<>();

            // First: passengers alight (leave the elevator) - always allow alighting
            for (Request r : onboard) {
                if (r.getToFloor() == nextFloor) {
                    alighting.add(r);
                }
            }
            onboard.removeAll(alighting);

            // Second: passengers board (enter the elevator) - respect capacity
            // Note: currentLoad updated after alighting
            currentLoad = onboard.size();

            for (Request r : toPickup) {
                if (r.getFromFloor() == nextFloor
                        && currentLoad + boarding.size() < CAPACITY
                        && boarding.size() < MAX_BOARD_PER_STOP) {
                    boarding.add(r);
                }
            }
            
            // Remove boarded passengers from waiting list
            toPickup.removeAll(boarding);
            onboard.addAll(boarding);

            // Add this stop to the route only if something happens
            if (!boarding.isEmpty() || !alighting.isEmpty()) {
                route.add(new Stop(nextFloor, boarding, alighting));
                // Mark this floor as just visited
                lastVisitedFloor = nextFloor;
            }
            
            // Update currentFloor
            int previousFloor = currentFloor;
            currentFloor = nextFloor;
            
            // FIX Problem A: Only reset lastVisitedFloor when we move AWAY from it
            // If we moved to a different floor, we can revisit the previous floor later
            if (previousFloor != currentFloor && lastVisitedFloor != null && lastVisitedFloor != currentFloor) {
                // We moved away from the last visited floor, so it's ok to revisit it now
                lastVisitedFloor = null;
            }
        }

        // CRITICAL FIX: Persist the FIRST move's direction, not the final direction
        // This ensures that when replanning mid-sweep, we continue in the correct direction
        // Example: Plan goes UP (3→9) then DOWN (7→2). If replanning at floor 5 while going UP,
        // we need to remember we're going UP, not that we eventually go DOWN
        if (firstMoveDirection != null) {
            elevatorDirections.put(elevatorId, firstMoveDirection);
        } else if (!route.isEmpty()) {
            // If we never moved from start floor (all stops there), use the intended direction
            elevatorDirections.put(elevatorId, direction);
        }

        return route;
    }

    /**
     * Convenience method that uses a default elevator ID.
     * Provided for compatibility but won't persist direction between calls.
     */
    public List<Stop> getSuboptimalStops(List<Request> requests, int startFloor) {
        return getSuboptimalStops(requests, startFloor, "default");
    }

    /**
     * Reset the stored direction for a specific elevator.
     * Useful when starting a fresh simulation.
     */
    public void resetDirection(String elevatorId) {
        elevatorDirections.remove(elevatorId);
    }

    /**
     * Reset all stored directions.
     * Should be called when starting a new simulation run.
     */
    public void resetAllDirections() {
        elevatorDirections.clear();
    }
}
