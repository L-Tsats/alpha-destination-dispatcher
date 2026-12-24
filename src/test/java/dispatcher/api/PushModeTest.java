package dispatcher.api;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;

/**
 * Our central with an elevator of the group's kind: it serves HTTP, takes POST /assignments, orders its own stops,
 * and tells the central what happened with POST /events. Here a stand-in plays that elevator.
 */
class PushModeTest {

    @Test
    void assignmentsArePushedAndTheEventsDriveTheBrain() throws Exception {
        List<String> assignments = new CopyOnWriteArrayList<>();
        List<String> resets = new CopyOnWriteArrayList<>();
        HttpServer elevatorA = HttpServer.create(new InetSocketAddress(0), 0);
        elevatorA.createContext("/assignments", ex -> {
            assignments.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(202, -1);
            ex.close();
        });
        elevatorA.createContext("/reset", ex -> {
            resets.add("reset");
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        elevatorA.start();

        BrainServer central = new BrainServer(0, 10, 1);
        central.setLoadModel(dispatcher.dispatch.eval.LoadModel.requests(12));
        central.setPush("localhost", elevatorA.getAddress().getPort());
        central.start();
        String base = "http://localhost:" + central.port();
        try {
            // a request: the central answers at once, and the pair goes to elevator A in the contract's format
            JsonObject answer = json(post(base + "/requests", "{\"startFloor\": 0, \"destinationFloor\": 4}"));
            assertEquals("A", answer.get("elevator").getAsString());
            waitFor(() -> assignments.size() == 1);
            JsonObject pair = JsonParser.parseString(assignments.get(0)).getAsJsonObject();
            assertEquals("A", pair.get("elevator").getAsString());
            assertEquals("1", pair.get("requestId").getAsString());
            assertEquals(0, pair.get("originFloor").getAsInt());
            assertEquals(4, pair.get("destinationFloor").getAsInt());

            assertEquals(1, passengersOnA(base));   // the seat is held

            // the elevator reports: the brain learns from it, and the seat is freed at the drop-off
            post(base + "/events", "{\"elevator\":\"A\",\"event\":\"PICKED_UP\",\"requestId\":\"1\",\"floor\":0,\"timeMs\":1}");
            assertEquals(1, passengersOnA(base));
            post(base + "/events", "{\"elevator\":\"A\",\"event\":\"DROPPED_OFF\",\"requestId\":\"1\",\"floor\":4,\"timeMs\":2}");
            assertEquals(0, passengersOnA(base));
            JsonObject a = JsonParser.parseString(get(base + "/elevators")).getAsJsonArray().get(0).getAsJsonObject();
            assertEquals(4, a.get("floor").getAsInt());              // where the elevator said it is
            assertEquals("IDLE", a.get("status").getAsString());
            assertTrue(central.results().getDeliveryWaits().containsKey("r-00001"), "the journey was counted");

            // a reset is passed on to the elevator
            post(base + "/reset", "{}");
            assertEquals(1, resets.size());
        } finally {
            central.stop();
            elevatorA.stop(0);
        }
    }

    private static int passengersOnA(String base) throws Exception {
        return JsonParser.parseString(get(base + "/elevators")).getAsJsonArray().get(0).getAsJsonObject()
                .get("passengers").getAsInt();
    }

    private static void waitFor(java.util.function.BooleanSupplier done) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!done.getAsBoolean() && System.currentTimeMillis() < deadline) Thread.sleep(10);
    }

    private static JsonObject json(String body) {
        return JsonParser.parseString(body).getAsJsonObject();
    }

    private static String get(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).GET().build();
        return HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString()).body();
    }

    private static String post(String url, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString()).body();
    }
}
