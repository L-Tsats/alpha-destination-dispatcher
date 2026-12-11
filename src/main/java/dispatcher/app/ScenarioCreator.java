package dispatcher.app;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;

import dispatcher.building.Building;
import dispatcher.scenario.ScenarioFile;
import dispatcher.sim.traffic.Knot;
import dispatcher.sim.traffic.TrafficType;

/**
 * Console app that builds a scenario and saves it to scenarios/<name>.json.
 * Run: java -cp target\alpha-destination-dispatcher-1.0-SNAPSHOT.jar dispatcher.app.ScenarioCreator
 * The questions only collect the parameters; ScenarioFile.generate(...) does the work,
 * so a GUI can call that directly later.
 */
public class ScenarioCreator {

    public static void main(String[] args) throws Exception { // TODO 1: Replace later with a GUI
        Scanner in = new Scanner(System.in);
        System.out.println("=== Scenario creator ===");
        
        // --- scenario name and file --- gui
        String name = askName(in, "my-scenario");
        Path out = Path.of("scenarios", name + ".json");
        OUTER:
        while (true) {
            if (out.toFile().exists()) {
                System.out.println("Warning: " + out.toAbsolutePath() + " already exists.");
                String response = askText(in, "Proceed with overwriting (o), change name (c), or abort (a)", "c").toLowerCase(Locale.ROOT);
                switch (response) { // TODO 2: Add a new option to open the pre-existent file for changing (AFTER GUI)
                    case "a" -> {
                        System.out.println("Aborting.");
                        return;
                    }
                    case "o" -> {
                        System.out.println("Overwriting.");
                        break OUTER;
                    }
                    case "c" -> {
                        name = askName(in, "my-scenario");
                        out = Path.of("scenarios", name + ".json");
                    }
                    default -> {
                        System.out.println("Invalid response. Defaulting to new name.");
                        name = askName(in, "my-scenario");
                        out = Path.of("scenarios", name + ".json");
                    }
                }
            } else {
                break;
            }
        }
        
        // --- building, length, traffic, seed --- gui
        System.out.println("Building: 1) SMALL  20 floors, 2 cars   2) MEDIUM  40 floors, 4 cars   3) TOWER  200 floors, 20 cars");
        Building building = switch (askInt(in, "Choose 1-3", 1, 3, 1)) {
            case 2 -> Building.MEDIUM;
            case 3 -> Building.TOWER;
            default -> Building.SMALL;
        };

        int length = askInt(in, "Length in minutes", 1, 24 * 60, 5);

        System.out.println("Traffic: 1) UP_PEAK (everyone from floor 1)   2) DOWN_PEAK (everyone to floor 1)   3) MIXED (any floor to any floor)");
        TrafficType traffic = switch (askInt(in, "Choose 1-3", 1, 3, 3)) {
            case 1 -> TrafficType.UP_PEAK;
            case 2 -> TrafficType.DOWN_PEAK;
            default -> TrafficType.MIXED;
        };

        int seed = askInt(in, "Random seed (same seed, same passengers)", 0, Integer.MAX_VALUE, 1);

        // --- the lambda curve: passengers per minute, straight lines between knots ---
        System.out.println("Lambda = passengers per minute. Between two knots it changes in a straight line;");
        System.out.println("after the last knot it stays flat until the end.");
        List<Knot> knots = new ArrayList<>();
        knots.add(new Knot(0, askPositive(in, "Lambda at minute 0", 2.0)));
        System.out.println("Knot commands (the list is kept in time order):");
        System.out.println("  a MINUTE LAMBDA      add a knot, at any minute       e.g.  a 3 6.5");
        System.out.println("  e N MINUTE LAMBDA    change knot N (move and/or new lambda)  e.g.  e 2 4 8");
        System.out.println("  d N                  delete knot N");
        System.out.println("  Enter                done");
        while (true) {
            printKnots(knots);
            System.out.print("> ");
            String line = in.hasNextLine() ? in.nextLine().trim() : "";
            if (line.isEmpty()) break;
            String problem = applyKnotCommand(knots, line.split("\\s+"), length);
            if (problem != null) System.out.println("  " + problem);
        }

        ScenarioFile file = ScenarioFile.generate(name, building, length, traffic, knots, seed);
        file.save(out);

        System.out.println();
        System.out.println("Saved " + out.toAbsolutePath());
        System.out.println(file.passengers().size() + " passenger parties over " + length + " minutes on " + building
                + " (" + building.floors() + " floors, " + building.cars() + " cars).");
        System.out.println("Run it: java -jar target\\alpha-destination-dispatcher-1.0-SNAPSHOT.jar " + out + " MCTS   (or LOOK)");
    }

    // ---------- knot editing ----------

    private static void printKnots(List<Knot> knots) {
        System.out.println("Knots:");
        for (int i = 0; i < knots.size(); i++) {
            Knot k = knots.get(i);
            System.out.println("  " + (i + 1) + ")  minute " + fmt(k.getStartMinute()) + "   lambda " + fmt(k.getLambda()));
        }
    }

    // Applies one command to the list and keeps it sorted by minute. Returns what was wrong, or null if it worked.
    // Rules: minutes from 0 up to (not including) the length, no two knots on the same minute, lambda above 0.
    // The minute-0 knot always stays (the curve needs a start): its lambda can change, but it can't move or go.
    private static String applyKnotCommand(List<Knot> knots, String[] p, int length) {
        try {
            switch (p[0].toLowerCase()) {
                case "a" -> {
                    double minute = Double.parseDouble(p[1]);
                    double lambda = Double.parseDouble(p[2]);
                    String problem = checkKnot(knots, minute, lambda, length, -1);
                    if (problem != null) return problem;
                    knots.add(new Knot(minute, lambda));
                }
                case "e" -> {
                    int i = Integer.parseInt(p[1]) - 1;
                    if (i < 0 || i >= knots.size()) return "There is no knot " + p[1] + ".";
                    double minute = Double.parseDouble(p[2]);
                    double lambda = Double.parseDouble(p[3]);
                    if (knots.get(i).getStartMinute() == 0 && minute != 0) {
                        return "The minute-0 knot stays at minute 0 (you can change its lambda: e " + (i + 1) + " 0 LAMBDA).";
                    }
                    String problem = checkKnot(knots, minute, lambda, length, i);
                    if (problem != null) return problem;
                    knots.set(i, new Knot(minute, lambda));
                }
                case "d" -> {
                    int i = Integer.parseInt(p[1]) - 1;
                    if (i < 0 || i >= knots.size()) return "There is no knot " + p[1] + ".";
                    if (knots.get(i).getStartMinute() == 0) return "The minute-0 knot can't be deleted (change its lambda instead).";
                    knots.remove(i);
                }
                default -> {
                    return "Unknown command \"" + p[0] + "\". Use a, e, d, or Enter to finish.";
                }
            }
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            return "Couldn't read that. Examples: \"a 3 6.5\", \"e 2 4 8\", \"d 2\" (use a dot: 2.5).";
        }
        knots.sort((x, y) -> Double.compare(x.getStartMinute(), y.getStartMinute()));
        return null;
    }

    // skip: index of the knot being edited (it may keep its own minute), or -1 when adding
    private static String checkKnot(List<Knot> knots, double minute, double lambda, int length, int skip) {
        if (minute < 0 || minute >= length) return "The minute must be from 0 up to (not including) " + length + ".";
        if (lambda <= 0) return "Lambda must be above 0.";
        for (int i = 0; i < knots.size(); i++) {
            if (i != skip && knots.get(i).getStartMinute() == minute) {
                return "Knot " + (i + 1) + " is already at minute " + fmt(minute) + " (edit it with: e " + (i + 1) + " MINUTE LAMBDA).";
            }
        }
        return null;
    }

    // ---------- console helpers: Enter keeps the default shown in [brackets] ----------

    private static String askText(Scanner in, String question, String dflt) {
        System.out.print(question + (dflt.isEmpty() ? "" : " [" + dflt + "]") + ": ");
        if (!in.hasNextLine()) return dflt;
        String line = in.nextLine().trim();
        return line.isEmpty() ? dflt : line.replace(' ', '-');
    }

    private static String askName(Scanner in, String dflt) {
        while (true) {
            String name = askText(in, "Scenario name (file name, spaces convert to hyphens)", dflt);
            if (name.matches("[a-zA-Z0-9_-]+")) return name;
            System.out.println("  Use only letters, digits, hyphen and underscore.");
        }
    }

    private static int askInt(Scanner in, String question, int min, int max, int dflt) {
        while (true) {
            System.out.print(question + " [" + dflt + "]: ");
            if (!in.hasNextLine()) return dflt;
            String line = in.nextLine().trim();
            if (line.isEmpty()) return dflt;
            try {
                int v = Integer.parseInt(line);
                if (v >= min && v <= max) return v;
            } catch (NumberFormatException ignored) { }
            System.out.println("  Type a whole number from " + min + " to " + max + ".");
        }
    }

    private static double askPositive(Scanner in, String question, double dflt) {
        while (true) {
            System.out.print(question + " [" + fmt(dflt) + "]: ");
            if (!in.hasNextLine()) return dflt;
            String line = in.nextLine().trim();
            if (line.isEmpty()) return dflt;
            try {
                double v = Double.parseDouble(line);
                if (v > 0) return v;
            } catch (NumberFormatException ignored) { }
            System.out.println("  Type a number above 0 (use a dot: 2.5).");
        }
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
