# GUI handoff: the keypad and the car panel

Two windows are left to build: the **keypad** on a floor, and the **car's inside panel**. All the logic is in place.
A GUI only talks to one object, `dispatcher.sim.live.LiveSystem`, and needs no other class.
The console version of both is already there in `app/Main`: `p FROM TO [KG]` is the keypad and `c A1` is the panel.
Copy what it does.

## Starting a live run
```java
LiveSystem live = LiveSystem.start(Building.SMALL, List.of(), false);   // building, scenario passengers, LOOK?
new Thread(() -> { try { live.runScenario(); } catch (InterruptedException e) { } }).start();   // only if there are scenario passengers
```
- `Building.SMALL` / `MEDIUM` / `TOWER`. A scenario file gives `building()` and `passengers()` (see `ScenarioFile`).
- It starts one brain per sector on ports **8080, 8081, ...**, so only one `LiveSystem` can run per computer at a time.
- Logs go to `System.out`, and `Main` sends them to `run-log.txt`. The brains write `events.jsonl`.
- At the end call `live.stop()`, then `System.exit(0)`. The elevator threads are daemons.

## The calls
| Call | Returns | Notes |
|---|---|---|
| `live.floors()` | number of floors | floors are **building floor numbers, 1 = ground floor**, everywhere |
| `live.carIds()` | `["A","B", ...]` | one letter per car; in the tower the letters carry on across sectors (`A`-`D`, then `E`-`H`, ... up to `T`) |
| `live.car("A")` | `CarView(id, floor, target, state, loadKg, parties)` | a snapshot: poll it |
| `live.press(floor, to, kg)` | `KeypadFeeder.Press(label, floor, typed, screen, car, requestId)` | **blocks** (HTTP to the brain) |
| `live.trips()` | every passenger's trip so far | for a results table |

`CarView`:
- `floor` is where the car is now, and `target` is the stop it's heading to. `target` is what the inside panel shows.
- `state` is `IDLE`, `MOVING` or `DOORS_OPEN`.
- `loadKg` and `parties` describe who is inside right now. 630 kg is the rating.

`Press`:
- `screen` is the keypad's text, e.g. `Submitted! Await elevator: B1` or `Invalid destination: Same floor as current`.
- `car` is the car to wait for, or null when refused or when the brain is down.
- `typed` is the floor that was pressed. In the tower, for a trip into another sector, it is the transfer floor on the way: 5 → 90 types 40.
- After the press, that person rides by themselves, under the label `M1`, `M2`, .... In `run-log.txt` you can follow them, including step-outs on an overload.
- Bad floors (outside 1..floors, or the same floor) or a weight ≤ 0: `IllegalArgumentException`. Show it as a keypad error.

## Threading (the one rule that matters)
- **`press` must not run on the Swing event thread.** It waits for an HTTP answer. Use a `SwingWorker`: call `press` in
  `doInBackground()` and show `screen` in `done()`.
- **`car(...)`, `carIds()` and `trips()` are instant and safe from any thread.** Refresh the panel with a
  `javax.swing.Timer` (every 100 to 200 ms), the same way the console panel looks 10 times a second.
- Don't keep a `CarView` around: it is a snapshot. Ask again on every tick.

## The two windows
**Keypad (one per floor, or one with a floor picker):**
- Inputs are the destination buttons and an optional weight (default 80 kg).
- On a press it shows `Press.screen` and highlights `Press.car`.
- On a lobby floor (the ground floor, and the tower's transfer floors) a car may take only the first parties in line. The others get on at its next visit. The person waits by themselves, so the GUI doesn't need to do anything.

**Car panel (pick a car from `carIds()`):**
- It shows `target` big, plus `floor`, `state` (moving, doors open) and the load (`loadKg` / 630 kg, `parties`).
- On an overload, `loadKg` drops at once when the parties step out, and the doors then stay open 3 s longer per party.

## What not to touch
`dispatch/*` (the brain), `api/*` (HTTP) and `sim/live/*` except to read them. If something is missing for the GUI,
ask Lampis: it goes in `LiveSystem`, not in the GUI.
