package dispatcher.api;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dispatcher.api.dto.ElevatorEvent;
import dispatcher.api.dto.NewRequest;
import dispatcher.api.dto.NextDestinationResponse;
import dispatcher.api.dto.RequestStatus;
import dispatcher.building.Building;
import dispatcher.dispatch.brain.BrainCore;
import dispatcher.dispatch.eval.LoadModel;
import dispatcher.dispatch.eval.PlanEvaluation;
import dispatcher.dispatch.eval.Request;

/**
 * One central (one brain). Users talk to it with the group's REST contract (paths and ports in Endpoints):
 *   POST /requests {startFloor, destinationFloor}   -> {requestId, status, elevator}
 *   GET  /requests/{id}, GET /requests, GET /config, GET /elevators
 *   POST /events (from elevators), POST /reset (from the evaluation)
 * Our elevators ask it where to go next with GET /elevators/{id}/next-destination (long polling).
 * Floors on the wire count from 0; inside the brain from 1 (see Endpoints.toWire / fromWire).
 * A building with several sectors has one of these per sector: its floors are then the sector's own.
 */
public class BrainServer {
    private static final int RECENT_EVENTS = 1000;

    private final HttpServer server;
    private final ExecutorService executor;
    private final Gson gson = new GsonBuilder().serializeNulls().create();   // the contract shows "elevator": null
    private final long startNanos = System.nanoTime();
    private long pollTimeoutMs = 25_000;
    private final int nFloors;
    private final int nCars;
    private final int firstCar;
    private PrintWriter eventLog = null;   // null = no log

    // Everything below is guarded by `lock` (the brain itself is replaced by a reset, so it can't be the lock)
    private final Object lock = new Object();
    private BrainCore brain;
    private boolean directional = false;
    private LoadModel loadModel = null;            // null: the brain's own default
    private Set<Integer> lobbyFloors = null;       // null: none
    private final Map<String, RequestStatus> requests = new LinkedHashMap<>();   // public id -> state
    private final Set<String> resetPending = new HashSet<>();      // cars that haven't been told about a reset yet
    private final Deque<ElevatorEvent> recentEvents = new ArrayDeque<>();
    private AssignmentSender push = null;          // null: our own elevators pull; otherwise push mode (see setPush)

    public BrainServer(int port, int nFloors, int nCars) throws IOException {
        this(port, nFloors, nCars, 0);
    }

    // firstCar: how many cars of the building come before this server's, so its cars are named after them
    // (one server per sector: 0 gives A, B, ...; 4 gives E, F, ...)
    public BrainServer(int port, int nFloors, int nCars, int firstCar) throws IOException {
        this.nFloors = nFloors;
        this.nCars = nCars;
        this.firstCar = firstCar;
        brain = newBrain();
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext(Endpoints.REQUESTS, this::handleRequests);
        server.createContext(Endpoints.CONFIG, this::handleConfig);
        server.createContext(Endpoints.RESET, this::handleReset);
        server.createContext(Endpoints.EVENTS, this::handleEvents);
        server.createContext(Endpoints.ELEVATORS, this::handleElevator);

        // One thread per open request, so a waiting elevator never blocks a keypad request.
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
    }

    // A fresh brain with the settings chosen so far
    private BrainCore newBrain() {
        BrainCore b = new BrainCore(nFloors, nCars, firstCar);
        b.setDirectionalSearch(directional);
        if (loadModel != null) b.setLoadModel(loadModel);
        if (lobbyFloors != null) b.setLobbyFloors(lobbyFloors);
        return b;
    }

    private String carName(int i) {
        return String.valueOf((char) ('A' + firstCar + i));
    }

    public void start() { server.start(); }

    public void stop() {
        server.stop(0);
        executor.shutdownNow();
        synchronized (lock) {
            if (eventLog != null) eventLog.close();
        }
    }

    public int port()   { return server.getAddress().getPort(); }

    // Seconds since the server started: the brain's clock in real-time mode
    private double now() {
        return (System.nanoTime() - startNanos) / 1e9;
    }

    // ---------- settings and results (used by app/Main) ----------

    // true: plan each elevator's stops with DirectionalSearch (LOOK-like); false: tree search
    public void setDirectionalSearch(boolean directional) {
        synchronized (lock) {
            this.directional = directional;
            brain.setDirectionalSearch(directional);
        }
    }

    // Write every request and every handed-out destination as one JSON line to this file
    public void setEventLog(Path file) throws IOException {
        synchronized (lock) {
            eventLog = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8));
        }
    }

    // A copy of the brain's waits and journeys so far (safe to read while elevators run)
    public PlanEvaluation results() {
        synchronized (lock) {
            PlanEvaluation r = brain.result();
            return new PlanEvaluation(new HashMap<>(r.getPickupWaits()), new HashMap<>(r.getDeliveryWaits()));
        }
    }

    // True when every elevator has nothing left to do. An elevator only counts as idle after it
    // finished its last stop (doors closed) and asked again with an empty route.
    // Use it once no more requests can arrive: then "all idle" means everyone has been served.
    public boolean allIdle() {
        synchronized (lock) {
            for (int i = 0; i < nCars; i++) {
                if (!brain.getCar(carName(i)).isIdle()) return false;
            }
            return true;
        }
    }

    public void setPollTimeoutMs(long ms) { this.pollTimeoutMs = ms; }

    // The capacity rule every plan respects (default: LoadModel.DEFAULT, 3 parties). Set it before the first request.
    public void setLoadModel(LoadModel loadModel) {
        synchronized (lock) {
            this.loadModel = loadModel;
            brain.setLoadModel(loadModel);
        }
    }

    // Floors with a booked queue, in this brain's own floor numbers (see Capacity.boardersAt). Default: none.
    public void setLobbyFloors(Set<Integer> lobbyFloors) {
        synchronized (lock) {
            this.lobbyFloors = Set.copyOf(lobbyFloors);
            brain.setLobbyFloors(lobbyFloors);
        }
    }

    // Push mode, for elevators that serve HTTP themselves and order their own stops (the group's elevator-control):
    // every new request is POSTed to its car as /assignments (car A on portOfA, B on portOfA + 1, ...), the cars'
    // events tell the brain where they are and who got in and out, and a reset is passed on to them.
    // Call before start().
    public void setPush(String elevatorHost, int portOfA) {
        synchronized (lock) {
            push = new AssignmentSender(elevatorHost, portOfA, this::assignmentFailed);
        }
    }

    // A car never took its assignment: the brain forgets the request, so the car's seat isn't held for ever
    private void assignmentFailed(AssignmentSender.Assignment a) {
        synchronized (lock) {
            RequestStatus known = requests.get(a.requestId());
            if (known == null || !a.elevator().equals(known.elevator())) return;   // gone since (a reset)
            brain.abandon(a.elevator(), brainId(a.requestId()), now());
        }
    }

    // The last events elevators reported to this central (newest last), for tests and tools
    public List<ElevatorEvent> recentEvents() {
        synchronized (lock) {
            return new ArrayList<>(recentEvents);
        }
    }

    // ---------- HTTP handlers ----------

    // /requests (POST: a new request, GET: all of them) and /requests/{id} (GET: one)
    private void handleRequests(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();

        if (path.equals(Endpoints.REQUESTS)) {
            if (method.equals("POST")) {
                newRequest(exchange);
            } else if (method.equals("GET")) {
                List<RequestStatus> all;
                synchronized (lock) {
                    all = new ArrayList<>(requests.values());
                }
                sendJson(exchange, 200, gson.toJson(all));
            } else {
                sendJson(exchange, 405, "{\"error\":\"POST or GET only\"}");
            }
            return;
        }

        String id = Endpoints.requestIdOf(path);
        if (id == null) {
            notFound(exchange);
        } else if (!method.equals("GET")) {
            sendJson(exchange, 405, "{\"error\":\"GET only\"}");
        } else {
            RequestStatus status;
            synchronized (lock) {
                status = requests.get(id);
            }
            if (status == null) notFound(exchange);   // an id nobody got, a text, a huge number: all 404
            else sendJson(exchange, 200, gson.toJson(status));
        }
    }

    private void newRequest(HttpExchange exchange) throws IOException {
        NewRequest req;
        try {
            req = gson.fromJson(readBody(exchange), NewRequest.class);
        } catch (JsonParseException e) {
            sendJson(exchange, 400, error("body is not valid JSON"));
            return;
        }
        String problem = validate(req);
        if (problem != null) {
            sendJson(exchange, 400, error(problem));
            return;
        }
        int from = Endpoints.fromWire(req.startFloor());
        int to = Endpoints.fromWire(req.destinationFloor());

        RequestStatus status;
        synchronized (lock) {
            double t = now();
            BrainCore.Ack ack = brain.submit(from, to, t, null);
            status = new RequestStatus(publicId(ack.requestId()), RequestStatus.ASSIGNED, ack.elevatorId());
            requests.put(status.requestId(), status);
            if (push != null) {
                push.send(new AssignmentSender.Assignment(ack.elevatorId(), status.requestId(),
                        req.startFloor(), req.destinationFloor()));
            }
            logEvent(t, "request", Map.of("requestId", status.requestId(), "from", from, "to", to,
                    "elevator", ack.elevatorId()));
            lock.notifyAll();
        }
        sendJson(exchange, 200, gson.toJson(status));
    }

    // GET /config: the building this central serves, and the course's limits
    private void handleConfig(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestURI().getPath().equals(Endpoints.CONFIG)) {
            notFound(exchange);
            return;
        }
        if (!exchange.getRequestMethod().equals("GET")) {
            sendJson(exchange, 405, "{\"error\":\"GET only\"}");
            return;
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("floors", nFloors);
        config.put("elevators", nCars);
        config.put("minFloors", Building.MIN_FLOORS);
        config.put("maxFloors", Building.MAX_FLOORS);
        config.put("minElevators", Building.MIN_CARS);
        config.put("maxElevators", Building.MAX_CARS);
        sendJson(exchange, 200, gson.toJson(config));
    }

    // POST /reset: everything from the start, so the next scenario begins clean (contract section 7).
    // Requests are forgotten and numbered from 1 again; the brain starts afresh with every car idle on the ground
    // floor. Our elevators learn about it at their next call (the answer carries "reset"), because they pull.
    private void handleReset(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestURI().getPath().equals(Endpoints.RESET)) {
            notFound(exchange);
            return;
        }
        if (!exchange.getRequestMethod().equals("POST")) {
            sendJson(exchange, 405, "{\"error\":\"POST only\"}");
            return;
        }
        // push mode: the elevators are told first, as the contract says, so they forget the old ids
        List<String> notReset = List.of();
        AssignmentSender pusher;
        synchronized (lock) {
            pusher = push;
        }
        if (pusher != null) {
            pusher.clear();
            List<String> cars = new ArrayList<>();
            for (int i = 0; i < nCars; i++) cars.add(carName(i));
            notReset = pusher.resetElevators(cars);
        }
        synchronized (lock) {
            brain = newBrain();
            requests.clear();
            recentEvents.clear();
            resetPending.clear();
            if (pusher == null) {
                for (int i = 0; i < nCars; i++) resetPending.add(carName(i));
            }
            logEvent(now(), "reset", Map.of());
            lock.notifyAll();   // cars waiting for work hear about it at once
        }
        if (notReset.isEmpty()) {
            sendJson(exchange, 200, "{\"status\":\"RESET_SUCCESS\"}");
        } else {   // the central starts over anyway; the contract wants the failures named
            sendJson(exchange, 503, error("Elevators not reset: " + String.join(", ", notReset)));
        }
    }

    // POST /events from an elevator (contract section 6). Our brain plans by its own model and doesn't need them;
    // they are checked as the contract says, and kept so tools can look at them.
    private void handleEvents(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestURI().getPath().equals(Endpoints.EVENTS)) {
            notFound(exchange);
            return;
        }
        if (!exchange.getRequestMethod().equals("POST")) {
            sendJson(exchange, 405, "{\"error\":\"POST only\"}");
            return;
        }
        JsonObject body;
        try {
            JsonElement parsed = JsonParser.parseString(readBody(exchange));
            if (!parsed.isJsonObject()) throw new JsonParseException("not an object");
            body = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            sendJson(exchange, 400, error("body is not valid JSON"));
            return;
        }
        String elevator = text(body, "elevator");
        String event = text(body, "event");
        String requestId = text(body, "requestId");
        Integer floor = whole(body, "floor");
        Long timeMs = wholeLong(body, "timeMs");

        synchronized (lock) {
            String problem = checkEvent(elevator, event, requestId, floor);
            if (problem != null) {
                sendJson(exchange, 400, error(problem));
                return;
            }
            ElevatorEvent e = new ElevatorEvent(elevator, event, requestId, floor, timeMs == null ? 0 : timeMs);
            recentEvents.addLast(e);
            if (recentEvents.size() > RECENT_EVENTS) recentEvents.removeFirst();
            if (push != null) {   // push mode: the events are the brain's only news about the car
                brain.reported(elevator, requestId == null ? null : brainId(requestId),
                        ElevatorEvent.PICKED_UP.equals(event), Endpoints.fromWire(floor), now());
            }
        }
        exchange.sendResponseHeaders(200, -1);   // "200 with an empty body"
        exchange.close();
    }

    // Contract section 6: why an event is refused, or null. Call while holding the lock.
    private String checkEvent(String elevator, String event, String requestId, Integer floor) {
        if (elevator == null || !brain.hasElevator(elevator)) return "Unknown elevator.";
        boolean pickedUp = ElevatorEvent.PICKED_UP.equals(event);
        boolean droppedOff = ElevatorEvent.DROPPED_OFF.equals(event);
        if (!pickedUp && !droppedOff && !ElevatorEvent.IDLE.equals(event)) return "Unknown event.";
        if (floor == null || floor < 0 || floor >= nFloors) return "floor is missing or does not exist.";
        if (!pickedUp && !droppedOff) return null;   // IDLE needs no request
        if (requestId == null) return "requestId is missing.";
        RequestStatus known = requests.get(requestId);
        if (known == null) return "Unknown request.";
        if (!elevator.equals(known.elevator())) {
            return "Request " + requestId + " is not assigned to elevator " + elevator + ".";
        }
        return null;
    }

    // /elevators (GET: what the central knows about every car) and /elevators/{id}/next-destination (ours)
    private void handleElevator(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equals("GET")) {
            sendJson(exchange, 405, "{\"error\":\"GET only\"}");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        if (path.equals(Endpoints.ELEVATORS)) {
            sendJson(exchange, 200, gson.toJson(elevatorList()));
            return;
        }
        nextDestination(exchange, Endpoints.elevatorOfNextDestination(path));
    }

    // Contract section 7: floor is the floor the central last sent the car to (a prediction, not a measurement),
    // passengers are the parties booked on the car and not delivered yet
    private List<Map<String, Object>> elevatorList() {
        List<Map<String, Object>> list = new ArrayList<>();
        synchronized (lock) {
            int capacity = brain.requestCap();
            for (BrainCore.CarSummary c : brain.carSummaries()) {
                String direction = "IDLE";
                if (!c.idle() && c.nextFloor() != null && c.nextFloor() != c.floor()) {
                    direction = c.nextFloor() > c.floor() ? "UP" : "DOWN";
                }
                Map<String, Object> car = new LinkedHashMap<>();
                car.put("id", c.id());
                car.put("floor", Endpoints.toWire(c.floor()));
                car.put("direction", direction);
                car.put("status", c.idle() ? "IDLE" : "MOVING");
                car.put("passengers", c.booked());
                car.put("capacity", capacity);
                car.put("free", Math.max(0, capacity - c.booked()));
                list.add(car);
            }
        }
        return list;
    }

    private void nextDestination(HttpExchange exchange, String elevatorId) throws IOException {
        if (elevatorId == null) {
            notFound(exchange);
            return;
        }
        synchronized (lock) {
            if (!brain.hasElevator(elevatorId)) {
                notFound(exchange);
                return;
            }
        }

        // The car's weight as its doors closed (optional), and the overload peak (only after an overload)
        Double loadKg, peakKg;
        long wait = pollTimeoutMs;   // how long this call may be held when there is nothing to do
        try {
            Map<String, String> query = queryOf(exchange);
            loadKg = number(query.get("loadKg"));
            peakKg = number(query.get("peakKg"));
            Double waitMs = number(query.get("waitMs"));   // optional: a shorter wait (0: answer at once)
            if (waitMs != null) {
                if (waitMs < 0) throw new NumberFormatException("negative wait");
                wait = Math.min(pollTimeoutMs, waitMs.longValue());
            }
        } catch (NumberFormatException e) {
            sendJson(exchange, 400, error("loadKg, peakKg and waitMs must be numbers (waitMs not negative)"));
            return;
        }
        if ((loadKg != null && loadKg < 0) || (peakKg != null && (loadKg == null || peakKg < loadKg))) {
            sendJson(exchange, 400, error("need loadKg >= 0, and peakKg only with loadKg and not below it"));
            return;
        }

        // Long polling: if there is no stop yet, hold the request open until a keypad
        // request wakes us (notifyAll in newRequest) or the timeout passes.
        boolean resetNow = false;
        Integer nextFloor = null;
        List<String> boarding = null;    // who the brain lets on at that stop (public ids)
        List<String> alighting = null;   // who gets off there
        synchronized (lock) {
            long deadline = System.currentTimeMillis() + wait;
            if (resetPending.remove(elevatorId)) {
                resetNow = true;   // the central was reset since this car last called: tell it first
            } else {
                if (loadKg != null) {
                    Map<String, Object> fields = new LinkedHashMap<>();
                    fields.put("elevator", elevatorId);
                    fields.put("loadKg", loadKg);
                    if (peakKg != null) fields.put("peakKg", peakKg);
                    logEvent(now(), "reading", fields);
                }
                // the reading is given once; the calls while waiting carry none
                nextFloor = brain.nextDestination(elevatorId, now(), loadKg, peakKg);
                while (nextFloor == null) {
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) break;                 // timed out: answer 204, the elevator asks again
                    try {
                        lock.wait(left);                  // releases the lock while sleeping
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    if (resetPending.remove(elevatorId)) {   // a reset while this car waited
                        resetNow = true;
                        break;
                    }
                    nextFloor = brain.nextDestination(elevatorId, now());
                }
                if (nextFloor != null && !resetNow) {
                    boarding = new ArrayList<>();
                    alighting = new ArrayList<>();
                    for (Request r : brain.lastStop(elevatorId).getBoarding()) boarding.add(publicId(r.getRequestId()));
                    for (Request r : brain.lastStop(elevatorId).getAlighting()) alighting.add(publicId(r.getRequestId()));
                    logEvent(now(), "next-destination", Map.of("elevator", elevatorId, "floor", nextFloor,
                            "boarding", boarding, "alighting", alighting));
                }
            }
        }

        if (resetNow) {
            sendJson(exchange, 200, gson.toJson(NextDestinationResponse.resetOrder()));
        } else if (nextFloor == null) {
            try (exchange) {
                exchange.sendResponseHeaders(204, -1);
            }
        } else {
            sendJson(exchange, 200, gson.toJson(new NextDestinationResponse(
                    Endpoints.toWire(nextFloor), boarding, alighting, false)));
        }
    }

    // Returns what is wrong with a request (in the contract's words), or null if the brain can accept it.
    // Floors are the wire's: 0 .. nFloors-1.
    private String validate(NewRequest req) {
        if (req == null) return "empty request";
        if (req.startFloor() == null) return "startFloor is missing.";
        if (req.destinationFloor() == null) return "destinationFloor is missing.";
        int from = req.startFloor();
        int to = req.destinationFloor();
        if (from < 0 || from >= nFloors) return "Floor " + from + " does not exist.";
        if (to < 0 || to >= nFloors)     return "Floor " + to + " does not exist.";
        if (from == to)                  return "Start and destination floors must be different.";
        return null;
    }

    // --- plumbing ---

    // The brain numbers its requests "r-00012"; the world sees plain "12" (the contract: a text, never parsed)
    private static String publicId(String brainId) {
        int dash = brainId.lastIndexOf('-');
        String digits = dash < 0 ? brainId : brainId.substring(dash + 1);
        try {
            return String.valueOf(Long.parseLong(digits));
        } catch (NumberFormatException e) {
            return brainId;
        }
    }

    // The other way: "12" -> "r-00012" (the brain's own id); anything that isn't a number stays as it is
    private static String brainId(String publicId) {
        try {
            return String.format("r-%05d", Long.parseLong(publicId));
        } catch (NumberFormatException e) {
            return publicId;
        }
    }

    // A text field of a JSON object, or null if it is missing, null or not a text
    private static String text(JsonObject o, String name) {
        JsonElement e = o.get(name);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) return null;
        return e.getAsString();
    }

    // A whole-number field, or null if it is missing or not a whole number (or too big for an int)
    private static Integer whole(JsonObject o, String name) {
        Long value = wholeLong(o, name);
        return (value == null || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) ? null : value.intValue();
    }

    // The same for milliseconds since 1970, which need a long
    private static Long wholeLong(JsonObject o, String name) {
        JsonElement e = o.get(name);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return null;
        try {
            return e.getAsBigDecimal().longValueExact();
        } catch (ArithmeticException ex) {
            return null;
        }
    }

    private String error(String message) {
        return gson.toJson(Map.of("error", message));
    }

    private void notFound(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.sendResponseHeaders(404, -1);
        }
    }

    // "loadKg=412.5&peakKg=700" -> {loadKg=412.5, peakKg=700}; no query -> empty
    private static Map<String, String> queryOf(HttpExchange exchange) {
        Map<String, String> out = new HashMap<>();
        String q = exchange.getRequestURI().getQuery();
        if (q == null || q.isEmpty()) return out;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) out.put(pair.substring(0, eq), pair.substring(eq + 1));
        }
        return out;
    }

    // null stays null; anything else must be a finite number
    private static Double number(String s) {
        if (s == null) return null;
        double v = Double.parseDouble(s);
        if (!Double.isFinite(v)) throw new NumberFormatException("not finite: " + s);
        return v;
    }

    // Call only while holding the lock (keeps lines in order)
    private void logEvent(double t, String type, Map<String, Object> fields) {
        if (eventLog == null) return;
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("t", Math.round(t * 1000) / 1000.0);
        line.put("type", type);
        line.putAll(fields);
        eventLog.println(gson.toJson(line));
        eventLog.flush();
    }

    private String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
