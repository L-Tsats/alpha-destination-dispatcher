package dispatcher.app;

import java.util.Locale;

import dispatcher.api.Endpoints;
import dispatcher.api.EventSender;
import dispatcher.building.Building;
import dispatcher.devices.elevator.ElevatorController;
import dispatcher.timing.Physics;
import dispatcher.timing.RunClock;

/**
 * One of our elevators as its own program (the course: "runs from the command line, takes its letter as a parameter").
 * It asks our central where to go next, goes there, and reports PICKED_UP / DROPPED_OFF / IDLE to the central
 * (and to the evaluation, if given). One-sector buildings only.
 *
 *   java -cp app.jar dispatcher.app.ElevatorMain --elevator A --floors 10
 *   java -cp app.jar dispatcher.app.ElevatorMain --elevator B --floors 10 --central http://localhost:8080 --evaluation http://localhost:8070
 *
 * Normally you don't start these by hand: start the whole building with app.Main, or a script.
 * A wrong argument prints a message and exits with code 2.
 */
public final class ElevatorMain {
    static final String USAGE = String.join(System.lineSeparator(),
            "Usage: ElevatorMain --elevator X [--floors C] [--central URL] [--evaluation URL] [--physics ours|contract]",
            "  --elevator X     the elevator's letter, A-T",
            "  --floors C       floors of the building, " + Building.MIN_FLOORS + "-" + Building.MAX_FLOORS + " (default 3)",
            "  --central URL    our central (default http://localhost:" + Endpoints.CENTRAL_PORT + ")",
            "  --evaluation URL also send the events there (default: no evaluation)",
            "  --physics P      ours (default) or contract: how long trips and stops take; the same as the central's");

    record Options(String elevator, int floors, String central, String evaluation, Physics.Profile physics) { }

    private ElevatorMain() { }

    static Options parse(String[] args) {
        String elevator = null;
        int floors = 3;
        String central = "http://localhost:" + Endpoints.CENTRAL_PORT;
        String evaluation = null;
        Physics.Profile physics = Physics.Profile.OURS;
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (!option.startsWith("--")) throw new IllegalArgumentException("unexpected argument: " + option);
            if (i + 1 >= args.length) throw new IllegalArgumentException(option + " needs a value");
            String value = args[++i].trim();
            switch (option) {
                case "--elevator" -> elevator = value.toUpperCase(Locale.ROOT);
                case "--floors" -> floors = CentralMain.verifyWholeNumber(option, value);
                case "--central" -> central = value;
                case "--evaluation" -> evaluation = value;
                case "--physics" -> physics = Physics.parse(value);
                default -> throw new IllegalArgumentException("unknown option: " + option);
            }
        }
        if (elevator == null) throw new IllegalArgumentException("--elevator is required");
        if (elevator.length() != 1 || elevator.charAt(0) < 'A' || elevator.charAt(0) >= 'A' + Building.MAX_CARS) {
            throw new IllegalArgumentException("--elevator must be one letter, A-T, not " + elevator);
        }
        if (floors < Building.MIN_FLOORS || floors > Building.MAX_FLOORS) {
            throw new IllegalArgumentException("--floors must be " + Building.MIN_FLOORS + "-" + Building.MAX_FLOORS
                    + ", not " + floors);
        }
        return new Options(elevator, floors, central, evaluation, physics);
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
        RunClock.start();
        Physics.use(o.physics());   // before the elevator builds its travel table
        ElevatorController car = new ElevatorController(o.elevator(), o.floors(), o.central());
        car.addEventSender(new EventSender(o.central()).start());
        if (o.evaluation() != null) car.addEventSender(new EventSender(o.evaluation()).start());
        System.out.println("Elevator " + o.elevator() + ": floors 0-" + (o.floors() - 1) + ", central " + o.central()
                + (o.evaluation() == null ? "" : ", events also to " + o.evaluation()));
        car.run();   // forever (Ctrl+C stops it)
    }
}
