package dispatcher.scenario;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dispatcher.building.Building;
import dispatcher.building.Building.Sector;
import dispatcher.sim.traffic.Knot;
import dispatcher.sim.traffic.Passenger;
import dispatcher.sim.traffic.TrafficType;

/** A scenario file carries its building, so it opens anywhere (and old files, with only a name, still open). */
class ScenarioFileTest {
    private static final List<Knot> KNOTS = List.of(new Knot(0, 2.0));

    @Test
    void aCustomBuildingSurvivesSaveAndLoad(@TempDir Path dir) throws IOException {
        Building custom = Building.custom(30, 3);
        Path file = dir.resolve("custom.json");
        ScenarioFile.generate("c", custom, 4, TrafficType.MIXED, KNOTS, 1).save(file);

        Building back = ScenarioFile.load(file).building();

        assertEquals(custom, back);
        assertEquals(30, back.floors());
        assertEquals(3, back.cars());
    }

    @Test
    void aTemplateThatIsNotInTheBuildingsFolderStillOpens(@TempDir Path dir) throws IOException {
        // a building no template file describes: the scenario must not need one
        Building mine = new Building("NOWHERE-" + System.nanoTime(),
                List.of(new Sector(1, 12, 2), new Sector(12, 25, 1)));
        Path file = dir.resolve("mine.json");
        ScenarioFile.generate("m", mine, 4, TrafficType.MIXED, KNOTS, 1).save(file);

        Building back = ScenarioFile.load(file).building();

        assertEquals(mine, back);
        assertEquals(2, back.sectorCount());
        assertEquals(12, back.nextHop(3, 20));
    }

    @Test
    void aBuiltInComesBackAsTheBuiltInItself(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("tower.json");
        ScenarioFile.generate("t", Building.TOWER, 3, TrafficType.MIXED, KNOTS, 2).save(file);

        assertSame(Building.TOWER, ScenarioFile.load(file).building());
    }

    @Test
    void theFileKeepsTheSameCrowd(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("crowd.json");
        ScenarioFile made = ScenarioFile.generate("k", Building.custom(15, 2), 5, TrafficType.MIXED, KNOTS, 7);
        made.save(file);

        List<Passenger> a = made.passengers();
        List<Passenger> b = ScenarioFile.load(file).passengers();

        assertFalse(a.isEmpty());
        assertEquals(a.size(), b.size());
        for (int i = 0; i < a.size(); i++) {
            assertEquals(a.get(i).getFromFloor(), b.get(i).getFromFloor());
            assertEquals(a.get(i).getToFloor(), b.get(i).getToFloor());
            assertEquals(a.get(i).getTime(), b.get(i).getTime(), 1e-9);
        }
        assertTrue(a.stream().allMatch(p -> p.getFromFloor() <= 15 && p.getToFloor() <= 15));
    }

    @Test
    void anOldFileWithOnlyABuildingNameStillOpens(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("old.json");
        Files.writeString(file, """
                { "name": "old", "building": "SMALL", "lengthMinutes": 2,
                  "passengers": [ { "count": 1, "from": 1, "to": 5, "time": 0.5, "weight": 80.0 } ] }
                """);

        ScenarioFile f = ScenarioFile.load(file);

        assertSame(Building.SMALL, f.building());
        assertEquals(1, f.passengers().size());
    }

    @Test
    void anOldFileNamingAnUnknownBuildingIsRefusedAtOpen(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("lost.json");
        Files.writeString(file, """
                { "name": "lost", "building": "CASTLE", "lengthMinutes": 2, "passengers": [] }
                """);

        assertThrows(IOException.class, () -> ScenarioFile.load(file));
    }

    @Test
    void aFileWithAnInvalidSectorListIsRefusedAtOpen(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("bad.json");
        Files.writeString(file, """
                { "name": "bad", "building": "BAD", "lengthMinutes": 2, "passengers": [],
                  "sectors": [ { "minFloor": 1, "maxFloor": 10, "cars": 2 }, { "minFloor": 15, "maxFloor": 20, "cars": 2 } ] }
                """);

        assertThrows(IOException.class, () -> ScenarioFile.load(file));
    }
}
