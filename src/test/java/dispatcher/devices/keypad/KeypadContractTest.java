package dispatcher.devices.keypad;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Our keypad against a stand-in for ANOTHER team's central, which follows the group's REST contract. */
class KeypadContractTest {
    private static final String WAITING = "{\"requestId\": \"7\", \"status\": \"WAITING\", \"elevator\": null}";
    private static final String ASSIGNED_C = "{\"requestId\": \"7\", \"status\": \"ASSIGNED\", \"elevator\": \"C\"}";

    private HttpServer stub;
    private final AtomicInteger asked = new AtomicInteger();           // GET /requests/7 calls
    private final AtomicReference<String> posted = new AtomicReference<>();
    private volatile int assignedAfter = 3;                            // the GET number that finally says ASSIGNED
    private volatile boolean forgetsTheRequest = false;                // GET /requests/7 -> 404

    @BeforeEach
    void startStub() throws IOException {
        stub = HttpServer.create(new InetSocketAddress(0), 0);
        stub.createContext("/requests", ex -> {
            if (ex.getRequestMethod().equals("POST")) {
                posted.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                reply(ex, 200, WAITING);                               // every elevator is full: queued
            } else if (forgetsTheRequest) {
                ex.sendResponseHeaders(404, -1);
                ex.close();
            } else {
                reply(ex, 200, asked.incrementAndGet() >= assignedAfter ? ASSIGNED_C : WAITING);
            }
        });
        stub.start();
    }

    @AfterEach
    void stopStub() {
        stub.stop(0);
    }

    private Keypad keypadOnFloor1() {
        String url = "http://localhost:" + stub.getAddress().getPort();
        Keypad keypad = new Keypad(1, List.of(new Keypad.Group(1, 10, url)));
        keypad.setWaitPolling(20, 5_000);
        return keypad;
    }

    @Test
    void thePressGoesOutInTheContractsFormatWithFloorsFromZero() {
        Keypad keypad = keypadOnFloor1();
        keypad.press(5);

        // floor 1 is the ground floor = 0 on the wire; floor 5 is 4
        String body = posted.get().replace(" ", "");
        assertTrue(body.contains("\"startFloor\":0"), body);
        assertTrue(body.contains("\"destinationFloor\":4"), body);
    }

    @Test
    void aQueuedRequestIsAskedAboutUntilAnElevatorIsNamed() {
        Keypad keypad = keypadOnFloor1();
        keypad.press(5);

        assertEquals("Submitted! Await elevator: C", keypad.getScreen());
        assertEquals("C", keypad.getLastElevatorId());
        assertEquals("7", keypad.getLastRequestId());
        assertEquals(3, asked.get());                   // two answers of WAITING, then ASSIGNED
    }

    @Test
    void aRequestTheCentralForgotIsReportedNotWaitedOnForever() {
        forgetsTheRequest = true;
        Keypad keypad = keypadOnFloor1();
        keypad.press(5);

        assertEquals("Request lost: please press again", keypad.getScreen());
        assertNull(keypad.getLastElevatorId());
    }

    @Test
    void theKeypadGivesUpWhenNoElevatorEverFrees() {
        assignedAfter = Integer.MAX_VALUE;              // always WAITING
        Keypad keypad = keypadOnFloor1();
        keypad.setWaitPolling(10, 150);
        keypad.press(5);

        assertEquals("Request lost: please press again", keypad.getScreen());
        assertNull(keypad.getLastElevatorId());
        assertTrue(asked.get() >= 2, "it did ask more than once");
    }

    private static void reply(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (var out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
