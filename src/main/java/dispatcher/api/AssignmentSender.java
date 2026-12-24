package dispatcher.api;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

import com.google.gson.Gson;

/**
 * Push mode: our central sends each assignment to an elevator that serves HTTP itself (the group's contract,
 * section 4: POST /assignments, elevator A on portOfA, B on portOfA + 1, ...). One queue and one thread per car, so a
 * car's assignments arrive in order and a slow car never holds up the others. No answer or 5xx: sent again after
 * 0.5, 1 and 2 s; 4xx, or every try failed: onFailure hears about it (the central then forgets the request).
 */
public class AssignmentSender {
    private static final long[] RETRY_DELAYS_MS = {500, 1000, 2000};

    // {"elevator": "A", "requestId": "1", "originFloor": 0, "destinationFloor": 2} (wire floors, from 0)
    public record Assignment(String elevator, String requestId, int originFloor, int destinationFloor) { }

    private final String host;
    private final int portOfA;
    private final long[] retryDelaysMs;
    private final Consumer<Assignment> onFailure;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final Gson gson = new Gson();
    private final Map<String, BlockingQueue<Assignment>> queues = new ConcurrentHashMap<>();
    private volatile int generation = 0;   // clear() starts a new one: older assignments are not sent any more

    public AssignmentSender(String host, int portOfA, Consumer<Assignment> onFailure) {
        this(host, portOfA, RETRY_DELAYS_MS, onFailure);
    }

    public AssignmentSender(String host, int portOfA, long[] retryDelaysMs, Consumer<Assignment> onFailure) {
        this.host = host;
        this.portOfA = portOfA;
        this.retryDelaysMs = retryDelaysMs.clone();
        this.onFailure = onFailure;
    }

    // The address of car "A", "B", ...: http://host:(portOfA + letter)
    public String baseUrl(String elevator) {
        return "http://" + host + ":" + (portOfA + (elevator.charAt(0) - 'A'));
    }

    // Queues an assignment for its car; never blocks
    public void send(Assignment a) {
        queues.computeIfAbsent(a.elevator(), this::startQueue).add(a);
    }

    // Throws away every assignment not sent yet (a reset)
    public void clear() {
        generation++;
        for (BlockingQueue<Assignment> q : queues.values()) q.clear();
    }

    // POST /reset to each of these cars, once, without retries (contract section 7). Returns those that didn't take it.
    public List<String> resetElevators(List<String> elevators) {
        List<String> notReset = new ArrayList<>();
        for (String e : elevators) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl(e) + Endpoints.RESET))
                        .timeout(Duration.ofSeconds(10))
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build();
                int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status < 200 || status >= 300) notReset.add(e);
            } catch (IOException ex) {
                notReset.add(e);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                notReset.add(e);
            }
        }
        return notReset;
    }

    private BlockingQueue<Assignment> startQueue(String elevator) {
        BlockingQueue<Assignment> queue = new LinkedBlockingQueue<>();
        Thread worker = new Thread(() -> work(queue), "assignments-" + elevator);
        worker.setDaemon(true);
        worker.start();
        return queue;
    }

    private void work(BlockingQueue<Assignment> queue) {
        try {
            while (true) {
                Assignment a = queue.take();
                int myGeneration = generation;
                if (!deliver(a, myGeneration) && generation == myGeneration) {
                    try {
                        onFailure.accept(a);
                    } catch (RuntimeException e) {
                        System.err.println("Handling the failed assignment of request " + a.requestId() + " failed: " + e);
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // true if the car took it (2xx); stops early, as a success, if a reset made it obsolete
    private boolean deliver(Assignment a, int myGeneration) throws InterruptedException {
        URI url = URI.create(baseUrl(a.elevator()) + "/assignments");
        String json = gson.toJson(a);
        for (int attempt = 0; attempt <= retryDelaysMs.length; attempt++) {
            if (attempt > 0) Thread.sleep(retryDelaysMs[attempt - 1]);
            if (generation != myGeneration) return true;
            try {
                HttpRequest request = HttpRequest.newBuilder(url)
                        .timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build();
                int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status >= 200 && status < 300) return true;
                if (status < 500) {
                    System.err.println("Elevator " + a.elevator() + " refused request " + a.requestId() + " (HTTP " + status + ")");
                    return false;
                }
            } catch (IOException e) {
                // no answer: try again
            }
        }
        System.err.println("Gave up sending request " + a.requestId() + " to elevator " + a.elevator());
        return false;
    }
}
