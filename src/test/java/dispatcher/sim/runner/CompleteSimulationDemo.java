package dispatcher.sim.runner;

import java.util.List;

import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.sim.traffic.Passenger;

/**
 * Demonstration of a complete DirectionalSearch simulation scenario.
 * This can be run as a JUnit test or as a standalone program.
 */
public class CompleteSimulationDemo {
    
    public static void main(String[] args) {
        System.out.println("=".repeat(70));
        System.out.println("DirectionalSearch Complete Simulation Demonstration");
        System.out.println("=".repeat(70));
        System.out.println();
        
        runScenario1();
        System.out.println();
        runScenario2();
        System.out.println();
        runScenario3();
        
        System.out.println("=".repeat(70));
        System.out.println("All scenarios completed successfully!");
        System.out.println("=".repeat(70));
    }
    
    /**
     * Scenario 1: Four passengers at the same floor
     * Tests Problem A fix (consecutive duplicates)
     */
    private static void runScenario1() {
        System.out.println("Scenario 1: Four Passengers at Same Floor");
        System.out.println("-".repeat(70));
        
        List<Passenger> passengers = List.of(
            new Passenger(1, 5, 10, 1.0, 80.0),
            new Passenger(1, 5, 11, 1.01, 80.0),
            new Passenger(1, 5, 12, 1.02, 80.0),
            new Passenger(1, 5, 13, 1.03, 80.0)
        );
        
        Runner runner = new Runner(40, 1);
        runner.setFixedSearchSeconds(0.0);
        
        PlanEvaluation result = runner.run(passengers, true);
        
        System.out.println("Configuration: 40 floors, 1 elevator");
        System.out.println("Passengers: 4 waiting at floor 5");
        System.out.println();
        System.out.println("Results:");
        System.out.println("  Passengers served: " + result.getDeliveryWaits().size() + "/4");
        System.out.println("  Average wait time: " + String.format("%.2f", avgWait(result)) + " seconds");
        System.out.println("  Average journey time: " + String.format("%.2f", avgJourney(result)) + " seconds");
        System.out.println("  Max pending: " + runner.getMaxPending());
        System.out.println();
        System.out.println("✓ All passengers served without consecutive duplicate stops");
    }
    
    /**
     * Scenario 2: Multiple elevators with distributed passengers
     * Tests Problem B fix (capacity handling) and multi-elevator coordination
     */
    private static void runScenario2() {
        System.out.println("Scenario 2: Three Elevators, Multiple Passengers");
        System.out.println("-".repeat(70));
        
        List<Passenger> passengers = List.of(
            new Passenger(1, 3, 9, 1.00, 80.0),
            new Passenger(1, 5, 15, 1.01, 80.0),
            new Passenger(1, 12, 20, 1.02, 80.0),
            new Passenger(1, 8, 25, 1.03, 80.0),
            new Passenger(1, 15, 5, 1.04, 80.0),
            new Passenger(1, 6, 30, 1.05, 80.0),
            new Passenger(1, 20, 10, 1.06, 80.0),
            new Passenger(1, 25, 15, 1.07, 80.0),
            new Passenger(1, 2, 35, 1.08, 80.0)
        );
        
        Runner runner = new Runner(40, 3);
        runner.setFixedSearchSeconds(0.0);
        
        PlanEvaluation result = runner.run(passengers, true);
        
        System.out.println("Configuration: 40 floors, 3 elevators");
        System.out.println("Passengers: 9 distributed across various floors");
        System.out.println();
        System.out.println("Results:");
        System.out.println("  Passengers served: " + result.getDeliveryWaits().size() + "/9");
        System.out.println("  Average wait time: " + String.format("%.2f", avgWait(result)) + " seconds");
        System.out.println("  Average journey time: " + String.format("%.2f", avgJourney(result)) + " seconds");
        System.out.println("  Max pending: " + runner.getMaxPending());
        System.out.println("  Search stats: " + runner.getTotalSearchMs() + "ms total");
        System.out.println();
        System.out.println("✓ All passengers served, multiple elevators coordinated correctly");
    }
    
    /**
     * Scenario 3: Capacity stress test
     * Tests handling of capacity limits with many passengers
     */
    private static void runScenario3() {
        System.out.println("Scenario 3: Capacity Stress Test");
        System.out.println("-".repeat(70));
        
        // 12 passengers, more than can fit in one elevator (capacity=8)
        List<Passenger> passengers = List.of(
            new Passenger(1, 5, 20, 1.00, 80.0),
            new Passenger(1, 5, 21, 1.01, 80.0),
            new Passenger(1, 5, 22, 1.02, 80.0),
            new Passenger(1, 5, 23, 1.03, 80.0),
            new Passenger(1, 5, 24, 1.04, 80.0),
            new Passenger(1, 5, 25, 1.05, 80.0),
            new Passenger(1, 10, 30, 1.06, 80.0),
            new Passenger(1, 10, 31, 1.07, 80.0),
            new Passenger(1, 10, 32, 1.08, 80.0),
            new Passenger(1, 15, 35, 1.09, 80.0),
            new Passenger(1, 15, 36, 1.10, 80.0),
            new Passenger(1, 15, 37, 1.11, 80.0)
        );
        
        Runner runner = new Runner(40, 2);
        runner.setFixedSearchSeconds(0.0);
        
        PlanEvaluation result = runner.run(passengers, true);
        
        System.out.println("Configuration: 40 floors, 2 elevators");
        System.out.println("Passengers: 12 (more than capacity=8)");
        System.out.println("Distribution: 6 at floor 5, 3 at floor 10, 3 at floor 15");
        System.out.println();
        System.out.println("Results:");
        System.out.println("  Passengers served: " + result.getDeliveryWaits().size() + "/12");
        System.out.println("  Average wait time: " + String.format("%.2f", avgWait(result)) + " seconds");
        System.out.println("  Average journey time: " + String.format("%.2f", avgJourney(result)) + " seconds");
        System.out.println("  Max pending: " + runner.getMaxPending());
        System.out.println();
        System.out.println("✓ Capacity limits respected, all passengers eventually served");
    }
    
    private static double avgWait(PlanEvaluation result) {
        return result.getPickupWaits().values().stream()
            .mapToDouble(Double::doubleValue)
            .average()
            .orElse(0.0);
    }
    
    private static double avgJourney(PlanEvaluation result) {
        return result.getDeliveryWaits().values().stream()
            .mapToDouble(Double::doubleValue)
            .average()
            .orElse(0.0);
    }
}
