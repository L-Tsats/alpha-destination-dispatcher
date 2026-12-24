# Our central and its protocol (v0.3)

**Purpose.** What our central (`dispatcher.api.BrainServer`, started by `dispatcher.app.CentralMain`) offers, how our
own keypads and elevators talk to it, and which mixes with the other team's programs work. The calls users, elevators
and the evaluation make follow the group's contract, `rest-api.md` in the Elevate repository
(https://github.com/ChriSkentzios/Elevate/blob/main/docs/rest-api.md). Every path, port and the floor conversion is in
`dispatcher.api.Endpoints`.

---

## 1. Components, and the two ways an elevator gets its work

```
 Keypad (one per floor)         POST /requests            Evaluation (theirs)   /config /reset /requests
        └───────────────────────────────┐                        │
                                         ▼                        ▼
                    ┌──────────────────── CENTRAL (ours) ────────────────────┐
                    │ picks the car, plans the car's order of stops          │
                    └────────────────────────────────────────────────────────┘
      pull (default, our elevators)  ▲                          │  push (the group's elevators)
  GET /elevators/{id}/next-destination                           ▼  POST /assignments
        Our elevator  ── POST /events ──►  central (+ evaluation)  ◄── POST /events ──  Their elevator
```
- **Pull (our elevators, the default).** The elevator asks the central where to go next (long polling) and does
  exactly that. The central plans the order of stops.
- **Push (`--assignments push`, for the group's elevators).** The central POSTs each new request to its car as a
  pair (origin, destination); the elevator orders its own stops. The elevator's events are then the central's only
  news about the car: where it is, who got in, who got out.
- Both kinds of elevator report `PICKED_UP`, `DROPPED_OFF` and `IDLE` to the central and, if given, the evaluation.

## 2. Programs, ports, configuration

Each part is its own command-line program. `start-system.bat [floors] [elevators] [keypad]` starts the central and
the elevators, each in its own window, so nobody types them by hand. The full building with sectors, weights and
passengers in one program is `app.Main` (see `gui-handoff.md`).

```
java -cp target\alpha-destination-dispatcher-1.0-SNAPSHOT.jar dispatcher.app.CentralMain --floors 10 --elevators 3
java -cp ... dispatcher.app.ElevatorMain --elevator A --floors 10 [--central http://localhost:8080] [--evaluation http://localhost:8070]
java -cp ... dispatcher.app.KeypadMain --floor 0 --floors 10 [--host localhost] [--port 8080]
java -cp ... dispatcher.app.CentralMain --floors 10 --elevators 3 --assignments push    (the group's elevators on 8081+)
```

| Thing | Port | Notes |
|---|---|---|
| Central | **8080** | `--port` |
| Elevator A, B, ... T | 8081 ... 8100 | only elevators that serve HTTP (the group's). Ours don't listen at all |
| Evaluation | 8070 | |
| Sector `s` of a several-sector building | `--port` + `s` | ours only; on 8080 it runs into the elevator ports, so `CentralMain` warns: use `--port 8000` |

`CentralMain` options (a wrong one prints the list and exits with code 2):

| Option | Meaning | Default |
|---|---|---|
| `--floors F --elevators K` | one sector of F floors (3-200) and K cars (2-20): the contract's building | 3, 2 |
| `--building B` | SMALL, MEDIUM, TOWER, a template in `buildings/`, or a .json file (not with the two above) | |
| `--port P` | the (first) central's port | 8080 |
| `--mode MCTS\|LOOK` | the tree search, or the simple sweep | MCTS |
| `--capacity N` | requests (passengers) in a car at once | 12 with `--floors`; with `--building` our own rule (3 parties, weights) |
| `--lobby on\|off` | booked lobby queues | off with `--floors`, on with `--building` |
| `--physics ours\|contract` | how long trips and stops take in the predictions. `contract` = the group's elevators: 1.9 s per floor, 3 s doors | ours |
| `--assignments pull\|push` | how elevators get their work (section 1); push needs a one-sector building | pull |
| `--elevator-host H --elevator-port Q` | where push sends: car A on `http://H:Q`, B on Q+1, ... | localhost, 8081 |

Cars are named with one letter each, `A` to `T`, across the whole building (the tower: sector 1 has A-D, sector 2 E-H, ...).

## 3. Conventions
| Topic | Rule |
|---|---|
| Format | JSON, UTF-8, `Content-Type: application/json`; paths without `/api` |
| **Floors on the wire** | from 0 (the ground floor) to C-1. Inside a brain from 1; only `Endpoints.toWire` / `fromWire` convert |
| Request id | text of a plain number, `"1"`, `"2"`, ...; unique per central; never parsed |
| Errors | `400 {"error": "<reason>"}`; unknown id or path `404`; wrong method `405` |
| Times | events carry `timeMs` (ms since 1970). The central otherwise keeps its own clock |

## 4. Calls

### 4.1 Requests (contract 2, 3)
```
POST /requests {"startFloor": 0, "destinationFloor": 2}   200 {"requestId": "1", "status": "ASSIGNED", "elevator": "A"}
GET  /requests/1                                          200 the same; 404 for an id nobody got, a text, a huge number
GET  /requests                                            200 [ all of them, in order ]
```
`400` reasons: `Floor 9 does not exist.`, `startFloor is missing.` (or `destinationFloor`), `Start and destination
floors must be different.`, bad JSON. The answer comes at once and the car never changes. Our central always assigns,
so it never answers `WAITING`; **our keypad handles `WAITING`** from another central by asking `GET /requests/{id}`
every 2 s (at most 10 minutes).

### 4.2 The building and its cars (contract 7)
```
GET /config     200 {"floors": 10, "elevators": 3, "minFloors": 3, "maxFloors": 200, "minElevators": 2, "maxElevators": 20}
GET /elevators  200 [{"id": "A", "floor": 0, "direction": "IDLE", "status": "IDLE", "passengers": 0, "capacity": 12, "free": 12}, ...]
POST /reset     200 {"status": "RESET_SUCCESS"}      503 {"error": "Elevators not reset: B"}
```
- `/elevators` is what the central believes: the floor it last sent the car to (pull), or the floor of its last event
  (push), and the requests booked on it and not delivered.
- `/reset` forgets every request and numbers them from 1 again. Pull: our elevators hear it at their next call (or at
  once, if waiting), forget their unsent events and go back to the ground floor. Push: the central POSTs `/reset` to
  each elevator first; any that doesn't take it is named in a `503`, and the central starts over anyway.

### 4.3 Events (contract 6)
```
POST /events {"elevator": "A", "event": "PICKED_UP", "requestId": "1", "floor": 0, "timeMs": 1733140000123}   200, empty body
```
`event`: `PICKED_UP`, `DROPPED_OFF`, or `IDLE` (all stops done; `requestId` null). `400` reasons, as in the contract:
`Unknown elevator.`, `Unknown event.`, `floor is missing or does not exist.`, `requestId is missing.`,
`Unknown request.`, `Request 3 is not assigned to elevator B.` In push mode the events drive the brain; in pull mode
they are checked and kept, and the brain plans by its own model. Our elevators send them in order from a thread per
address, retrying after 0.5, 1 and 2 s on no answer or 5xx (never on 4xx), at most 1000 waiting.

### 4.4 Our elevators ask where to go next (pull)
```
GET /elevators/A/next-destination[?loadKg=412.5&peakKg=700.0][&waitMs=0]
```
| Status | Body | Meaning |
|---|---|---|
| `200` | `{"nextFloor": 4, "boarding": ["7"], "alighting": ["3"], "reset": false}` | go to wire floor 4 and open the doors; `boarding` may get on there (on a lobby floor: whose turn it is), `alighting` get off |
| `200` | `{..., "reset": true}` | the central was reset: forget everything, go to the ground floor, ask again |
| `204` | none | nothing to do: ask again |
| `404` / `405` | | unknown car or path / not GET |

- **Long polling.** With nothing to do the central holds the call up to 25 s and answers as soon as there is work.
  `waitMs` shortens that (`0`: answer at once). Our elevator asks once with `waitMs=0` right after each stop, so it
  knows at once that it is idle (and reports `IDLE`); after that it waits normally.
- `loadKg` / `peakKg`: the weight sensor as the doors closed, sent once (section 6). Bad values: `400`.
- The answer is handed out once; a lost answer is a lost stop (section 7).

### 4.5 Push: what our central sends to the group's elevators (contract 4)
```
POST http://H:(Q + car)/assignments {"elevator": "A", "requestId": "1", "originFloor": 0, "destinationFloor": 2}
```
One queue and thread per car; retried after 0.5, 1 and 2 s on no answer or 5xx. On a `4xx`, or after every try failed,
the central forgets the request, so the car's seat isn't held for ever.

## 5. Which mixes with the other team work

| Keypad | Central | Elevators | Works | How |
|---|---|---|---|---|
| ours | ours | ours | yes | pull |
| theirs | ours | ours | yes | pull; their evaluation uses `/reset` and gets our elevators' events |
| ours | theirs | theirs | yes | our keypad follows the contract (and handles `WAITING`) |
| theirs | theirs | theirs | yes | theirs |
| ours or theirs | ours | theirs | yes | `--assignments push --physics contract` |
| ours or theirs | theirs | ours | **no** | their central only sends pairs; our elevators don't order stops themselves (they stay simple) |

Interop runs use a one-sector building (`--floors --elevators`): the other team's parts have no sectors or transfers.

**Verified 2026-12-24 against the other team's code** (Elevate repository, main; 10 floors, 2 elevators, one computer):
- our keypad + our central (`--assignments push --physics contract`) + their elevators: the ride was made, and their
  events freed the seat in our central (`GET /elevators`: passengers 0, floor 5);
- their keypad (`elevator-ui`) + our central + our elevators: assigned and served;
- their evaluation (`--scenario morning --passengers 10`) + our central + our elevators: 10 sent, 10 completed,
  0 unfinished (waiting 11.4 s, total 43.6 s on average);
- our keypad + their central (built with `-Dmaven.compiler.release=21`) + their elevators: assigned.

## 6. What the brain assumes
| Assumption | Detail | If the real elevators differ |
|---|---|---|
| Start | every car starts idle on the ground floor | the plan starts from a wrong place |
| Travel and doors | `--physics ours`: trapezoid motion (1 m/s², 2.5 m/s, 3.5 m per floor, 0.5 s start), 8 s doors; `contract`: 1.9 s per floor, 3 s doors | predictions off; still works |
| Capacity | see `--capacity` | under- or over-used cars |
| Weight and overload | our own elevators only: the car reports its load as the doors close (`?loadKg=`, `&peakKg=` after an overload). In the live run `sim/live/CarLoads` plays the people | an elevator that sends nothing: no overload safety net |
| Lobby queues | see `--lobby`. On the ground floor and a sector's shared floors a car takes the longest-waiting booked parties that fit; the others wait for its next visit. The "turn" reaches a passenger in `boarding` | without a display showing the turn, passengers would all board |
| Push mode | the brain still plans an order for the car, to price new requests; the elevator may visit the stops in another order | the estimates are approximate |

## 7. Known limitations
1. **A lost `next-destination` answer is a lost stop** (no acknowledgement). Proposed fix: the car confirms each
   answer with its next call (`?done=<n>`), and the central repeats an unconfirmed one.
2. **No cancel and no re-assignment.**
3. **A restart of the central loses everything** (nothing is stored).
4. A sector's cars depend on that sector's central.

## 8. Test checklist (curl; `curl.exe` ships with Windows 10 and 11)
Start `CentralMain --floors 20 --elevators 2` (no elevators running), then:
```
# a request                        expect 200 {"requestId":"1","status":"ASSIGNED","elevator":"A"}
curl.exe -i -X POST http://localhost:8080/requests -H "Content-Type: application/json" -d "{\"startFloor\":4,\"destinationFloor\":11}"
# same floor / no such floor       expect 400 with the reason
curl.exe -i -X POST http://localhost:8080/requests -H "Content-Type: application/json" -d "{\"startFloor\":4,\"destinationFloor\":4}"
curl.exe -i -X POST http://localhost:8080/requests -H "Content-Type: application/json" -d "{\"startFloor\":0,\"destinationFloor\":20}"
# ask about it, the building, the cars
curl.exe -i http://localhost:8080/requests/1
curl.exe -i http://localhost:8080/config
curl.exe -i http://localhost:8080/elevators
# the car's stops                  expect {"nextFloor":4,"boarding":["1"],...}, then {"nextFloor":11,...,"alighting":["1"]}
curl.exe -i http://localhost:8080/elevators/A/next-destination
curl.exe -i http://localhost:8080/elevators/A/next-destination
# an event, a wrong one            expect 200, then 400 "Unknown request."
curl.exe -i -X POST http://localhost:8080/events -H "Content-Type: application/json" -d "{\"elevator\":\"A\",\"event\":\"PICKED_UP\",\"requestId\":\"1\",\"floor\":4,\"timeMs\":1}"
curl.exe -i -X POST http://localhost:8080/events -H "Content-Type: application/json" -d "{\"elevator\":\"A\",\"event\":\"PICKED_UP\",\"requestId\":\"9\",\"floor\":4,\"timeMs\":1}"
# start over                       expect {"status":"RESET_SUCCESS"}, then /requests is []
curl.exe -i -X POST http://localhost:8080/reset
curl.exe -i http://localhost:8080/requests
```

## 9. Decisions
| # | Topic | State |
|---|---|---|
| 1 | Paths, field names, floors from 0, ports | the group's contract |
| 2 | Our elevators pull; the group's elevators keep `POST /assignments`, which our central can send (push mode) | settled; nobody changes their elevators |
| 3 | Car names: one letter per car, A-T across the building | done |
| 4 | Capacity, lobby queues, physics: contract rules for `--floors`, ours for `--building` | done |
| 5 | Several-sector buildings and other teams' parts | not mixed |
| 6 | Their central with our elevators | not supported |
| 7 | Safe retry of `next-destination` | proposed (7.1) |
