package dispatcher.dispatch.eval;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

public class LoadModelTest {

    private static Request party(String id) {
        return new Request(id, 1, 5, 0.0);
    }

    @Test
    void requestRuleCountsParties() {
        LoadModel three = LoadModel.requests(3);
        assertTrue(three.fits(List.of(party("a"), party("b"), party("c")), LoadReading.NONE));
        assertFalse(three.fits(List.of(party("a"), party("b"), party("c"), party("d")), LoadReading.NONE));
    }

    @Test
    void onePartyAlwaysFitsEvenWhenHeavy() {
        LoadModel weight = LoadModel.weight(630, 0.95);
        LoadReading heavy = new LoadReading(Set.of("a"), 900.0);
        assertTrue(weight.fits(List.of(party("a")), heavy));
    }

    @Test
    void unknownPartiesWeighMoreTheMoreThereAreAndTheSurerWeWantToBe() {
        LoadModel p95 = LoadModel.weight(630, 0.95);
        LoadModel p99 = LoadModel.weight(630, 0.99);
        for (int k = 1; k < 10; k++) {
            assertTrue(p95.unknownKg(k + 1) > p95.unknownKg(k));
            assertTrue(p99.unknownKg(k) > p95.unknownKg(k));
        }
        // one party: 1-3 people of about 80 kg
        assertTrue(p95.unknownKg(1) > 80 && p95.unknownKg(1) < 300);
    }

    @Test
    void anEmptyCarTakesMorePartiesThanTheOldRuleButNotEndlessly() {
        LoadModel weight = LoadModel.weight(630, 0.95);
        assertTrue(weight.unknownKg(3) <= 630);   // at least what requests(3) allowed
        assertTrue(weight.unknownKg(8) > 630);     // 8 parties are about 900 kg on average
    }

    @Test
    void aLearnedWeightCountsInsteadOfTheEstimate() {
        LoadModel weight = LoadModel.weight(630, 0.95);
        LoadReading inside = new LoadReading(Set.of("a"), 400.0);
        Request heavy = party("h");
        heavy.setKnownKg(250.0);            // what stepped out of an overloaded car
        assertFalse(weight.fits(List.of(party("a"), heavy), inside));   // 650 kg
        heavy.setKnownKg(200.0);
        assertTrue(weight.fits(List.of(party("a"), heavy), inside));    // 600 kg
    }

    @Test
    void measuredRidersCountWithTheirShareOfTheReading() {
        LoadModel weight = LoadModel.weight(630, 0.95);
        LoadReading twoHeavy = new LoadReading(Set.of("a", "b"), 600.0);   // 300 kg each
        assertTrue(weight.fits(List.of(party("a"), party("b")), twoHeavy));                // 600 kg: fits
        assertFalse(weight.fits(List.of(party("a"), party("b"), party("c")), twoHeavy));   // + one unknown: no

        // a ghost (believed inside, really stepped out) only lowers the share, leaving more room
        LoadReading withGhost = new LoadReading(Set.of("a", "ghost"), 100.0);
        assertTrue(weight.fits(List.of(party("a"), party("ghost"), party("c"), party("d")), withGhost));
    }
}
