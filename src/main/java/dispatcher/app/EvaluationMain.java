package dispatcher.app;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;

import dispatcher.api.BrainApiClient;
import dispatcher.api.Endpoints;
import dispatcher.api.dto.AssignmentResponse;
import dispatcher.api.dto.ElevatorEvent;
import dispatcher.api.dto.PassengerRequest;
import dispatcher.scenario.ScenarioFile;
import dispatcher.sim.traffic.Passenger;
import dispatcher.timing.RunClock;

public class EvaluationMain {
    static final int DEFAULT_PORT = Endpoints.EVALUATION_PORT;
    static final String DEFAULT_CENTRAL = "http://localhost:" + Endpoints.CENTRAL_PORT;
    static final int TIMEOUT_SECONDS = 300;

    static final String USAGE = String.join(System.lineSeparator(),
            "Usage: EvaluationMain --scenario FILE [--port P] [--central URL]",
            "   --scenario FILE: the scenario file with the passengers (required)",
            "   --port P: the port the elevators send events to (default " + DEFAULT_PORT + ")",
            "   --central URL: the central to test (default " + DEFAULT_CENTRAL + ")");

    // What the command line asked for
    record Options(int port, String central, String scenarioFile) { }

    private EvaluationMain() { }

    static Options parse(String[] args) {
        int port = DEFAULT_PORT;
        String central = DEFAULT_CENTRAL;
        String scenarioFile = null;
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (!option.startsWith("--")) throw new IllegalArgumentException("unexpected argument: " + option);
            if (i + 1 >= args.length) throw new IllegalArgumentException(option + " needs a value");
            String value = args[++i].trim();
            switch (option) {
                case "--port" -> port = CentralMain.verifyWholeNumber(option, value);
                case "--central" -> central = value;
                case "--scenario" -> scenarioFile = value;
                default -> throw new IllegalArgumentException("unknown option: " + option);
            }
        }
        if (scenarioFile == null) throw new IllegalArgumentException("--scenario is required");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("--port must be 1-65535, not " + port);
        return new Options(port, central, scenarioFile);
    }

    public static void main(String[] args) throws Exception {
        RunClock.start();
        Options o;
        CopyOnWriteArrayList<ElevatorEvent> logs = new CopyOnWriteArrayList<>();
        try {
            o = parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        System.out.println("Evaluation: port " + o.port() + ", central " + o.central() + ", scenario " + o.scenarioFile());

        // step 2: start the event receiver on o.port()
        HttpServer server = HttpServer.create(new InetSocketAddress(o.port()), 0);

        server.createContext("/events", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes());
            logs.add(new Gson().fromJson(body, ElevatorEvent.class));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();

            System.out.println(RunClock.stamp() + " " + body);
        });
        server.start();

        // step 3: POST /reset to o.central()
        HttpClient client = HttpClient.newHttpClient();

        HttpRequest request = HttpRequest.newBuilder(URI.create(o.central() + "/reset"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        System.out.println("Reset: " + response.statusCode());

        // step 4: load the scenario and send the passengers
        List<Passenger> passengers = ScenarioFile.load(Path.of(o.scenarioFile())).passengers();
        BrainApiClient brainApiClient = new BrainApiClient(o.central());
        Map<String, Long> sentAt = new HashMap<>();
        long start = System.currentTimeMillis();

        for (Passenger p : passengers) {
            // sleep until the passenger shows up in the scenario (p.getTime() is in minutes)
            long arrivalMs = (long) (p.getTime() * 60_000L);
            long sleepMs = arrivalMs - (System.currentTimeMillis() - start);
            if (sleepMs > 0) Thread.sleep(sleepMs);
            long sendTime = System.currentTimeMillis();
            AssignmentResponse assignmentResponse = brainApiClient.submitRequest(new PassengerRequest(p.getFromFloor(), p.getToFloor()));
            sentAt.put(assignmentResponse.requestId(), sendTime);
        }

        // step 5: wait for the drop-offs (at most TIMEOUT_SECONDS)
        long deadline = System.currentTimeMillis() + TIMEOUT_SECONDS * 1000L;
        int count = 0;
        while(System.currentTimeMillis() < deadline && count < sentAt.size()) {
            count = 0;
            for (ElevatorEvent e : logs) {
                if (e.event().equals(ElevatorEvent.DROPPED_OFF)) {
                    count++;
                }
            }
            Thread.sleep(1000);
        }
        // step 6: print the stats
        List<Long> waits = new ArrayList<>();
        List<Long> totals = new ArrayList<>();
        for (ElevatorEvent e : logs) {
            String id = e.requestId();
            if (sentAt.containsKey(id)) {
                long timeDiff = e.timeMs() - sentAt.get(e.requestId());
                if (e.event().equals("PICKED_UP")) {
                    waits.add(timeDiff);
                } else if(e.event().equals("DROPPED_OFF")) {
                    totals.add(timeDiff);
                }
            }
        }

        System.out.println();
        System.out.println("Results for " + o.scenarioFile() + " on " + o.central());
        System.out.println("  passengers sent " + sentAt.size() + ", picked up " + waits.size()
                + ", dropped off " + totals.size());
        printStats("wait ", waits);
        printStats("total", totals);

        server.stop(0);
    }

    // One line: mean and max of times in ms, printed in seconds
    static void printStats(String name, List<Long> timesMs) {
        if (timesMs.isEmpty()) {
            System.out.println("  " + name + ": no data");
            return;
        }
        long sum = 0;
        long max = 0;
        for (long t : timesMs) {
            sum += t;
            if (t > max) max = t;
        }
        double mean = sum / (double) timesMs.size();
        System.out.printf("  %s: mean %.1f s, max %.1f s%n", name, mean / 1000.0, max / 1000.0);
    }
}
