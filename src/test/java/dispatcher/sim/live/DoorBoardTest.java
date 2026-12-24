package dispatcher.sim.live;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

/** A passenger only gets on at an opening whose boarding list has their request id (their turn). */
class DoorBoardTest {

    @Test
    void waitsForTheOpeningThatLetsThisRequestOn() throws Exception {
        DoorBoard board = new DoorBoard();
        board.doorsOpened("A1", 1, List.of("r-1"));      // opening 0: only r-1 may get on
        board.doorsOpened("A1", 1, List.of("r-2"));      // opening 1: r-2's turn

        assertEquals(1, board.waitFor("A1", 1, 0, 100, "r-1"));   // returns "number to watch from next time"
        assertEquals(2, board.waitFor("A1", 1, 0, 100, "r-2"));   // skipped opening 0, took opening 1
    }

    @Test
    void anOpeningWithNoListLetsAnyoneOn() throws Exception {
        DoorBoard board = new DoorBoard();
        board.doorsOpened("A1", 5);                      // the 2-argument call: boarding not known

        assertEquals(1, board.waitFor("A1", 5, 0, 100, "r-9"));
        assertEquals(1, board.waitFor("A1", 5, 0, 100));          // the old call (any opening) still works
    }

    @Test
    void otherCarsFloorsAndEarlierOpeningsDoNotCount() throws Exception {
        DoorBoard board = new DoorBoard();
        board.doorsOpened("B1", 1, List.of("r-1"));      // another car
        board.doorsOpened("A1", 2, List.of("r-1"));      // another floor
        board.doorsOpened("A1", 1, List.of("r-1"));      // opening 2: the right one

        assertEquals(-1, board.waitFor("A1", 1, 3, 50, "r-1"));   // watching from after it: never happens
        assertEquals(3, board.waitFor("A1", 1, 0, 50, "r-1"));
    }

    @Test
    void anOpeningThatArrivesLaterWakesTheWaiter() throws Exception {
        DoorBoard board = new DoorBoard();
        int from = board.count();
        Thread opener = new Thread(() -> {
            try { Thread.sleep(150); } catch (InterruptedException e) { return; }
            board.doorsOpened("A1", 1, List.of("r-3"));
        });
        opener.start();

        assertEquals(1, board.waitFor("A1", 1, from, 5_000, "r-3"));
        opener.join();
    }
}
