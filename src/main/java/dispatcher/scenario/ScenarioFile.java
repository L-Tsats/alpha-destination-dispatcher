package dispatcher.scenario;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import dispatcher.building.Building;
import dispatcher.sim.traffic.Generator;
import dispatcher.sim.traffic.Knot;
import dispatcher.sim.traffic.Passenger;
import dispatcher.sim.traffic.Scenario;
import dispatcher.sim.traffic.TrafficType;

/**
 * A saved scenario: the building, how long it runs, and the exact passengers.
 * The passenger list is what gets played, so every run of a file (MCTS or LOOK, live or sim)
 * sees the same people. The recipe (seed, traffic, knots) is kept only to show how it was made.
 *
 * Make one:  ScenarioFile.generate("rush", Building.TOWER, 5, TrafficType.MIXED, knots, 1).save(path)
 * Use one:   ScenarioFile f = ScenarioFile.load(path);  f.building(), f.lengthMinutes(), f.passengers()
 */
public class ScenarioFile {

    public record KnotEntry(double minute, double lambda) { }

    public record Recipe(long seed, String traffic, List<KnotEntry> knots) { }

    public record PassengerEntry(int count, int from, int to, double time, double weight) { }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private String name;
    private String building;                       // the building's name (the only thing older files have)
    private List<Building.Sector> sectors;         // the building's full sector list: the file needs no template next to it
    private int lengthMinutes;
    private Recipe recipe;
    private List<PassengerEntry> passengers;

    private ScenarioFile() { }        // for Gson

    public ScenarioFile(String name, Building building, int lengthMinutes, Recipe recipe, List<Passenger> passengers) {
        this.name = name;
        this.building = building.name();
        this.sectors = new ArrayList<>(building.sectors());
        this.lengthMinutes = lengthMinutes;
        this.recipe = recipe;
        this.passengers = new ArrayList<>();
        for (Passenger p : passengers) {
            this.passengers.add(new PassengerEntry(p.getBoardingCount(), p.getFromFloor(), p.getToFloor(), p.getTime(), p.getWeight()));
        }
    }

    /**
     * Runs the generator once and keeps its passengers.
     * Throws IllegalArgumentException if the knots are invalid (first must be at minute 0,
     * strictly increasing, all before the end, every lambda above 0).
     */
    public static ScenarioFile generate(String name, Building building, int lengthMinutes,
                                        TrafficType traffic, List<Knot> knots, int seed) {
        Scenario scenario = Scenario.of(lengthMinutes, knots, traffic);
        List<Passenger> passengers = new Generator(seed).simulate(scenario, building.floors());
        List<KnotEntry> knotEntries = new ArrayList<>();
        for (Knot k : knots) {
            knotEntries.add(new KnotEntry(k.getStartMinute(), k.getLambda()));
        }
        return new ScenarioFile(name, building, lengthMinutes, new Recipe(seed, traffic.name(), knotEntries), passengers);
    }

    public void save(Path file) throws IOException {
        if (file.getParent() != null) { Files.createDirectories(file.getParent()); }
        Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
    }

    public static ScenarioFile load(Path file) throws IOException {
        ScenarioFile f = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), ScenarioFile.class);
        if (f == null || f.building == null || f.passengers == null) {
            throw new IOException(file + " is not a scenario file (needs building and passengers)");
        }
        try {
            f.building();   // fail here, with the file's name, not later in the middle of a run
        } catch (IllegalArgumentException e) {
            throw new IOException(file + ": " + e.getMessage());
        }
        return f;
    }

    public String name() { return name; }

    // The saved sector list if the file has one (so a custom building or a template needs nothing else);
    // older files only have the building's name, which must then be a built-in or a template that exists
    public Building building() {
        if (sectors == null || sectors.isEmpty()) return Building.parse(building);
        Building saved = new Building(building, sectors);
        for (Building preset : Building.values()) {
            if (preset.equals(saved)) return preset;   // a built-in comes back as the built-in itself
        }
        return saved;
    }
    public int lengthMinutes() { return lengthMinutes; }
    public Recipe recipe() { return recipe; }

    // The passengers, sorted by time (the keypad feeder and the Runner expect that order
    public List<Passenger> passengers() {
        List<Passenger> list = new ArrayList<>();
        for (PassengerEntry e : passengers) {
            list.add(new Passenger(e.count(), e.from(), e.to(), e.time(), e.weight()));
        }
        list.sort((a, b) -> Double.compare(a.getTime(), b.getTime()));
        return list;
    }
}
