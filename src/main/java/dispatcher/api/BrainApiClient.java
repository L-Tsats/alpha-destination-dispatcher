package dispatcher.api;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import dispatcher.api.dto.AssignmentResponse;
import dispatcher.api.dto.NewRequest;
import dispatcher.api.dto.NextDestinationResponse;
import dispatcher.api.dto.PassengerRequest;
import dispatcher.api.dto.RequestStatus;

/**
 * Talks to a central over the group's REST contract (ours or another team's). Callers use floors as counted inside
 * a brain (1..C); this class puts them on the wire as 0..C-1 and back (see Endpoints).
 */
public class BrainApiClient {

    private final URI baseURI;
    private final HttpClient http = HttpClient.newHttpClient();
    private final Gson gson = new Gson();

    // The central's address, e.g. "http://localhost:8080" (a trailing slash is fine)
    public BrainApiClient(String brainURL){
        String url = brainURL.endsWith("/")
            ? brainURL
            : brainURL + "/";
        this.baseURI = URI.create(url);
    }

    // ---------- from a keypad (a user interface) ----------

    /**
     * POST /requests. The answer names the elevator, or has elevatorID null if every elevator is full and the
     * request waits in the central's queue (the caller then asks again with requestStatus, as the contract says).
     */
    public AssignmentResponse submitRequest(PassengerRequest req) throws IOException, InterruptedException {
        NewRequest body = new NewRequest(Endpoints.toWire(req.getFromFloor()), Endpoints.toWire(req.getToFloor()));
        HttpRequest request = HttpRequest.newBuilder()
            .uri(baseURI.resolve(Endpoints.REQUESTS))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body)))
            .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Brain returned HTTP " + response.statusCode());
        }
        return assignmentOf(response.body());
    }

    /** GET /requests/{id}: where a request stands now; null if the central doesn't know that id (404). */
    public AssignmentResponse requestStatus(String requestId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
            .uri(baseURI.resolve(Endpoints.request(requestId)))
            .GET()
            .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 404) return null;
        if (response.statusCode() != 200) {
            throw new IOException("Brain returned HTTP " + response.statusCode());
        }
        return assignmentOf(response.body());
    }

    private AssignmentResponse assignmentOf(String json) throws IOException {
        try {
            RequestStatus status = gson.fromJson(json, RequestStatus.class);
            if (status == null || status.requestId() == null) throw new IOException("Brain sent no request id");
            return new AssignmentResponse(status.elevator(), status.requestId());
        } catch (JsonParseException e) {
            throw new IOException("Brain sent something that is not a request answer: " + e.getMessage());
        }
    }

    // ---------- from an elevator ----------

    public NextDestinationResponse getNextDest(String elevatorID) throws IOException, InterruptedException{
        return getNextDest(elevatorID, null, null, null);
    }

    public NextDestinationResponse getNextDest(String elevatorID, Double loadKg, Double peakKg)
            throws IOException, InterruptedException {
        return getNextDest(elevatorID, loadKg, peakKg, null);
    }

    // loadKg: the car's weight as its doors closed (null: not sent). peakKg: only after an overload at that stop.
    // waitMs: how long the central may hold the call if there is nothing to do (null: its usual long wait;
    // 0: answer at once, 204 if there is nothing yet). Sent as ?loadKg=412.5&peakKg=700.0&waitMs=0
    // (Locale.ROOT: a dot, whatever the computer's language)
    public NextDestinationResponse getNextDest(String elevatorID, Double loadKg, Double peakKg, Long waitMs)
            throws IOException, InterruptedException {
        StringBuilder query = new StringBuilder();
        if (loadKg != null) {
            query.append(String.format(Locale.ROOT, "&loadKg=%.1f", loadKg));
            if (peakKg != null) query.append(String.format(Locale.ROOT, "&peakKg=%.1f", peakKg));
        }
        if (waitMs != null) query.append("&waitMs=").append(waitMs);
        String path = Endpoints.nextDestination(elevatorID) + (query.length() == 0 ? "" : "?" + query.substring(1));

        HttpRequest request = HttpRequest.newBuilder().uri(baseURI.resolve(path)).GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() == 204) {
            return null; // The "nothing yet, ask later" block (HTTP 204)
        }
        if (response.statusCode() != 200) {
            throw new IOException("Brain returned HTTP " + response.statusCode());
        }

        NextDestinationResponse wire = gson.fromJson(response.body(), NextDestinationResponse.class);
        return new NextDestinationResponse(Endpoints.fromWire(wire.nextFloor()), wire.boarding(), wire.alighting(),
                wire.reset());
    }
}
