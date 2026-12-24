package dispatcher.building;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dispatcher.building.Building.Sector;

/** A building is data now; the three built-ins must behave exactly as the old hard-coded ones did. */
class BuildingTest {
    private static final int SECTOR_SIZE = 40;   // the old tower's rule, kept here as the reference

    @Test
    void theBuiltInsKeepTheirShape() {
        assertEquals(20, Building.SMALL.floors());
        assertEquals(2, Building.SMALL.cars());
        assertEquals(1, Building.SMALL.sectorCount());
        assertEquals(20, Building.SMALL.sectorFloors(0));
        assertEquals(2, Building.SMALL.carsInSector(0));

        assertEquals(40, Building.MEDIUM.floors());
        assertEquals(4, Building.MEDIUM.cars());
        assertEquals(1, Building.MEDIUM.sectorCount());

        assertEquals(200, Building.TOWER.floors());
        assertEquals(20, Building.TOWER.cars());
        assertEquals(5, Building.TOWER.sectorCount());
        int[] mins = {1, 40, 80, 120, 160};
        int[] floors = {40, 41, 41, 41, 41};          // sector 1 has 40 floors, the others 41 (they share a floor)
        for (int s = 0; s < 5; s++) {
            assertEquals(mins[s], Building.TOWER.sectorMin(s), "min of sector " + s);
            assertEquals(floors[s], Building.TOWER.sectorFloors(s), "floors of sector " + s);
            assertEquals(4, Building.TOWER.carsInSector(s));
        }
    }

    @Test
    void theTowerRoutesEveryTripLikeTheOldFormulas() {
        Building tower = Building.TOWER;
        for (int from = 1; from <= 200; from++) {
            for (int to = 1; to <= 200; to++) {
                if (from == to) continue;
                // the old static code, as it was
                int oldSector = (from % SECTOR_SIZE == 0 && to > from) ? from / SECTOR_SIZE : (from - 1) / SECTOR_SIZE;
                int min = oldSector == 0 ? 1 : oldSector * SECTOR_SIZE;
                int max = (oldSector + 1) * SECTOR_SIZE;
                int oldHop = (to >= min && to <= max) ? to : (to > from ? max : min);

                assertEquals(oldSector, tower.sectorOf(from, to), "sector of " + from + " -> " + to);
                assertEquals(oldHop, tower.nextHop(from, to), "hop of " + from + " -> " + to);
            }
        }
    }

    @Test
    void localAndBuildingFloorsConvertBothWays() {
        Building tower = Building.TOWER;
        for (int s = 0; s < tower.sectorCount(); s++) {
            int oldLocalOfMin = 1;
            assertEquals(oldLocalOfMin, tower.toLocal(tower.sectorMin(s), s));
            assertEquals(tower.sectorFloors(s), tower.toLocal(tower.sectorMax(s), s));
            for (int local = 1; local <= tower.sectorFloors(s); local++) {
                assertEquals(local, tower.toLocal(tower.toGlobal(local, s), s));
            }
        }
        // the old formula for a sector above the first: global - sector * 40 + 1
        assertEquals(1, tower.toLocal(40, 1));
        assertEquals(41, tower.toLocal(80, 1));
        assertEquals(6, tower.toLocal(45, 1));
        assertEquals(45, tower.toGlobal(6, 1));
        assertEquals(7, tower.toLocal(7, 0));    // the first sector is the identity
    }

    @Test
    void aOneSectorBuildingNeverChangesCars() {
        Building b = Building.custom(30, 3);
        assertEquals(1, b.sectorCount());
        assertEquals(30, b.floors());
        assertEquals(3, b.cars());
        assertEquals("30x3", b.name());
        assertEquals(30, b.nextHop(5, 30));      // the one sector reaches every floor
        assertEquals(0, b.sectorOf(5, 30));
        assertEquals(17, b.toLocal(17, 0));
    }

    @Test
    void buildingsAreFoundByName() {
        assertSame(Building.SMALL, Building.parse("small"));
        assertSame(Building.TOWER, Building.parse(" TOWER "));
        assertEquals(Building.custom(30, 3), Building.parse("30x3"));
        assertEquals(Building.custom(12, 2), Building.parse("12X2"));
        assertThrows(IllegalArgumentException.class, () -> Building.parse("CASTLE"));
        assertThrows(IllegalArgumentException.class, () -> Building.parse("axb"));
    }

    @Test
    void aTemplateOfYourOwnWorksWithoutNewCode() {
        // three sectors sharing floors 10 and 25
        Building b = new Building("MINE", List.of(new Sector(1, 10, 2), new Sector(10, 25, 2), new Sector(25, 30, 1)));
        assertEquals(30, b.floors());
        assertEquals(5, b.cars());
        assertEquals(10, b.nextHop(3, 28));      // first to the shared floor 10
        assertEquals(25, b.nextHop(10, 28));     // then to 25 (on a shared floor going up: the sector above)
        assertEquals(28, b.nextHop(25, 28));     // then there
        assertEquals(1, b.sectorOf(10, 28));
        assertEquals(0, b.sectorOf(10, 3));      // going down from a shared floor: the sector below
        assertEquals(1, b.toLocal(25, 2));
        assertEquals(6, b.toLocal(30, 2));
    }

    @Test
    void theTemplatesInTheBuildingsFolderAreValid() {
        Building mid = Building.parse("midrise");               // buildings/MIDRISE.json, any letter case
        assertEquals("MIDRISE", mid.name());
        assertEquals(60, mid.floors());
        assertEquals(6, mid.cars());
        assertEquals(2, mid.sectorCount());
        assertEquals(30, mid.nextHop(5, 50));                  // the shared floor

        Building high = Building.parse("HighRise");
        assertEquals(120, high.floors());
        assertEquals(3, high.sectorCount());

        List<String> names = Building.available().stream().map(Building::name).toList();
        assertTrue(names.containsAll(List.of("SMALL", "MEDIUM", "TOWER", "MIDRISE", "HIGHRISE")), names.toString());
        assertEquals("SMALL", names.get(0));                    // the built-ins come first
    }

    @Test
    void aTemplateFileCanBeGivenByPath(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("mine.json");
        Files.writeString(file, """
                { "name": "MINE", "sectors": [
                    { "minFloor": 1, "maxFloor": 12, "cars": 2 },
                    { "minFloor": 12, "maxFloor": 20, "cars": 1 } ] }
                """);
        Building b = Building.parse(file.toString());
        assertEquals("MINE", b.name());
        assertEquals(20, b.floors());
        assertEquals(3, b.cars());
        assertEquals(12, b.nextHop(3, 18));

        // without a name the file's name is used
        Path unnamed = dir.resolve("plain.json");
        Files.writeString(unnamed, "{ \"sectors\": [ { \"minFloor\": 1, \"maxFloor\": 9, \"cars\": 2 } ] }");
        assertEquals("plain", Building.load(unnamed).name());
    }

    @Test
    void brokenTemplateFilesAreRefusedWithAMessage(@TempDir Path dir) throws IOException {
        Path notJson = dir.resolve("a.json");
        Files.writeString(notJson, "this is not json");
        Path noSectors = dir.resolve("b.json");
        Files.writeString(noSectors, "{ \"name\": \"B\" }");
        Path gap = dir.resolve("c.json");
        Files.writeString(gap, "{ \"sectors\": [ {\"minFloor\":1,\"maxFloor\":10,\"cars\":2}, {\"minFloor\":12,\"maxFloor\":20,\"cars\":2} ] }");
        Path noCars = dir.resolve("d.json");
        Files.writeString(noCars, "{ \"sectors\": [ {\"minFloor\":1,\"maxFloor\":10} ] }");

        for (Path p : List.of(notJson, noSectors, gap, noCars)) {
            assertThrows(IllegalArgumentException.class, () -> Building.parse(p.toString()), p.toString());
        }
        assertThrows(IOException.class, () -> Building.load(notJson));
        assertThrows(IOException.class, () -> Building.load(noSectors));
        assertThrows(IllegalArgumentException.class, () -> Building.load(gap));
    }

    @Test
    void invalidBuildingsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> Building.custom(2, 2));      // fewer than 3 floors
        assertThrows(IllegalArgumentException.class, () -> Building.custom(201, 4));    // more than 200
        assertThrows(IllegalArgumentException.class, () -> Building.custom(20, 1));     // fewer than 2 cars
        assertThrows(IllegalArgumentException.class, () -> Building.custom(20, 21));    // more than 20
        // sectors that don't share a floor, or don't start on floor 1, or have no car
        assertThrows(IllegalArgumentException.class,
                () -> new Building("X", List.of(new Sector(1, 10, 2), new Sector(12, 20, 2))));
        assertThrows(IllegalArgumentException.class, () -> new Building("X", List.of(new Sector(2, 20, 2))));
        assertThrows(IllegalArgumentException.class,
                () -> new Building("X", List.of(new Sector(1, 10, 2), new Sector(10, 20, 0))));
        assertThrows(IllegalArgumentException.class, () -> new Building("X", List.of()));
    }
}
