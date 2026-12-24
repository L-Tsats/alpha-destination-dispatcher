package dispatcher.api;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import dispatcher.api.dto.NextDestinationResponse;
import dispatcher.api.dto.PassengerRequest;

class BrainServerTest {

    @Test
    void postedRequestsAreAssignedToCars() throws Exception {
        BrainServer server = new BrainServer(0, 40, 2);   // port 0: any free port
        server.start();
        try {
            BrainApiClient client = new BrainApiClient("http://localhost:" + server.port());

            assertEquals("A", client.submitRequest(new PassengerRequest(3, 9)).elevatorID());
            // car A now holds 3 -> 9, so 5 -> 7 is cheaper on the empty car B
            assertEquals("B", client.submitRequest(new PassengerRequest(5, 7)).elevatorID());
        } finally {
            server.stop();
        }
    }

    @Test
    void elevatorsPullTheirNextDestination() throws Exception {
        BrainServer server = new BrainServer(0, 40, 2);
        server.setPollTimeoutMs(200);   // B has nothing: short wait, then 204
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            BrainApiClient client = new BrainApiClient(base);
            client.submitRequest(new PassengerRequest(3, 9));   // goes to A

            assertEquals(3, client.getNextDest("A").nextFloor());   // A's first stop is the pickup at 3
            assertEquals(204, get(base + Endpoints.nextDestination("B")).status());   // B has nothing
            assertEquals(404, get(base + Endpoints.nextDestination("Z")).status());   // no such elevator
            assertEquals(404, get(base + "/elevators/A/something-else").status());
        } finally {
            server.stop();
        }
    }

    @Test
    void waitingElevatorIsWokenByANewRequest() throws Exception {
        BrainServer server = new BrainServer(0, 40, 1);
        server.setPollTimeoutMs(10_000);
        server.start();
        try {
            BrainApiClient client = new BrainApiClient("http://localhost:" + server.port());

            // The elevator asks first, with nothing to do, so its request is held open
            CompletableFuture<Integer> pulled = CompletableFuture.supplyAsync(() -> {
                try {
                    return client.getNextDest("A").nextFloor();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            Thread.sleep(300);
            assertFalse(pulled.isDone());                     // still waiting

            long t0 = System.nanoTime();
            client.submitRequest(new PassengerRequest(3, 9));
            int floor = pulled.get(5, TimeUnit.SECONDS);
            double wokeAfterMs = (System.nanoTime() - t0) / 1e6;

            assertEquals(3, floor);
            assertTrue(wokeAfterMs < 2_000, "woke after " + wokeAfterMs + " ms, long before the 10 s timeout");
        } finally {
            server.stop();
        }
    }

    @Test
    void longPollTimesOutWith204WhenNothingArrives() throws Exception {
        BrainServer server = new BrainServer(0, 40, 1);
        server.setPollTimeoutMs(500);
        server.start();
        try {
            long t0 = System.nanoTime();
            int status = get("http://localhost:" + server.port() + Endpoints.nextDestination("A")).status();
            double tookMs = (System.nanoTime() - t0) / 1e6;

            assertEquals(204, status);
            assertTrue(tookMs >= 450, "answered after " + tookMs + " ms, should have waited about 500 ms");
        } finally {
            server.stop();
        }
    }

    @Test
    void theStopListsWhoMayBoardThere() throws Exception {
        BrainServer server = new BrainServer(0, 40, 2);
        server.setPollTimeoutMs(200);
        server.start();
        try {
            BrainApiClient client = new BrainApiClient("http://localhost:" + server.port());
            String id = client.submitRequest(new PassengerRequest(3, 9)).requestId();

            NextDestinationResponse pickup = client.getNextDest("A");
            assertEquals(3, pickup.nextFloor());
            assertEquals(List.of(id), pickup.boarding());                // the pickup stop: this request's turn

            NextDestinationResponse dropoff = client.getNextDest("A");
            assertEquals(9, dropoff.nextFloor());
            assertEquals(List.of(), dropoff.boarding());                 // nobody boards at a drop-off
        } finally {
            server.stop();
        }
    }

    @Test
    void theWeightReadingIsOptionalAndChecked() throws Exception {
        BrainServer server = new BrainServer(0, 40, 2);
        server.setPollTimeoutMs(200);
        server.start();
        try {
            String next = "http://localhost:" + server.port() + Endpoints.nextDestination("B");
            BrainApiClient client = new BrainApiClient("http://localhost:" + server.port());
            client.submitRequest(new PassengerRequest(3, 9));            // goes to A; B has nothing

            assertEquals(204, get(next).status());                       // no reading: as before
            assertEquals(204, get(next + "?loadKg=0").status());         // a reading, still nothing to do
            assertEquals(204, get(next + "?loadKg=700.5&peakKg=800").status()); // reading with an overload peak
            assertEquals(400, get(next + "?loadKg=abc").status());       // not a number
            assertEquals(400, get(next + "?loadKg=-5").status());        // negative
            assertEquals(400, get(next + "?peakKg=800").status());       // a peak needs the load
            assertEquals(400, get(next + "?loadKg=500&peakKg=400").status());   // the peak can't be below the load
            assertEquals(400, get(next + "?loadKg=NaN").status());       // must be finite
        } finally {
            server.stop();
        }
    }

    @Test
    void aReadingSentWithTheCallReachesTheBrain() throws Exception {
        BrainServer server = new BrainServer(0, 40, 1);
        server.setPollTimeoutMs(200);
        server.start();
        try {
            BrainApiClient client = new BrainApiClient("http://localhost:" + server.port());
            client.submitRequest(new PassengerRequest(3, 9));
            assertEquals(3, client.getNextDest("A").nextFloor());

            // the client's overload with the reading: the car leaves floor 3 with 80 kg, and gets its next stop
            assertEquals(9, client.getNextDest("A", 80.0, null).nextFloor());
        } finally {
            server.stop();
        }
    }

    // ---------- the group's REST contract ----------

    @Test
    void aRequestIsPostedAndAnsweredInTheContractsFormat() throws Exception {
        BrainServer server = new BrainServer(0, 10, 2);
        server.start();
        try {
            String base = "http://localhost:" + server.port();

            Reply first = post(base + "/requests", "{\"startFloor\": 0, \"destinationFloor\": 2}");
            assertEquals(200, first.status());
            JsonObject a = json(first).getAsJsonObject();
            assertEquals("1", a.get("requestId").getAsString());      // a plain number as text
            assertEquals("ASSIGNED", a.get("status").getAsString());
            assertEquals("A", a.get("elevator").getAsString());       // cars are plain letters

            JsonObject b = json(post(base + "/requests", "{\"startFloor\": 5, \"destinationFloor\": 9}")).getAsJsonObject();
            assertEquals("2", b.get("requestId").getAsString());      // the last floor of a 10-floor building is 9
        } finally {
            server.stop();
        }
    }

    @Test
    void floorsOnTheWireCountFromZero() throws Exception {
        BrainServer server = new BrainServer(0, 10, 1);
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            post(base + "/requests", "{\"startFloor\": 2, \"destinationFloor\": 8}");

            // the brain's own floors are 1 more: the pickup is its floor 3, and on the wire it is 2 again
            JsonObject stop = json(get(base + Endpoints.nextDestination("A"))).getAsJsonObject();
            assertEquals(2, stop.get("nextFloor").getAsInt());
            assertEquals("1", stop.getAsJsonArray("boarding").get(0).getAsString());
            JsonObject drop = json(get(base + Endpoints.nextDestination("A"))).getAsJsonObject();
            assertEquals(8, drop.get("nextFloor").getAsInt());
        } finally {
            server.stop();
        }
    }

    @Test
    void wrongRequestsAreRefusedWithAReason() throws Exception {
        BrainServer server = new BrainServer(0, 10, 2);
        server.start();
        try {
            String url = "http://localhost:" + server.port() + "/requests";
            String[] bad = {
                "{\"destinationFloor\": 2}",                              // no startFloor
                "{\"startFloor\": 0}",                                    // no destinationFloor
                "{\"startFloor\": 3, \"destinationFloor\": 3}",           // the same floor
                "{\"startFloor\": 0, \"destinationFloor\": 10}",          // there is no floor 10 in a 10-floor building
                "{\"startFloor\": -1, \"destinationFloor\": 2}",          // nor a floor below the ground
                "{\"startFloor\": \"zero\", \"destinationFloor\": 2}",    // not a number
                "this is not json",
                ""
            };
            for (String body : bad) {
                Reply r = post(url, body);
                assertEquals(400, r.status(), body);
                assertTrue(json(r).getAsJsonObject().has("error"), "an {\"error\": ...} for " + body);
            }
            assertEquals("Floor 10 does not exist.",
                    json(post(url, bad[3])).getAsJsonObject().get("error").getAsString());
            // nothing was accepted, so nothing is listed
            assertEquals(0, json(get(url)).getAsJsonArray().size());
        } finally {
            server.stop();
        }
    }

    @Test
    void aRequestCanBeAskedAbout() throws Exception {
        BrainServer server = new BrainServer(0, 10, 2);
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            post(base + "/requests", "{\"startFloor\": 0, \"destinationFloor\": 2}");
            post(base + "/requests", "{\"startFloor\": 5, \"destinationFloor\": 1}");

            JsonObject one = json(get(base + "/requests/1")).getAsJsonObject();
            assertEquals("1", one.get("requestId").getAsString());
            assertEquals("ASSIGNED", one.get("status").getAsString());
            assertEquals("A", one.get("elevator").getAsString());

            JsonArray all = json(get(base + "/requests")).getAsJsonArray();
            assertEquals(2, all.size());
            assertEquals("2", all.get(1).getAsJsonObject().get("requestId").getAsString());

            assertEquals(404, get(base + "/requests/99").status());                      // nobody got that id
            assertEquals(404, get(base + "/requests/abc").status());                     // not a number
            assertEquals(404, get(base + "/requests/99999999999999999999999").status()); // far too big
            assertEquals(404, get(base + "/requests/1/extra").status());
        } finally {
            server.stop();
        }
    }

    @Test
    void theConfigDescribesTheBuilding() throws Exception {
        BrainServer server = new BrainServer(0, 12, 3);
        server.start();
        try {
            JsonObject config = json(get("http://localhost:" + server.port() + "/config")).getAsJsonObject();
            assertEquals(12, config.get("floors").getAsInt());
            assertEquals(3, config.get("elevators").getAsInt());
            assertEquals(3, config.get("minFloors").getAsInt());
            assertEquals(200, config.get("maxFloors").getAsInt());
            assertEquals(2, config.get("minElevators").getAsInt());
            assertEquals(20, config.get("maxElevators").getAsInt());
        } finally {
            server.stop();
        }
    }

    @Test
    void theOldPathsAndMethodsAreGone() throws Exception {
        BrainServer server = new BrainServer(0, 10, 1);
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            assertEquals(404, post(base + "/api/requests", "{\"fromFloor\":1,\"toFloor\":2}").status());
            assertEquals(404, get(base + "/api/elevators/A/next-destination").status());
            assertEquals(405, post(base + "/config", "{}").status());
            assertEquals(405, post(base + "/requests/1", "{}").status());
        } finally {
            server.stop();
        }
    }

    @Test
    void theStopAlsoListsWhoGetsOff() throws Exception {
        BrainServer server = new BrainServer(0, 10, 1);
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            post(base + "/requests", "{\"startFloor\": 2, \"destinationFloor\": 8}");

            JsonObject pickup = json(get(base + Endpoints.nextDestination("A"))).getAsJsonObject();
            assertEquals("1", pickup.getAsJsonArray("boarding").get(0).getAsString());
            assertEquals(0, pickup.getAsJsonArray("alighting").size());
            assertFalse(pickup.get("reset").getAsBoolean());

            JsonObject drop = json(get(base + Endpoints.nextDestination("A"))).getAsJsonObject();
            assertEquals(0, drop.getAsJsonArray("boarding").size());
            assertEquals("1", drop.getAsJsonArray("alighting").get(0).getAsString());
        } finally {
            server.stop();
        }
    }

    @Test
    void aResetStartsOverAndTheCarsHearAboutItAtTheirNextCall() throws Exception {
        BrainServer server = new BrainServer(0, 10, 1);
        server.setPollTimeoutMs(300);
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            post(base + "/requests", "{\"startFloor\": 0, \"destinationFloor\": 5}");
            assertEquals(1, json(get(base + "/requests")).getAsJsonArray().size());

            Reply reset = post(base + "/reset", "{}");
            assertEquals(200, reset.status());
            assertEquals("RESET_SUCCESS", json(reset).getAsJsonObject().get("status").getAsString());
            assertEquals(0, json(get(base + "/requests")).getAsJsonArray().size());   // all forgotten
            assertEquals(404, get(base + "/requests/1").status());

            // numbering starts again from 1
            JsonObject again = json(post(base + "/requests", "{\"startFloor\": 3, \"destinationFloor\": 4}")).getAsJsonObject();
            assertEquals("1", again.get("requestId").getAsString());

            // the car is told first, then it gets the new request's stop
            JsonObject first = json(get(base + Endpoints.nextDestination("A"))).getAsJsonObject();
            assertTrue(first.get("reset").getAsBoolean());
            JsonObject second = json(get(base + Endpoints.nextDestination("A"))).getAsJsonObject();
            assertFalse(second.get("reset").getAsBoolean());
            assertEquals(3, second.get("nextFloor").getAsInt());
            assertEquals(405, get(base + "/reset").status());
        } finally {
            server.stop();
        }
    }

    @Test
    void aCarWaitingForWorkIsToldAboutAResetAtOnce() throws Exception {
        BrainServer server = new BrainServer(0, 10, 1);
        server.setPollTimeoutMs(10_000);
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            CompletableFuture<Reply> poll = CompletableFuture.supplyAsync(() -> {
                try {
                    return get(base + Endpoints.nextDestination("A"));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            Thread.sleep(300);
            assertFalse(poll.isDone());                       // held open

            post(base + "/reset", "{}");
            Reply answer = poll.get(3, TimeUnit.SECONDS);     // woken long before the 10 s
            assertTrue(json(answer).getAsJsonObject().get("reset").getAsBoolean());
        } finally {
            server.stop();
        }
    }

    @Test
    void eventsAreCheckedAsTheContractSays() throws Exception {
        BrainServer server = new BrainServer(0, 10, 2);
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            post(base + "/requests", "{\"startFloor\": 0, \"destinationFloor\": 2}");   // request 1 goes to A
            String events = base + "/events";

            Reply ok = post(events, "{\"elevator\":\"A\",\"event\":\"PICKED_UP\",\"requestId\":\"1\",\"floor\":0,\"timeMs\":1733140000123}");
            assertEquals(200, ok.status());
            assertEquals("", ok.body());                                              // 200 with an empty body
            assertEquals(200, post(events, "{\"elevator\":\"A\",\"event\":\"DROPPED_OFF\",\"requestId\":\"1\",\"floor\":2,\"timeMs\":1733140009000}").status());
            assertEquals(200, post(events, "{\"elevator\":\"A\",\"event\":\"IDLE\",\"requestId\":null,\"floor\":2,\"timeMs\":1733140009100}").status());

            var seen = server.recentEvents();
            assertEquals(3, seen.size());
            assertEquals(1733140000123L, seen.get(0).timeMs());                       // a time too big for an int
            assertEquals("DROPPED_OFF", seen.get(1).event());

            assertRefused(events, "{\"elevator\":\"Z\",\"event\":\"IDLE\",\"floor\":0}", "Unknown elevator.");
            assertRefused(events, "{\"elevator\":\"A\",\"event\":\"FLYING\",\"floor\":0}", "Unknown event.");
            assertRefused(events, "{\"elevator\":\"A\",\"event\":\"IDLE\"}", "floor is missing or does not exist.");
            assertRefused(events, "{\"elevator\":\"A\",\"event\":\"IDLE\",\"floor\":10}", "floor is missing or does not exist.");
            assertRefused(events, "{\"elevator\":\"A\",\"event\":\"PICKED_UP\",\"floor\":0}", "requestId is missing.");
            assertRefused(events, "{\"elevator\":\"A\",\"event\":\"PICKED_UP\",\"requestId\":\"99\",\"floor\":0}", "Unknown request.");
            assertRefused(events, "{\"elevator\":\"B\",\"event\":\"PICKED_UP\",\"requestId\":\"1\",\"floor\":0}",
                    "Request 1 is not assigned to elevator B.");
            assertEquals(400, post(events, "this is not json").status());
            assertEquals(405, get(events).status());
            assertEquals(3, server.recentEvents().size());                            // the refused ones were not kept
        } finally {
            server.stop();
        }
    }

    @Test
    void theElevatorListShowsWhatTheCentralBelieves() throws Exception {
        BrainServer server = new BrainServer(0, 10, 2);
        server.start();
        try {
            String base = "http://localhost:" + server.port();
            JsonArray before = json(get(base + "/elevators")).getAsJsonArray();
            assertEquals(2, before.size());
            JsonObject a = before.get(0).getAsJsonObject();
            assertEquals("A", a.get("id").getAsString());
            assertEquals(0, a.get("floor").getAsInt());
            assertEquals("IDLE", a.get("direction").getAsString());
            assertEquals("IDLE", a.get("status").getAsString());
            assertEquals(0, a.get("passengers").getAsInt());
            assertEquals(3, a.get("capacity").getAsInt());                            // our own rule: 3 parties
            assertEquals(3, a.get("free").getAsInt());

            post(base + "/requests", "{\"startFloor\": 2, \"destinationFloor\": 6}");   // goes to A
            JsonArray after = json(get(base + "/elevators")).getAsJsonArray();
            assertEquals(1, after.get(0).getAsJsonObject().get("passengers").getAsInt());
            assertEquals("MOVING", after.get(0).getAsJsonObject().get("status").getAsString());
            assertEquals("IDLE", after.get(1).getAsJsonObject().get("status").getAsString());
        } finally {
            server.stop();
        }
    }

    @Test
    void theCapacityRuleCanBeTheContractsTwelve() throws Exception {
        BrainServer server = new BrainServer(0, 10, 2);
        server.setLoadModel(dispatcher.dispatch.eval.LoadModel.requests(12));
        server.start();
        try {
            JsonObject a = json(get("http://localhost:" + server.port() + "/elevators")).getAsJsonArray().get(0).getAsJsonObject();
            assertEquals(12, a.get("capacity").getAsInt());
            assertEquals(12, a.get("free").getAsInt());
        } finally {
            server.stop();
        }
    }

    @Test
    void aCallCanAskNotToWait() throws Exception {
        BrainServer server = new BrainServer(0, 10, 1);
        server.setPollTimeoutMs(10_000);
        server.start();
        try {
            String next = "http://localhost:" + server.port() + Endpoints.nextDestination("A");
            long t0 = System.nanoTime();
            assertEquals(204, get(next + "?waitMs=0").status());                      // nothing to do: at once
            assertTrue((System.nanoTime() - t0) / 1e6 < 2_000, "answered at once, not after 10 s");
            assertEquals(400, get(next + "?waitMs=-5").status());
            assertEquals(400, get(next + "?waitMs=soon").status());
        } finally {
            server.stop();
        }
    }

    // a refused event: 400 with this reason
    private static void assertRefused(String url, String body, String reason) throws Exception {
        Reply r = post(url, body);
        assertEquals(400, r.status(), body);
        assertEquals(reason, json(r).getAsJsonObject().get("error").getAsString(), body);
    }

    // ---------- plumbing ----------

    private record Reply(int status, String body) { }

    private static Reply get(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).GET().build();
        HttpResponse<String> r = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
        return new Reply(r.statusCode(), r.body());
    }

    private static Reply post(String url, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> r = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
        return new Reply(r.statusCode(), r.body());
    }

    private static JsonElement json(Reply reply) {
        return JsonParser.parseString(reply.body());
    }
}
