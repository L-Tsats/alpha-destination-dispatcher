package dispatcher.dispatch.brain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

public class BrainCoreOverloadTest {

    // One car A. A party 3 -> 20 boards at 3; the car leaves 3 at 14 s reporting an overload (700 kg, 500 kg left).
    private static BrainCore overloadedAtThree() {
        BrainCore b = new BrainCore(40, 1);
        b.setFixedSearchSeconds(0.0);
        b.submit(3, 20, 0.0, null);
        b.nextDestination("A", 0.0, 0.0, null);        // goes to 3 (empty car)
        b.nextDestination("A", 14.0, 500.0, 700.0);    // leaves 3: overloaded there
        return b;
    }

    @Test
    void onlyTheSameFloorAndADestinationOfSomeoneInsideMatch() {
        BrainCore b = overloadedAtThree();

        b.submit(3, 15, 20.0, null);   // nobody inside was going to 15
        b.submit(4, 20, 21.0, null);   // different floor
        assertEquals(0, b.getPriorityMatches());

        b.submit(3, 20, 22.0, null);   // floor 3, going where someone inside was going: the refused party
        assertEquals(1, b.getPriorityMatches());

        b.submit(3, 20, 23.0, null);   // one overload matches only once
        assertEquals(1, b.getPriorityMatches());
    }

    @Test
    void tooLateIsNotTheRefusedParty() {
        BrainCore b = overloadedAtThree();
        b.submit(3, 20, 14.0 + 31.0, null);   // more than 30 s after the overload
        assertEquals(0, b.getPriorityMatches());
    }
}
