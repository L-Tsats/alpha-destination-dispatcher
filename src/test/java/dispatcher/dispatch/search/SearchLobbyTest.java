package dispatcher.dispatch.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import dispatcher.dispatch.eval.Capacity;
import dispatcher.dispatch.eval.LoadModel;
import dispatcher.dispatch.eval.LoadReading;
import dispatcher.dispatch.eval.Request;
import dispatcher.dispatch.eval.Stop;

public class SearchLobbyTest {

    // 5 parties booked for one car at floor 1 (pressed at 0, 1, 2, 3, 4 s), going to 5..9; capacity 3 parties
    private static List<Request> fiveAtTheLobby() {
        List<Request> rs = new ArrayList<>();
        for (int i = 0; i < 5; i++) rs.add(new Request("r" + i, 1, 5 + i, i));
        return rs;
    }

    @Test
    void withoutALobbyQueueFiveCantAllBoardSoThereIsNoPlan() {
        Search search = new Search(20);
        assertNull(search.searchBestroute(fiveAtTheLobby(), 1, 10.0));
    }

    @Test
    void withALobbyQueueTheFirstThreeGoNowAndTheOthersOnALaterVisit() {
        Search search = new Search(20);
        search.setCapacity(new Capacity(LoadModel.DEFAULT, LoadReading.NONE, false, List.of(), Set.of(1)));
        List<Stop> route = search.searchBestroute(fiveAtTheLobby(), 1, 10.0);
        assertNotNull(route);

        // first stop: floor 1, the three who pressed first
        Stop first = route.get(0);
        assertEquals(1, first.getFloor());
        List<String> ids = new ArrayList<>();
        for (Request r : first.getBoarding()) ids.add(r.getRequestId());
        assertEquals(List.of("r0", "r1", "r2"), ids);

        // floor 1 is visited again later for r3 and r4
        int lobbyVisits = 0;
        for (Stop s : route) if (s.getFloor() == 1 && !s.getBoarding().isEmpty()) lobbyVisits++;
        assertTrue(lobbyVisits >= 2);
    }
}
