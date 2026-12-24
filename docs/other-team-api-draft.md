# The other team's API draft (reference) and what we must agree on

> **Superseded 2026-12-23.** The group's contract is `docs/rest-api.md` in the Elevate repository
> (https://github.com/ChriSkentzios/Elevate/blob/main/docs/rest-api.md): paths without `/api`, `startFloor` /
> `destinationFloor`, floors from 0, `/assignments`, `/events`, `/status`. Our side of it is `elevator-protocol.md`.
> This file is kept only as the history of the first draft.

Source: four screenshots of the "JAVANTZIDES" team's slides (in Greek), shared 2026-12-17. This is a transcription
and translation, not the originals (add the images next to this file if you want them). Everything marked
*(inferred)* is our reading, not something the slides say: ask them.

---

## 1. What the slides say

### "ΔΙΕΠΑΦΗ ΧΡΗΣΤΗ" (User interface)
`POST /api/v1/central/requests`: sends a request and gets a response.
The user interface sends the **origin floor and the destination floor** to the central control system, then receives
the **letter of the available elevator**. If the input is wrong (e.g. a floor that doesn't exist, or origin = destination)
it returns a corresponding message.
```json
REQUEST   { "originFloor": 0, "destinationFloor": 24 }
RESPONSE  { "status": 200, "assignedElevator": "B" }

REQUEST   { "originFloor": 12, "destinationFloor": 12 }
RESPONSE  { "status": 400, "error": "Invalid Floor" }
```

### "ΚΕΝΤΡΙΚΟ ΣΥΣΤΗΜΑ ΕΛΕΓΧΟΥ" (Central control system)
`POST /api/v1/elevators/{elevatorId}/stops`
"After the Dispatcher algorithm decides who will serve the request: the central system uses this interface to send a
movement command to a specific elevator `{elevatorId}`. The interface includes the originFloor and the destinationFloor."
```json
REQUEST   { "originFloor": 5, "destinationFloor": 15 }
RESPONSE  { "status": 200 }
```

### "ΣΥΣΤΗΜΑ ΕΛΕΓΧΟΥ ΑΝΕΛΚΥΣΤΗΡΑ" (Elevator control system)
`GET /api/v1/elevators/{elevatorId}/status`: status report, used to display the elevator's state, the floor it is on and its next stops.
```json
RESPONSE  { "elevatorId": "B", "operatingState": "NORMAL", "currentFloor": 3, "doorState": "CLOSED",
            "currentWeightKg": 320.5, "nextStops": [5, 8] }
```

### "ΣΥΣΤΗΜΑ ΑΞΙΟΛΟΓΗΣΗΣ" (Evaluation system)
The evaluation system creates virtual-request scenarios, sends them to the central control system, and receives data
to compute performance metrics.
| Call | Meaning |
|---|---|
| `GET /api/v1/central/config` | gets the parameters (number of floors and elevators) |
| `POST /api/v1/evaluation/scenarios` | sends a scenario of virtual requests |
| `GET /api/v1/evaluation/scenarios/{scenarioId}/metrics` | gets the waiting and journey times of the virtual passengers |
```json
GET config  ->  { "totalElevators": 4, "totalFloors": 20 }

POST scenario  { "passengerTrafficScenario": "MORNING_UP_PEAK", "durationMinutes": 15, "totalPassengers": 100 }

GET metrics ->
{ "scenarioId": "sim-2026-10-29-01", "status": "COMPLETED",
  "passengers": [
    { "passengerId": 1, "waitTimeSeconds": 12.5, "journeyTimeSeconds": 38.0 },
    { "passengerId": 2, "waitTimeSeconds": 15.0, "journeyTimeSeconds": 42.0 } ] }
```

---

## 2. Their architecture, in one picture (the dispatcher decides WHO, the elevator decides the ORDER, inferred)

```
 User interface ──POST central/requests {origin, destination}──► CENTRAL SYSTEM ("dispatcher algorithm" picks the elevator)
                ◄── {status:200, assignedElevator:"B"} ──────────      │
                                                                       │ POST elevators/B/stops {origin, destination}
                                                                       ▼
                                        ELEVATOR B (a server): keeps its own list of stops, reports GET elevators/B/status
 Evaluation system ── config / scenarios / metrics ──► central system
```
- **The central system only assigns.** It hands each request to one elevator as an (origin, destination) pair.
- **The elevator is a server.** It receives commands and answers status queries; `nextStops` is its own list *(inferred:
  it puts the pairs in order itself; ask how)*.
- **Ours is the opposite:** the brain assigns AND plans every car's order of stops; the elevator is a client that only asks
  "where next?".

## 3. Side by side with ours

| Topic | Their draft | Ours (`docs/elevator-protocol.md`) |
|---|---|---|
| Keypad / UI call | `POST /api/v1/central/requests` | `POST /api/requests` |
| Request fields | `originFloor`, `destinationFloor` | `fromFloor`, `toFloor` |
| Floor base | example uses `0` as a floor | floors start at **1** |
| Answer | `{"status":200,"assignedElevator":"B"}` | HTTP `200` and `{"elevatorID":"B1","requestId":"r-00007"}` |
| Errors | `{"status":400,"error":"Invalid Floor"}` | HTTP `400` and `{"error":"fromFloor and toFloor must differ"}` |
| Elevator id | a letter (`"B"`) | letter + group number (`"B1"`) |
| Command to an elevator | central → elevator: `POST …/stops` with one (origin, destination) pair | elevator → brain: `GET …/next-destination` (long poll), one stop at a time |
| Who orders a car's stops | the elevator *(inferred)* | the brain (exhaustive search over the car's requests) |
| Who is a server | central system and every elevator | only the brain |
| Elevator report | `GET …/status`: state, floor, door, weight, next stops | none |
| Weight | `currentWeightKg` in the status | the car's `full` / `overloaded` flags (proposed) |
| Config | `GET /api/v1/central/config` | none |
| Evaluation | scenario in, per-passenger metrics out | none over HTTP (simulator and `trips.csv`) |
| Tower | one central system, floors in building numbering | five brains, each with its own floor numbering and hop-by-hop transfers |

## 4. Which combinations are possible, and what each costs

| Combination | Possible? | Work on our side |
|---|---|---|
| Their UI or keypad → our brain | yes | adapter at the brain's front door: their path, field names, floor base, answer shape (rows A1-A7 of `interop-ledger.md`) |
| Our keypad → their central | yes | our keypad sends their format (small) |
| **Their elevators + our brain as the central system** | **yes** | the brain gets an HTTP **client**: after it picks the car, it `POST`s `{originFloor, destinationFloor}` to that elevator; it may poll `GET …/status` for position and weight. **Our route ordering is not used** (their elevator orders its stops); only our assignment is. |
| Our elevators + their central system | **not supported (decided)** | our elevators only pull, and stay simple: they go where the brain sends them, in the brain's order. They get no stop-ordering logic, which a central system that sends bare (origin, destination) pairs would require, plus a server and a status call. |
| Their evaluation system with either | optional | config / scenario / metrics endpoints (rows B1-B3) |

So our brain is not useless with their elevators: it is a full "central system". What is lost is the part where it
also decides each car's stop order.

## 5. Where compromises are needed (details in `interop-ledger.md`)
1. **Push or pull.** Their central pushes pairs to the elevator, ours waits to be asked. Resolved only by an adapter.
2. **Who orders the stops.** Theirs the elevator, ours the brain. Decides how much of our planning survives.
3. **Floor numbering.** Their example has floor `0`; ours start at `1`. In the tower, building floors against per-group floors.
4. **Elevator id.** `B` against `B1` (and `B` is ambiguous in a five-group tower).
5. **Answer and error shape.** `status` in the body, against the HTTP status line.
6. **Tower.** Their UI has no idea of transfers.
7. **Weight and overload.** They expose `currentWeightKg` in a status report that the central system can poll; our
   proposal of two flags on `next-destination` becomes unnecessary if we adopt theirs.
8. **Evaluation.** Needs shared definitions: does `journeyTimeSeconds` include the wait (ours does)? Real or simulated
   time? Numeric `passengerId` against our `r-00007`.

## 6. Their assumptions we need for correct dispatcher calculations (not in the slides)
Our dispatcher predicts waiting and journey times, and picks the car that is cheapest. It needs the same physics
as their elevators:
1. **Carrying capacity:** rated load in kg, and/or the largest number of people. (Their status has `currentWeightKg`, so there is one.)
2. **Travel model:** top speed, acceleration and deceleration, floor height, start delay. (Ours: 2.5 m/s, 1 m/s², 3.5 m per floor, 0.5 s.)
3. **Door time:** how long the doors stay open per stop, and whether it depends on people getting on or off. (Ours: 8 s.)
4. **Start floor and idle behaviour:** where do elevators start (floor 0?) and do they wait where they stopped?
5. **Do all elevators serve all floors?** (no express cars or zones)
6. **Overload behaviour:** what the elevator does when `currentWeightKg` is over its rating (refuse boarding, someone steps out?) and what the central system should do about it.
7. **Passenger model in the evaluator:** party sizes and weights of virtual passengers. (Ours: parties of 1-3 people, about 80 kg each.)
8. **Failures:** what `POST …/stops` returns when an elevator cannot accept (busy, out of service), and the values of `operatingState` and `doorState`; should the central system retry another car?
9. **Matching metrics to requests:** `passengerId` appears in the metrics, but requests carry no passenger id. How are they linked?
10. **Clock:** whose clock times a request, and are times real or simulated?

## 7. Questions to ask them
1. When an elevator receives several `POST …/stops` pairs, **how does it order its stops** (first come first served,
   nearest first, something else)? Can the central system see or change the order?
2. Is the origin→destination pair one unit (the car goes to origin, then to destination), or two separate stops?
3. Ground floor `0` or `1`? Is a tower expected? What does `"Invalid Floor"` cover?
4. What are the values of `operatingState` and `doorState`? Is `currentWeightKg` a measured load, what is the rated load, and what happens when it is over the limit? Is there an overloaded state, and can the weight be read while the doors are open (so an overload is visible before someone steps out)?
5. Does the central system **poll** `…/status`, or do elevators push it? How often?
6. Evaluation: who plays the passengers, in real or simulated time, and is `journeyTimeSeconds` measured from the keypad press?
7. Which combinations of modules will actually be run together?
