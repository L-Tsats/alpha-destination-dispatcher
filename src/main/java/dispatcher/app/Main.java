
package dispatcher.app;

import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Scanner;

import dispatcher.building.Building;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.PlanScorer;
import dispatcher.scenario.ScenarioFile;
import dispatcher.sim.live.LiveSystem;
import dispatcher.sim.traffic.Passenger;
import dispatcher.timing.RunClock;

public class Main {
    // Takes in args [scenario file .json  OR  building: SMALL | MEDIUM | TOWER | a template in buildings/ | 30x3] [dispatcher: MCTS | LOOK] [fast]
    //   java -jar app.jar scenarios\demo-tower.json LOOK   -> the file sets building, length and passengers
    //   java -jar app.jar TOWER                             -> the built-in demo list for that building
    //   ... fast   -> no typing (p / c commands off), and the run ends as soon as the last passenger has arrived
    //                 instead of staying open for the scenario's full length
    public static void main(String[] args) throws Exception {
        RunClock.start();   // every log line's "[ x.xx s]" counts from here
        String first = args.length >= 1 ? args[0] : "SMALL";
        String mode = args.length >= 2 && args[1].equalsIgnoreCase("LOOK") ? "LOOK" : "MCTS";
        boolean fast = args.length >= 3 && args[2].equalsIgnoreCase("fast");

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

        PrintStream console = System.out;   // kept for the manual-passenger prompt (everything else goes to the log)
        System.setOut(new PrintStream(new FileOutputStream("run-log.txt"), true)); // System.out in our log file, not the console

        // --- the brains (one per sector), the elevators and the passengers: see LiveSystem ---
        System.out.println(RunClock.stamp() + " Scenario: " + scenario);
        int sectors = building.sectorCount();
        LiveSystem live = LiveSystem.start(building, passengers, mode.equals("LOOK"));

        // --- passengers press their keypads in real time  ---
        long start = System.nanoTime();
        if (fast) {
            console.println("Fast run: no typing; it ends when the last passenger has arrived. The log is run-log.txt.");
        } else {
            startConsole(live, lengthMinutes, console);
        }
        live.runScenario();   // returns once every scenario passenger has arrived (transfers included)

        // --- typing on: stay open until the scenario's time frame is over, so there is time to play ---
        if (!fast) {
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            long leftMs = lengthMinutes * 60_000L - elapsedMs;
            if (leftMs > 0) Thread.sleep(leftMs);
            manualOpen = false;
            console.println("Scenario time is over: no more passengers. Waiting for the elevators to finish...");
        }

        // --- then wait until every elevator has finished (safety limit: 5 more minutes) ---
        long giveUp = System.currentTimeMillis() + 5 * 60_000;
        while (!live.allIdle() && System.currentTimeMillis() < giveUp) {
            Thread.sleep(500);
        }

        // ===== THE RESULT: what each brain achieved over the rides it served =====
        // wait = keypad press -> pickup, journey = keypad press -> drop-off, from the brains' own results.
        // Each sector is judged on its own rides; a passenger who changes cars is simply one ride per sector.
        List<PlanEvaluation> sectorResults = live.sectorResults();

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
        System.out.println("Step-outs (overloads): " + live.steppedOut()
                + "   (the brains count a party that stepped out as picked up; trips.csv has the real waits)");

        // ===== whole trips, as the passengers lived them (transfers included): one row per passenger =====
        live.writeTrips(Path.of("trips.csv"));

        live.stop();
        console.println("Done. The results are at the end of run-log.txt; every passenger's whole trip is in trips.csv.");
        System.exit(0);   // ends the program, including the daemon elevator threads
    }

    private static volatile boolean manualOpen = true;   // false once the scenario's time frame is over

    private static volatile String watchedCar = null;      // the car whose inside panel is shown (null = none)

    // The keyboard while the scenario runs. Only these answers go to the console; everything else is in run-log.txt.
    //   p FROM TO   send a passenger in (their trip is in the log under their label, M1, M2, ...)
    //   c A         step into car A: show its inside panel, and again every time it gets a new stop
    //   c           step out (stop showing)
    private static void startConsole(LiveSystem live, int lengthMinutes, PrintStream console) {
        int floors = live.floors();
        console.println("Running for " + lengthMinutes + " min. The log is run-log.txt. Commands:");
        console.println("  p FROM TO [KG]   add a passenger (floors 1-" + floors + ", 80 kg unless given), e.g. p 5 "
                + Math.min(floors, 30) + "   or   p 1 9 450");
        console.println("  c CAR       watch a car's inside panel, e.g. c A   (c alone stops)");

        Thread reader = new Thread(() -> {
            Scanner in = new Scanner(System.in);
            while (in.hasNextLine()) {
                String[] p = in.nextLine().trim().split("\\s+");
                if (p.length == 1 && p[0].isEmpty()) continue;
                switch (p[0].toLowerCase(Locale.ROOT)) {
                    case "p" -> addPassenger(live, p, console);
                    case "c" -> watchCar(live, p, console);
                    default -> console.println("Commands: p FROM TO  |  c CAR  |  c");
                }
            }
        }, "console-commands");
        reader.setDaemon(true);   // never keeps the program alive at the end
        reader.start();

        // Looks at the watched car's panel 10 times a second and prints it when it changes, like glancing up at it
        Thread panel = new Thread(() -> {
            String shownCar = null;
            int shownFloor = -1;
            while (true) {
                String car = watchedCar;
                if (car != null) {
                    int floor = live.car(car).target();
                    if (!car.equals(shownCar) || floor != shownFloor) {
                        console.println("[" + car + " panel] " + floor);
                        shownFloor = floor;
                    }
                }
                shownCar = car;
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
            }
        }, "car-panel");
        panel.setDaemon(true);
        panel.start();
    }

    private static void addPassenger(LiveSystem live, String[] p, PrintStream console) {
        if (!manualOpen) {
            console.println("Scenario time is over: no more passengers.");
            return;
        }
        if (p.length != 3 && p.length != 4) {
            console.println("Type: p FROM TO [KG]   e.g. p 5 12   or   p 1 9 450");
            return;
        }
        try {
            int from = Integer.parseInt(p[1]);
            int to = Integer.parseInt(p[2]);
            double kg = p.length == 4 ? Double.parseDouble(p[3]) : 80.0;
            String label = live.rideNow(from, to, kg);
            console.println(label + " sent: " + from + " -> " + to + String.format(Locale.ROOT, ", %.0f kg", kg)
                    + "   (search run-log.txt for \"" + label + " \")");
        } catch (NumberFormatException e) {
            console.println("Floors must be whole numbers and KG a number, e.g. p 5 12 or p 1 9 450");
        } catch (IllegalArgumentException e) {
            console.println("Not sent: " + e.getMessage());
        }
    }

    private static void watchCar(LiveSystem live, String[] p, PrintStream console) {
        if (p.length == 1) {
            if (watchedCar != null) console.println("Stepped out of " + watchedCar + ".");
            watchedCar = null;
            return;
        }
        String id = p[1].toUpperCase(Locale.ROOT);
        if (!live.carIds().contains(id)) {
            console.println("No car " + id + ". Cars here: " + live.carIds());
            return;
        }
        watchedCar = id;   // the panel thread prints it straight away, then on every new stop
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
