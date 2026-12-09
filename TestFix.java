import dispatcher.dispatch.search.DirectionalSearch;
import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Stop;
import java.util.List;

public class TestFix {
    public static void main(String[] args) {
        System.out.println("Testing DirectionalSearch fixes...\n");
        
        DirectionalSearch search = new DirectionalSearch();
        
        // Test 1: Four passengers at same floor (Problem A)
        System.out.println("Test 1: Four passengers at floor 5");
        List<Request> requests = List.of(
            new Request("r1", 5, 10, 60.0),
            new Request("r2", 5, 11, 61.0),
            new Request("r3", 5, 12, 62.0),
            new Request("r4", 5, 13, 63.0)
        );

        List<Stop> route = search.getSuboptimalStops(requests, 1);
        
        System.out.println("Route has " + route.size() + " stops:");
        for (int i = 0; i < route.size(); i++) {
            Stop stop = route.get(i);
            System.out.println("  Stop " + (i+1) + ": Floor " + stop.getFloor() + 
                             ", Board: " + stop.getBoarding().size() + 
                             ", Alight: " + stop.getAlighting().size());
        }
        
        // Check for consecutive duplicates
        boolean hasDuplicates = false;
        for (int i = 1; i < route.size(); i++) {
            if (route.get(i).getFloor() == route.get(i - 1).getFloor()) {
                System.out.println("  ERROR: Duplicate consecutive stops at floor " + route.get(i).getFloor());
                hasDuplicates = true;
            }
        }
        
        int totalBoarded = route.stream().mapToInt(s -> s.getBoarding().size()).sum();
        int totalAlighted = route.stream().mapToInt(s -> s.getAlighting().size()).sum();
        System.out.println("  Total boarded: " + totalBoarded + ", Total alighted: " + totalAlighted);
        
        if (!hasDuplicates && totalBoarded == 4 && totalAlighted == 4) {
            System.out.println("  ✓ PASSED\n");
        } else {
            System.out.println("  ✗ FAILED\n");
        }
    }
}
