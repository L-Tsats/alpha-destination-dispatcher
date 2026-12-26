package dispatcher.app;

import java.util.List;
import java.util.Scanner;

import dispatcher.api.Endpoints;
import dispatcher.building.Building;
import dispatcher.devices.keypad.Keypad;

/**
 * One floor's keypad as its own program, in the console (the course: "runs from the command line, takes the floor it
 * is installed on as a parameter, lets you enter the destination, shows the elevator's letter"). It speaks the group's
 * contract, so it works with any team's central. Floors are counted as in the contract: 0 is the ground floor.
 *
 *   java -cp app.jar dispatcher.app.KeypadMain --floor 0 --floors 10
 *   java -cp app.jar dispatcher.app.KeypadMain --floor 3 --floors 10 --host localhost --port 8080
 *
 * Type a destination floor and Enter; an empty line or "q" ends it. A wrong argument: a message and exit code 2.
 */
public final class KeypadMain {
    static final String USAGE = String.join(System.lineSeparator(),
            "Usage: KeypadMain --floor N [--floors C] [--host H] [--port P]",
            "  --floor N        the floor this keypad is on, 0 = ground floor",
            "  --floors C       floors of the building (default 3: floors 0-2)",
            "  --host H, --port P   the central (default localhost, " + Endpoints.CENTRAL_PORT + ")");

    record Options(int floor, int floors, String host, int port) { }

    private KeypadMain() { }

    static Options parse(String[] args) {
        Integer floor = null;
        int floors = 3;
        String host = "localhost";
        int port = Endpoints.CENTRAL_PORT;
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (!option.startsWith("--")) throw new IllegalArgumentException("unexpected argument: " + option);
            if (i + 1 >= args.length) throw new IllegalArgumentException(option + " needs a value");
            String value = args[++i].trim();
            switch (option) {
                case "--floor" -> floor = CentralMain.verifyWholeNumber(option, value);
                case "--floors" -> floors = CentralMain.verifyWholeNumber(option, value);
                case "--host" -> host = value;
                case "--port" -> port = CentralMain.verifyWholeNumber(option, value);
                default -> throw new IllegalArgumentException("unknown option: " + option);
            }
        }
        if (floor == null) throw new IllegalArgumentException("--floor is required");
        if (floors < Building.MIN_FLOORS || floors > Building.MAX_FLOORS) {
            throw new IllegalArgumentException("--floors must be " + Building.MIN_FLOORS + "-" + Building.MAX_FLOORS);
        }
        if (floor < 0 || floor >= floors) throw new IllegalArgumentException("--floor must be 0-" + (floors - 1));
        if (port < 1 || port > 65535) throw new IllegalArgumentException("--port must be 1-65535");
        return new Options(floor, floors, host, port);
    }

    public static void main(String[] args) {
        Options o;
        try {
            o = parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        // the keypad works in building floors (1 = ground floor); the person types the contract's (0 = ground floor)
        String url = "http://" + o.host() + ":" + o.port();
        Keypad keypad = new Keypad(Endpoints.fromWire(o.floor()),
                List.of(new Keypad.Group(1, o.floors(), url)));
        System.out.println("Keypad on floor " + o.floor() + " (floors 0-" + (o.floors() - 1) + "), central " + url);
        System.out.println("Type a destination floor and Enter (empty line or q to stop).");

        Scanner in = new Scanner(System.in);
        while (true) {
            System.out.print("> ");
            if (!in.hasNextLine()) break;
            String line = in.nextLine().trim();
            if (line.isEmpty() || line.equalsIgnoreCase("q")) break;
            int destination;
            try {
                destination = Integer.parseInt(line);
            } catch (NumberFormatException e) {
                System.out.println("A floor is a whole number, e.g. 5");
                continue;
            }
            keypad.press(Endpoints.fromWire(destination));
            System.out.println(keypad.getScreen());
        }
    }
}
