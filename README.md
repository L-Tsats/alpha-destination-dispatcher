# ML Destination Dispatch — Smart EGCS

A destination-dispatch elevator control system (AUEB Programming II group project).
Passengers declare their destination at a floor keypad before boarding; a central
controller decides which car serves them and optimizes waiting time, with a
multi-car Monte Carlo Tree Search (MCTS) based dispatch optimizer (inspired by Alpha-Zero).

## System at a glance
Four modules communicating over REST (JSON):

| Module | Role |
|--------|------|
| Keypad (per floor) | Takes a request (destination + how many boarding), confirms "sent". |
| Central controller (the brain) | Tracks all cars, decides which car + where, optimizes pending time. |
| Elevator controller (one per car) | Mechanical: moves, owns its doors, in & out displays. |
| Evaluation/ SImulation system | Runs traffic scenarios, measures waiting time. |
| Visual Interface | Live-scenario graphic representation of elevator movements |

See `docs/elevator-protocol.md` for the REST interface and how to run the programs, and
`docs/ai-usage-log.md` for the use of AI.

## Build plan
- Stage 1: 1 elevator, 10 floors
- Stage 2: 4 elevators, 40 floors, no transfers.
- Stage 3: 20 elevators, 200 floors, multiple sections with transfers.

## Tech
- Java 21, Maven. JSON payloads over REST (Gson).
- Tests: JUnit 5 (`mvn test`). Test coverage: JaCoCo, report in `target/site/jacoco/index.html` after `mvn test`.

## Third-party libraries and licenses
No third-party source code is included in this project. These libraries are used through Maven:

| Library | Version | Used for | License |
|---|---|---|---|
| Gson (Google) | 2.11.0 | JSON on the REST interface, scenario and building files | Apache License 2.0 |
| Apache Commons Math | 3.6.1 | Probability distributions for passenger generation | Apache License 2.0 |
| JUnit Jupiter | 5.10.2 | Unit tests (test scope only) | Eclipse Public License 2.0 |
| JaCoCo Maven plugin | 0.8.12 | Test coverage report (build only) | Eclipse Public License 2.0 |
| Maven Shade plugin | 3.6.0 | Builds the single runnable jar (build only) | Apache License 2.0 |
