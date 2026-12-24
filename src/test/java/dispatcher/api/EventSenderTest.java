package dispatcher.api;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import dispatcher.api.dto.ElevatorEvent;

/** The elevator's events go out as the contract says: in order, retried on 5xx, never on 4xx. */
class EventSenderTest {
    private static final long[] QUICK = {20, 20, 20};   // the real delays are 0.5, 1 and 2 s

    private HttpServer stub;
    private String url;
    private final List<String> received = new CopyOnWriteArrayList<>();   // bodies that were accepted
    private final AtomicInteger calls = new AtomicInteger();
    private volatile int failFirst = 0;       // answer 503 to this many first calls
    private volatile int refuseWith = 0;      // if not 0: answer this status (e.g. 400) to everything

    @BeforeEach
    void startStub() throws IOException {
        stub = HttpServer.create(new InetSocketAddress(0), 0);
        stub.createContext("/events", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int n = calls.incrementAndGet();
            int status;
            if (refuseWith != 0) status = refuseWith;
            else if (n <= failFirst) status = 503;
            else {
                received.add(body);
                status = 200;
            }
            ex.sendResponseHeaders(status, -1);
            ex.close();
        });
        stub.start();
        url = "http://localhost:" + stub.getAddress().getPort();
    }

    @AfterEach
    void stopStub() {
        stub.stop(0);
    }

    private static ElevatorEvent event(String type, String id, int floor) {
        return new ElevatorEvent("A", type, id, floor, 1733140000000L + floor);
    }

    private void waitUntil(java.util.function.BooleanSupplier done) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!done.getAsBoolean() && System.currentTimeMillis() < deadline) Thread.sleep(10);
    }

    @Test
    void eventsArriveInOrderInTheContractsJson() throws Exception {
        EventSender sender = new EventSender(url, QUICK).start();
        sender.send(event(ElevatorEvent.PICKED_UP, "1", 0));
        sender.send(event(ElevatorEvent.DROPPED_OFF, "1", 4));
        sender.send(event(ElevatorEvent.IDLE, null, 4));
        waitUntil(() -> received.size() == 3);

        assertEquals(3, received.size());
        assertTrue(received.get(0).contains("\"event\":\"PICKED_UP\""), received.get(0));
        assertTrue(received.get(0).contains("\"requestId\":\"1\""));
        assertTrue(received.get(1).contains("\"event\":\"DROPPED_OFF\""));
        assertTrue(received.get(2).contains("\"event\":\"IDLE\""));
        assertTrue(received.get(2).contains("\"requestId\":null"), "an IDLE event shows requestId null: " + received.get(2));
        assertTrue(received.get(2).contains("\"timeMs\":1733140000004"));
    }

    @Test
    void anAnswerOf5xxOrNoAnswerIsTriedAgain() throws Exception {
        failFirst = 2;
        EventSender sender = new EventSender(url, QUICK).start();
        sender.send(event(ElevatorEvent.PICKED_UP, "1", 0));
        waitUntil(() -> received.size() == 1);

        assertEquals(1, received.size());
        assertEquals(3, calls.get());          // two refusals, then the one that got through
    }

    @Test
    void anAnswerOf4xxIsNotTriedAgain() throws Exception {
        refuseWith = 400;
        EventSender sender = new EventSender(url, QUICK).start();
        sender.send(event(ElevatorEvent.PICKED_UP, "1", 0));
        Thread.sleep(400);                       // plenty of time for retries, if there were any

        assertEquals(1, calls.get());
        assertEquals(0, received.size());
    }

    @Test
    void aDeadDestinationIsGivenUpOnAndTheNextEventStillGoes() throws Exception {
        failFirst = 4;                           // the first event: 1 try + 3 more, all refused
        EventSender sender = new EventSender(url, QUICK).start();
        sender.send(event(ElevatorEvent.PICKED_UP, "1", 0));
        waitUntil(() -> calls.get() >= 4);
        Thread.sleep(100);
        assertEquals(4, calls.get());            // it gave up after 1 + 3 tries
        assertEquals(0, received.size());

        sender.send(event(ElevatorEvent.DROPPED_OFF, "1", 4));
        waitUntil(() -> received.size() == 1);
        assertEquals(1, received.size());
        assertTrue(received.get(0).contains("DROPPED_OFF"));
    }

    @Test
    void noMoreThanAThousandWaitAndAResetThrowsThemAway() {
        EventSender notStarted = new EventSender(url, QUICK);   // no thread: nothing leaves the queue
        for (int i = 0; i < EventSender.MAX_WAITING + 5; i++) notStarted.send(event(ElevatorEvent.IDLE, null, 0));
        assertEquals(EventSender.MAX_WAITING, notStarted.pending());   // the oldest were dropped

        notStarted.clear();
        assertEquals(0, notStarted.pending());
    }
}
