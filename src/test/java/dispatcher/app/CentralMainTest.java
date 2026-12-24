package dispatcher.app;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import dispatcher.api.BrainApiClient;
import dispatcher.api.BrainServer;
import dispatcher.api.dto.PassengerRequest;
import dispatcher.building.Building;
import dispatcher.timing.Physics;

/** The central as a program: its command line, and that what it builds really answers. */
class CentralMainTest {

    @Test
    void noArgumentsGiveTheContractsDefaults() {
        CentralMain.Options o = CentralMain.parse(new String[] {});
        assertEquals(Building.custom(3, 2), o.building());
        assertEquals(8080, o.port());
        assertFalse(o.look());
        // the contract's building gets the contract's rules: 12 passengers, no lobby queue; physics stay ours
        assertEquals(12, o.capacity());
        assertFalse(o.lobbyQueues());
        assertEquals(Physics.Profile.OURS, o.physics());
    }

    @Test
    void aBuildingOfOursKeepsOurRulesUnlessTold() {
        CentralMain.Options own = CentralMain.parse(new String[] {"--building", "TOWER"});
        assertEquals(0, own.capacity());                  // 0: our own load rule
        assertTrue(own.lobbyQueues());

        CentralMain.Options changed = CentralMain.parse(new String[] {
            "--building", "SMALL", "--capacity", "12", "--lobby", "off", "--physics", "Contract"});
        assertEquals(12, changed.capacity());
        assertFalse(changed.lobbyQueues());
        assertEquals(Physics.Profile.CONTRACT, changed.physics());

        CentralMain.Options plainButOurs = CentralMain.parse(new String[] {"--floors", "10", "--capacity", "3", "--lobby", "on"});
        assertEquals(3, plainButOurs.capacity());
        assertTrue(plainButOurs.lobbyQueues());
    }

    @Test
    void badRuleOptionsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--capacity", "0"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--capacity", "many"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--lobby", "maybe"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--physics", "moon"}));
    }

    @Test
    void floorsElevatorsAndPortMakeAOneSectorBuilding() {
        CentralMain.Options o = CentralMain.parse(new String[] {"--floors", "30", "--elevators", "3", "--port", "9000"});
        assertEquals(Building.custom(30, 3), o.building());
        assertEquals(1, o.building().sectorCount());
        assertEquals(9000, o.port());
    }

    @Test
    void aBuildingComesByNameAndTheModeIsChosen() {
        CentralMain.Options o = CentralMain.parse(new String[] {"--building", "tower", "--mode", "look"});
        assertSame(Building.TOWER, o.building());
        assertTrue(o.look());
        assertEquals(8080, o.port());
    }

    @Test
    void wrongArgumentsAreRefusedWithAMessage() {
        // not numbers, missing values, unknown names
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--floors", "ten"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--floors"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--colour", "red"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"floors", "10"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--building", "CASTLE"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--mode", "FAST"}));
        // out of the course's limits
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--floors", "2"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--floors", "201"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--elevators", "1"}));
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--elevators", "21"}));
        // a port that can't hold all the sectors
        assertThrows(IllegalArgumentException.class, () -> CentralMain.parse(new String[] {"--port", "0"}));
        assertThrows(IllegalArgumentException.class,
                () -> CentralMain.parse(new String[] {"--building", "TOWER", "--port", "65534"}));
    }

    @Test
    void aBuildingAndFloorsOrElevatorsCannotBeMixed() {
        assertThrows(IllegalArgumentException.class,
                () -> CentralMain.parse(new String[] {"--building", "SMALL", "--floors", "10"}));
        assertThrows(IllegalArgumentException.class,
                () -> CentralMain.parse(new String[] {"--building", "SMALL", "--elevators", "3"}));
    }

    @Test
    void theBrainItMakesAnswersAndNamesItsCarsAandB() throws Exception {
        List<BrainServer> servers = CentralMain.create(new CentralMain.Options(
                Building.custom(10, 2), 0, false, 12, false, Physics.Profile.OURS));
        assertEquals(1, servers.size());
        BrainServer server = servers.get(0);
        server.start();
        try {
            BrainApiClient client = new BrainApiClient("http://localhost:" + server.port());
            // a one-sector building has plain letters for its cars: A, B
            assertEquals("A", client.submitRequest(new PassengerRequest(3, 9)).elevatorID());
        } finally {
            server.stop();
        }
    }

    @Test
    void carLettersCarryOnAcrossTheSectors() {
        assertEquals("A", Building.SMALL.carName(0, 0));
        assertEquals("B", Building.SMALL.carName(0, 1));
        assertEquals("A", Building.TOWER.carName(0, 0));              // sector 1: A-D
        assertEquals("E", Building.TOWER.carName(1, 0));              // sector 2: E-H
        assertEquals("T", Building.TOWER.carName(4, 3));              // sector 5 ends with the 20th car
        assertEquals(4, Building.TOWER.firstCar(1));
        assertEquals(1, Building.TOWER.sectorOfCar("G"));
        assertEquals(4, Building.TOWER.sectorOfCar("T"));
    }
}
