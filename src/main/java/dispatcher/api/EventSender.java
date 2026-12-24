package dispatcher.api;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import dispatcher.api.dto.ElevatorEvent;

/**
 * Delivers an elevator's events to ONE address (the central, or the evaluation), as the contract says (section 6):
 * in order, on a thread of its own, so a destination that doesn't answer never slows the elevator or the other
 * destination. Waits 2 s for a connection and 5 s for an answer, sends again after 0.5, 1 and 2 s if there was no
 * answer or the answer was 5xx, never for 4xx (the same event would be refused again). Keeps at most 1000 events
 * waiting and drops the oldest when full. Whatever happens, the elevator carries on.
 */
public class EventSender {
    static final int MAX_WAITING = 1000;
    private static final long[] RETRY_DELAYS_MS = {500, 1000, 2000};

    private final URI url;
    private final long[] retryDelaysMs;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final Gson gson = new GsonBuilder().serializeNulls().create();   // an IDLE event shows "requestId": null
    private final BlockingQueue<ElevatorEvent> waiting = new ArrayBlockingQueue<>(MAX_WAITING);
    private volatile int generation = 0;   // clear() starts a new one: events of the old one are not sent any more
    private Thread worker;

    // baseUrl: e.g. "http://localhost:8080" (the events go to its /events)
    public EventSender(String baseUrl) {
        this(baseUrl, RETRY_DELAYS_MS);
    }

    // retryDelaysMs: how long to wait before each new try (tests use short ones)
    public EventSender(String baseUrl, long[] retryDelaysMs) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.url = URI.create(base + Endpoints.EVENTS);
        this.retryDelaysMs = retryDelaysMs.clone();
    }

    // Starts the thread that sends (a daemon: it doesn't keep the program alive)
    public synchronized EventSender start() {
        if (worker == null) {
            worker = new Thread(this::work, "events-" + url);
            worker.setDaemon(true);
            worker.start();
        }
        return this;
    }

    // Queues an event; never blocks
    public void send(ElevatorEvent event) {
        while (!waiting.offer(event)) {
            waiting.poll();   // full: the oldest goes
        }
    }

    // Throws away every event not sent yet (a reset: nothing of the old scenario is reported)
    public void clear() {
        generation++;
        waiting.clear();
    }

    // How many events are still waiting (for tests)
    public int pending() {
        return waiting.size();
    }

    private void work() {
        try {
            while (true) {
                ElevatorEvent event = waiting.take();
                int myGeneration = generation;
                deliver(event, myGeneration);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void deliver(ElevatorEvent event, int myGeneration) throws InterruptedException {
        String json = gson.toJson(event);
        for (int attempt = 0; attempt <= retryDelaysMs.length; attempt++) {
            if (attempt > 0) Thread.sleep(retryDelaysMs[attempt - 1]);
            if (generation != myGeneration) return;   // cleared while we were trying: it belongs to the old scenario
            try {
                HttpRequest request = HttpRequest.newBuilder(url)
                        .timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build();
                int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status >= 200 && status < 300) return;
                if (status < 500) {   // refused: the same event would be refused again
                    System.err.println("Event " + event.event() + " of " + event.elevator() + " refused by " + url
                            + " with HTTP " + status);
                    return;
                }
            } catch (IOException e) {
                // no answer: try again below
            }
        }
        System.err.println("Event " + event.event() + " of " + event.elevator() + " was not delivered to " + url);
    }
}
