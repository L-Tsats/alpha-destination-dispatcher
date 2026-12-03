
package dispatcher.app;

import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dispatcher.api.BrainServer;
import dispatcher.building.Building;
import dispatcher.devices.elevator.ElevatorController;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.scenario.ScenarioFile;
import dispatcher.sim.live.DoorBoard;
import dispatcher.sim.live.KeypadFeeder;
import dispatcher.sim.traffic.Passenger;
import dispatcher.timing.RunClock;

public class Main {
    // Takes in args [scenario file .json  OR  building: SMALL | MEDIUM | TOWER] [dispatcher: MCTS | LOOK]
    //   java -jar app.jar scenarios\demo-tower.json LOOK   -> the file sets building, length and passengers
    //   java -jar app.jar TOWER                             -> the built-in demo list for that building
    public static void main(String[] args) throws Exception {
        RunClock.start();   // every log line's "[ x.xx s]" counts from here
        String url = "http://localhost:8080";   // the first sector's brain; sector s listens on 8080 + s
        String first = args.length >= 1 ? args[0] : "SMALL";
        String mode = args.length >= 2 && args[1].equalsIgnoreCase("LOOK") ? "LOOK" : "MCTS";

        Building building;
        List<Passenger> passengers;
        int lengthMinutes;
        String scenario;
        if (first.toLowerCase().endsWith(".json")) {
            ScenarioFile file = ScenarioFile.load(Path.of(first));   // read before the console goes to the log
            building = file.building();
            passengers = file.passengers();
            lengthMinutes = file.lengthMinutes();
            scenario = file.name();
        } else {
            building = Building.parse(first);
            passengers = building == Building.TOWER ? towerDemoScenario() : demoScenario();
            lengthMinutes = 2;
            scenario = "demo";
        }
        int floors = building.floors();
        int elevators = building.cars();

        System.setOut(new PrintStream(new FileOutputStream("run-log.txt"), true)); // System.out in our log file, not the console

        // elevators post their door openings here; transferring passengers watch it
        DoorBoard doorBoard = new DoorBoard();

        // --- one brain per sector (SMALL and MEDIUM have one sector, TOWER has five) ---
        int sectors = building.sectorCount();
        List<BrainServer> servers = new ArrayList<>();
        for (int s = 0; s < sectors; s++) {
            int port = 8080 + s;
            int sectorFloors = building.sectorFloors(s);
            String suffix = String.valueOf(s + 1);   // sector 1 -> cars A1, B1, ...
            BrainServer server = new BrainServer(port, sectorFloors, building.carsPerSector(), suffix);
            server.setDirectionalSearch(mode.equals("LOOK"));
            server.setEventLog(Path.of(sectors == 1 ? "events.jsonl" : "events-" + (s + 1) + ".jsonl"));
            server.start();
            servers.add(server);
            int min = building.sectorMin(s);
            System.out.println(RunClock.stamp() + " Brain " + (s + 1) + " running on port " + port
                    + " (floors " + min + "-" + (min + sectorFloors - 1) + ", " + building.carsPerSector()
                    + " elevators, " + mode + " dispatcher, on " + scenario + " scenario)");

            // --- fire up this sector's elevators ---
            for (int i = 0; i < building.carsPerSector(); i++) {
                String id = (char) ('A' + i) + suffix;
                Thread t = new Thread(new ElevatorController(id, sectorFloors, Building.sectorUrl(url, s), s, doorBoard), "elevator-" + id);
                t.setDaemon(true);   // daemon: these threads don't keep the program alive at the end
                t.start();
            }
        }

        // --- passengers press their keypads in real time  ---
        long start = System.nanoTime();
        KeypadFeeder feeder = new KeypadFeeder(floors, url, passengers, doorBoard);
        feeder.run();   // returns once every passenger has pressed their last keypad (transfers included)

        // --- wait until the scenario's time frame is over: no new requests after this ---
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        long leftMs = lengthMinutes * 60_000L - elapsedMs;
        if (leftMs > 0) Thread.sleep(leftMs);

        // --- then wait until every elevator has finished (safety limit: 5 more minutes) ---
        long giveUp = System.currentTimeMillis() + 5 * 60_000;
        while (!allIdle(servers) && System.currentTimeMillis() < giveUp) {
            Thread.sleep(500);
        }

        // ===== THE RESULT: what each brain achieved over the rides it served =====
        // wait = keypad press -> pickup, journey = keypad press -> drop-off, from the brains' own results.
        // Each sector is judged on its own rides; a passenger who changes cars is simply one ride per sector.
        List<PlanEvaluation> sectorResults = new ArrayList<>();
        for (BrainServer server : servers) sectorResults.add(server.results());

        Map<String, Double> allWaits = new HashMap<>();      // every sector's rides, keyed "S2 r-00001"
        Map<String, Double> allJourneys = new HashMap<>();
        for (int s = 0; s < sectors; s++) {
            String prefix = "S" + (s + 1) + " ";
            sectorResults.get(s).getPickupWaits().forEach((id, w) -> allWaits.put(prefix + id, w));
            sectorResults.get(s).getDeliveryWaits().forEach((id, j) -> allJourneys.put(prefix + id, j));
        }

        System.out.printf("%s | %d floors, %d elevators | rides delivered: %d%n",
                mode, floors, elevators, allJourneys.size());
        if (sectors > 1) {
            for (int s = 0; s < sectors; s++) {
                PlanEvaluation sr = sectorResults.get(s);
                if (sr.getDeliveryWaits().isEmpty()) {
                    System.out.printf("Sector %d: no rides%n", s + 1);
                    continue;
                }
                System.out.printf(Locale.ROOT, "Sector %d (%d rides):  wait mean %.1f max %.1f   journey mean %.1f max %.1f%n",
                        s + 1, sr.getDeliveryWaits().size(),
                        PlanScorer.pickupMean(sr), PlanScorer.maxPickupWait(sr),
                        PlanScorer.deliveryMean(sr), PlanScorer.maxDeliveryWait(sr));
            }
            System.out.println("All sectors:");
        }
        PlanEvaluation r = new PlanEvaluation(allWaits, allJourneys);
        System.out.printf(Locale.ROOT, "Wait:     mean %.1f s   max %.1f s%n", PlanScorer.pickupMean(r), PlanScorer.maxPickupWait(r));
        System.out.printf(Locale.ROOT, "Journey:  mean %.1f s   max %.1f s%n", PlanScorer.deliveryMean(r), PlanScorer.maxDeliveryWait(r));

        for (BrainServer server : servers) server.stop();
        System.exit(0);   // ends the program, including the daemon elevator threads
    }

    // True when every sector's elevators are all idle (for finishing the run))
    private static boolean allIdle(List<BrainServer> servers) {
        for (BrainServer server : servers) {
            if (!server.allIdle()) return false;
        }
        return true;
    }

    private static List<Passenger> towerDemoScenario() {
        // Tower demo: trips inside one sector, trips that change once or twice, and boundary floors.
        // Passenger(count, fromFloor, toFloor, time in MINUTES, weight)
        return List.of(
            new Passenger(1, 1, 30, 0.00, 80.0),    // sector 1 only
            new Passenger(1, 5, 70, 0.10, 80.0),    // change at 40
            new Passenger(1, 100, 10, 0.20, 80.0),  // change at 80, then at 40
            new Passenger(1, 40, 60, 0.30, 80.0),   // starts on a boundary floor, sector 2 only
            new Passenger(1, 150, 199, 0.50, 80.0), // change at 160
            new Passenger(1, 85, 119, 0.70, 80.0),  // sector 3 only
            new Passenger(1, 1, 120, 1.00, 80.0));  // change at 40 and 80
    }

    private static List<Passenger> demoScenario () {
        // Demo scenario: 8 passengers, 10 floors, all within the first minute of a 2-minute run.
        // Passenger(count, fromFloor, toFloor, time in MINUTES, weight)
        List<Passenger> passengers = List.of(
            new Passenger(1, 1, 7, 0.00, 80.0),
            new Passenger(1, 8, 2, 0.20, 80.0),
            new Passenger(1, 1, 5, 0.35, 80.0),   // floor 1 again: may share a stop with the first one
            new Passenger(1, 6, 1, 0.50, 80.0),
            new Passenger(1, 4, 8, 1.00, 80.0));  // floor 4 again
        return passengers;
    }
}
