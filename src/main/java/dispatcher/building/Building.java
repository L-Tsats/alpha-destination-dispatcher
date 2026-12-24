package dispatcher.building;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

/**
 * A building: floors numbered 1..floors from the ground floor up, split into SECTORS. Each sector has its own
 * brain and its own cars. Neighbouring sectors share one floor (the transfer floor): a passenger whose trip
 * leaves the sector rides to the shared floor, then presses again there for the next sector.
 *
 * A building is plain data (the sector list), so a new one needs no new code:
 *   SMALL, MEDIUM, TOWER        the three built-in templates
 *   Building.custom(30, 3)      one sector of 30 floors and 3 cars (what a plain "floors + elevators" means)
 *   buildings/NAME.json         your own template: copy one of the files in buildings/ and edit the numbers
 *   Building.parse("TOWER")     a built-in or a template by name, "30x3" for custom(30, 3), or a path to a .json file
 *
 * Limits (the course's): 3-200 floors, 2-20 cars in all.
 */
public final class Building {
    public static final int MIN_FLOORS = 3;
    public static final int MAX_FLOORS = 200;
    public static final int MIN_CARS = 2;
    public static final int MAX_CARS = 20;

    // floors minFloor..maxFloor (both included, building floor numbers) served by `cars` cars
    public record Sector(int minFloor, int maxFloor, int cars) {
        public int floors() { return maxFloor - minFloor + 1; }
    }

    public static final Building SMALL = new Building("SMALL", List.of(new Sector(1, 20, 2)));
    public static final Building MEDIUM = new Building("MEDIUM", List.of(new Sector(1, 40, 4)));
    // Sectors share their boundary floors: 1-40, 40-80, 80-120, 120-160, 160-200
    public static final Building TOWER = new Building("TOWER", List.of(
            new Sector(1, 40, 4), new Sector(40, 80, 4), new Sector(80, 120, 4),
            new Sector(120, 160, 4), new Sector(160, 200, 4)));

    private static final Building[] PRESETS = { SMALL, MEDIUM, TOWER };

    // Where template files live (relative to where the program is started)
    public static final Path TEMPLATE_DIR = Path.of("buildings");
    private static final Gson GSON = new Gson();

    // The shape of a template file:  { "name": "MIDRISE", "sectors": [ {"minFloor":1, "maxFloor":30, "cars":3}, ... ] }
    private record TemplateFile(String name, List<Sector> sectors) { }

    private final String name;
    private final List<Sector> sectors;
    private final int floors;
    private final int cars;

    // Checks the sector list: it is the one place that says what a valid building is
    public Building(String name, List<Sector> sectors) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("a building needs a name");
        if (sectors == null || sectors.isEmpty()) throw new IllegalArgumentException(name + ": no sectors");
        int totalCars = 0;
        for (int i = 0; i < sectors.size(); i++) {
            Sector s = sectors.get(i);
            if (s == null) throw new IllegalArgumentException(name + ": sector " + (i + 1) + " is empty");
            if (s.floors() < 2) throw new IllegalArgumentException(name + ": sector " + (i + 1) + " needs at least 2 floors");
            if (s.cars() < 1) throw new IllegalArgumentException(name + ": sector " + (i + 1) + " needs at least 1 car");
            int expectedMin = i == 0 ? 1 : sectors.get(i - 1).maxFloor();   // the first starts on floor 1, the rest on the shared floor
            if (s.minFloor() != expectedMin) {
                throw new IllegalArgumentException(name + ": sector " + (i + 1) + " must start on floor " + expectedMin
                        + " (the shared floor), not " + s.minFloor());
            }
            totalCars += s.cars();
        }
        int totalFloors = sectors.get(sectors.size() - 1).maxFloor();
        if (totalFloors < MIN_FLOORS || totalFloors > MAX_FLOORS) {
            throw new IllegalArgumentException(name + ": floors must be " + MIN_FLOORS + "-" + MAX_FLOORS + ", not " + totalFloors);
        }
        if (totalCars < MIN_CARS || totalCars > MAX_CARS) {
            throw new IllegalArgumentException(name + ": elevators must be " + MIN_CARS + "-" + MAX_CARS + ", not " + totalCars);
        }
        this.name = name;
        this.sectors = List.copyOf(sectors);
        this.floors = totalFloors;
        this.cars = totalCars;
    }

    // One sector over all the floors: the simple building of the REST contract (floors + elevators, no transfers)
    public static Building custom(int floors, int cars) {
        return new Building(floors + "x" + cars, List.of(new Sector(1, floors, cars)));
    }

    public String name() { return name; }
    public int floors() { return floors; }
    public int cars() { return cars; }

    @Override
    public String toString() { return name; }

    @Override
    public boolean equals(Object o) {
        return o instanceof Building b && b.name.equals(name) && b.sectors.equals(sectors);
    }

    @Override
    public int hashCode() { return name.hashCode() * 31 + sectors.hashCode(); }

    // The built-in templates (what a drop-down lists first)
    public static Building[] values() { return PRESETS.clone(); }

    // ---------- sectors ----------

    public int sectorCount() { return sectors.size(); }
    public List<Sector> sectors() { return sectors; }

    // Lowest and highest floor of a sector (building numbering), and how many floors its brain sees
    public int sectorMin(int sector) { return sectors.get(sector).minFloor(); }
    public int sectorMax(int sector) { return sectors.get(sector).maxFloor(); }
    public int sectorFloors(int sector) { return sectors.get(sector).floors(); }

    // How many cars the sector has
    public int carsInSector(int sector) { return sectors.get(sector).cars(); }

    // Which sector carries a trip that starts on `from` and goes toward `to`.
    // On a shared floor (40, 80, ...) going up means the sector above, going down the sector below.
    public int sectorOf(int from, int to) {
        int below = -1;
        int above = -1;
        for (int s = 0; s < sectors.size(); s++) {
            if (from >= sectorMin(s) && from <= sectorMax(s)) {
                if (below < 0) below = s; else above = s;
            }
        }
        if (below < 0) throw new IllegalArgumentException("floor " + from + " is not in " + name);
        return (above >= 0 && to > from) ? above : below;
    }

    // Where a passenger on `from` who wants `to` rides next: `to` itself if this sector reaches it,
    // otherwise the sector's shared floor in that direction (the transfer floor).
    // In the tower: 5 -> 90 gives 40, then 40 -> 90 gives 80, then 80 -> 90 gives 90.
    public int nextHop(int from, int to) {
        int sector = sectorOf(from, to);
        if (to >= sectorMin(sector) && to <= sectorMax(sector)) return to;
        return to > from ? sectorMax(sector) : sectorMin(sector);
    }

    // Building floor -> the sector brain's own floor (1 is the sector's lowest floor), and back
    public int toLocal(int buildingFloor, int sector) {
        return buildingFloor - sectorMin(sector) + 1;
    }

    public int toGlobal(int localFloor, int sector) {
        return localFloor + sectorMin(sector) - 1;
    }

    // Each sector's brain listens on the first brain's port + sector:
    // "http://localhost:8080" -> sector 2 -> "http://localhost:8082"
    public static String sectorUrl(String firstBrainUrl, int sector) {
        int colon = firstBrainUrl.lastIndexOf(':');
        int port = Integer.parseInt(firstBrainUrl.substring(colon + 1));
        return firstBrainUrl.substring(0, colon + 1) + (port + sector);
    }

    // ---------- finding a building ----------

    /**
     * One building from text: a built-in ("SMALL", "medium", "TOWER"), "30x3" (30 floors, 3 cars, one sector),
     * a template by name (buildings/NAME.json, any letter case), or a path to a template file.
     * IllegalArgumentException with a plain message if there is no such building or the file is not a valid one.
     */
    public static Building parse(String text) {
        String t = text.trim();
        String upper = t.toUpperCase(Locale.ROOT);
        for (Building b : PRESETS) {
            if (b.name.equals(upper)) return b;
        }
        if (upper.matches("\\d+X\\d+")) {
            int x = upper.indexOf('X');
            try {
                return custom(Integer.parseInt(upper.substring(0, x)), Integer.parseInt(upper.substring(x + 1)));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("not a building: " + text);   // numbers too big for an int
            }
        }
        Path file = templateFile(t);
        if (file != null) {
            try {
                return load(file);
            } catch (IOException e) {
                throw new IllegalArgumentException(e.getMessage());
            }
        }
        List<String> names = new ArrayList<>();
        for (Building b : available()) names.add(b.name);
        throw new IllegalArgumentException("unknown building '" + text + "': use one of " + names
                + ", FLOORSxELEVATORS (e.g. 30x3), or the path of a template .json file");
    }

    /**
     * Reads a template file. IOException if it can't be read or isn't a building file;
     * IllegalArgumentException if it is one but the building is not valid (the message says why).
     */
    public static Building load(Path file) throws IOException {
        TemplateFile f;
        try {
            f = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), TemplateFile.class);
        } catch (JsonParseException e) {
            throw new IOException(file + " is not a building file: " + e.getMessage());
        }
        if (f == null || f.sectors() == null) {
            throw new IOException(file + " is not a building file (it needs a list of sectors)");
        }
        String name = (f.name() == null || f.name().isBlank()) ? stem(file) : f.name().trim();
        return new Building(name, f.sectors());
    }

    // The built-ins first, then every valid template in buildings/ (in file name order); a broken file is skipped
    public static List<Building> available() {
        List<Building> list = new ArrayList<>(List.of(PRESETS));
        if (Files.isDirectory(TEMPLATE_DIR)) {
            List<Path> files = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(TEMPLATE_DIR, "*.json")) {
                for (Path p : stream) files.add(p);
            } catch (IOException e) {
                return list;
            }
            files.sort(null);
            for (Path p : files) {
                try {
                    list.add(load(p));
                } catch (IOException | IllegalArgumentException e) {
                    System.err.println("Skipping building template " + p + ": " + e.getMessage());
                }
            }
        }
        return list;
    }

    // buildings/NAME.json for NAME (any letter case), or the file itself if the text is the path of a .json file
    private static Path templateFile(String text) {
        try {
            Path direct = Path.of(text);
            if (text.toLowerCase(Locale.ROOT).endsWith(".json") && Files.isRegularFile(direct)) return direct;
            if (!Files.isDirectory(TEMPLATE_DIR)) return null;
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(TEMPLATE_DIR, "*.json")) {
                for (Path p : stream) {
                    if (stem(p).equalsIgnoreCase(text)) return p;
                }
            }
        } catch (InvalidPathException | IOException e) {
            // not a usable path: no such template
        }
        return null;
    }

    private static String stem(Path file) {
        String n = file.getFileName().toString();
        return n.substring(0, n.length() - ".json".length());
    }

    // ---------- car names: one letter per car, A.. across the whole building (at most 20: A to T) ----------

    // How many cars come before this sector's (so the sector's first car is the letter after them)
    public int firstCar(int sector) {
        int before = 0;
        for (int s = 0; s < sector; s++) before += sectors.get(s).cars();
        return before;
    }

    // The name of the sector's i-th car (from 0): in the tower sector 1 has A-D, sector 2 E-H, ..., sector 5 Q-T
    public String carName(int sector, int i) {
        return String.valueOf((char) ('A' + firstCar(sector) + i));
    }

    // Which sector a car belongs to
    public int sectorOfCar(String carName) {
        if (carName == null || carName.length() != 1) throw new IllegalArgumentException("no car " + carName);
        int index = carName.charAt(0) - 'A';
        for (int s = 0; s < sectors.size(); s++) {
            if (index >= firstCar(s) && index < firstCar(s) + sectors.get(s).cars()) return s;
        }
        throw new IllegalArgumentException("no car " + carName + " in " + name);
    }
}
