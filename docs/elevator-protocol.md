# Elevator system interoperability protocol (v0.1 draft)

See also `other-team-api-draft.md`: the other team's slides, how they differ from this, and the compromises needed.

**Purpose.** What our teams must agree on so that keypads, elevators, the brain and any display or tool built by
different teams work together. Section 4 to 6 describe exactly what our brain (`dispatcher.api.BrainServer`)
does today. Everything marked **PROPOSED** does not exist yet. Section 11 is the list of decisions for the meeting.

---

## 1. Components and who talks to whom

```
 Keypad (one per floor)                          Elevator (one per car)
        │  POST /api/requests                           │  GET /api/elevators/{id}/next-destination
        ▼                                               ▼   (repeated: "I'm ready, where next?")
   ┌─────────────────────────── BRAIN (the only HTTP server, one per elevator group) ───────────────────────────┐
   │ chooses the car for each passenger, plans each car's order of stops, holds idle cars' requests open        │
   └────────────────────────────────────────────────────────────────────────────────────────────────────────────┘
```
- **The brain is the only server.** Keypads and elevators are clients that start every conversation.
- The brain never calls out: it can't push anything to a keypad or an elevator. Everything is a request from them.
- A keypad never talks to an elevator, and elevators never talk to each other.
- Not in the protocol (our simulator only): how passengers walk, doors, weights. Only what's in section 4.

## 2. Deployment and configuration

| Setting | Value (ours) | Who needs it |
|---|---|---|
| Brain address of the first group | `http://localhost:8080` | keypads, elevators |
| Group `s` (0-based) | port `8080 + s` | keypads, elevators |
| Elevator ids | `A1, B1, C1, D1` (group 0), `A2 … D2` (group 1), … | elevators, brain |

- A building of up to 40 floors has **one group**: one brain, floors `1..N`.
- The 200-floor tower has **5 groups**, one brain each, ports 8080-8084, sharing their boundary floors:
  floors 1-40, 40-80, 80-120, 120-160, 160-200. Four cars per group.
- Car ids are a letter per car (`A`, `B`, `C`, ...) followed by the group number starting at 1. Up to 26 cars per brain.
- The brain must be running before keypads and elevators start (elevators retry, see 5.3).
- No authentication or encryption: a local test network only.

## 3. Conventions

| Topic | Rule |
|---|---|
| Format | JSON, UTF-8, `Content-Type: application/json` (no charset parameter; UTF-8 is the JSON default) |
| Floors | integers, **in the numbering of the brain being talked to**, starting at 1 (see 3.1) |
| Request id | `r-00001`, `r-00002`, ... **unique per brain only** (every brain counts from 1) |
| Time | the brain keeps its own clock (seconds since it started). Nothing in the protocol carries timestamps. |
| Field names | exactly as in section 4 (`elevatorID` has a capital ID, `requestId` doesn't) |

### 3.1 Floor numbering in the tower
- Each brain numbers its own floors **1..N**. Group 0: building floor = brain floor. Group `s > 0`:
  building floor = brain floor + 40·s − 1. So building floor 40 is floor 40 for brain 0 and floor 1 for brain 1.
- **Which brain gets a request** (made by the keypad): the brain whose floors include both the keypad's floor and
  the destination. On a boundary floor (40, 80, 120, 160): going up uses the group above, going down the group below.
- **A trip across groups is made hop by hop by the passenger.** If the destination isn't in the keypad's group, the
  passenger types the group's boundary floor in that direction instead and presses again there:
  5 → 90 is typed as 5 → 40, then 40 → 80, then 80 → 90. (A keypad that can't reach the typed floor refuses it.)
- The brain doesn't know a passenger is transferring; each hop is an independent request.

## 4. Calls

### 4.1 A passenger presses a keypad
```
POST /api/requests
Content-Type: application/json

{"fromFloor": 5, "toFloor": 12}
```
| Status | Body | Meaning |
|---|---|---|
| `200` | `{"elevatorID":"B1","requestId":"r-00007"}` | accepted. Show car `B1`. The choice is final. |
| `400` | `{"error":"body is not valid JSON"}` | not JSON |
| `400` | `{"error":"empty request"}` | empty body |
| `400` | `{"error":"fromFloor must be between 1 and N"}` (same for `toFloor`) | out of range |
| `400` | `{"error":"fromFloor and toFloor must differ"}` | |
| `405` | `{"error":"POST only"}` | wrong method |

Notes:
- The answer comes **immediately**. The car never changes afterwards (no re-assignment, no cancel).
- `requestId` has no further use today: there is no way to look a request up afterwards.
- A missing field is read as `0`, so it fails the range check with a `400`.
- Any path starting with `/api/requests` is handled as this call.

### 4.2 An elevator asks where to go next
```
GET /api/elevators/A1/next-destination
```
| Status | Body | Meaning |
|---|---|---|
| `200` | `{"nextFloor":12,"boarding":["r-00007"]}` | go to floor 12 and open the doors there. `boarding`: the request ids the brain lets on at that stop (its lobby "turn"); an elevator may ignore it |
| `204` | none | nothing to do right now: ask again |
| `404` | none | unknown elevator id, or a wrong path |
| `405` | `{"error":"GET only"}` | wrong method |

Optional query, the car's weight sensor as its doors closed (e.g. `.../next-destination?loadKg=412.5&peakKg=700.0`):
`loadKg` = the load it leaves with; `peakKg` = only after an overload at that stop, the load before anyone stepped
out (needs `loadKg`, not below it). Send them **once**, on the first call after the doors close (not again after a
`204`), or the brain counts the same overload twice. Bad values: `400`.

Notes:
- **Long polling.** With nothing to do, the brain holds the request open for up to **25 seconds**, and answers as
  soon as a passenger gives that car work, or `204` at 25 s. The elevator then asks again.
  **The elevator's HTTP client timeout, if it has one, must be longer than 25 s.** (Ours sets no timeout and simply waits.)
- **The answer is handed out once.** The stop is removed from the car's plan the moment the brain answers. If the
  answer is lost on the way, that stop is lost (see 7).
- **When to call:** right when the car is ready to leave, i.e. after its doors have closed at the floor it was sent to.
  The call time is the brain's departure time for the trip. The first call is at start-up.
- `nextFloor` equal to the car's current floor means: open the doors again here (someone boards).
- The brain treats the car as having arrived at the floor it answered with, and updates who is in the car, using its
  own timing model (section 6). The elevator doesn't report arrivals.
- Query parameters are ignored today (which is why adding some later is backward compatible).

## 5. Sequences

### 5.1 A normal trip
```
Passenger   Keypad (floor 5)         Brain                       Elevator B1 (idle, long poll open)
   │ types 12 │                        │                                  │
   │─────────►│ POST {5,12} ─────────► │ picks car B1                     │
   │          │◄── 200 {B1, r-00007} ──│                                  │
   │ sees "B1"│                        │── 200 {nextFloor:5} ────────────►│ (answers the open poll)
   │          │                        │                                  │ travels to 5, doors open (passenger boards), close
   │          │                        │◄── GET next-destination ─────────│
   │          │                        │── 200 {nextFloor:12} ───────────►│ travels to 12, doors open (passenger leaves), close
   │          │                        │◄── GET next-destination ─────────│
   │          │                        │   (nothing left: holds it open up to 25 s, then 204)
```

### 5.2 A transfer in the tower (5 → 90)
Three independent requests to three brains: `POST` to brain 0 `{5,40}`, then to brain 1 `{1,41}` (floors 40→80
in that brain's numbering), then to brain 2 `{1,11}` (80→90). The passenger presses again at each transfer floor.

### 5.3 Failures
| What | What should happen |
|---|---|
| Brain not reachable | elevator waits (we use 2 s) and asks again; keypad shows an error and the passenger presses again |
| `204` | the elevator asks again at once |
| `404` for an elevator | misconfigured id: stop and report, don't keep retrying |
| `400` | a bug on the caller's side: don't retry the same request |

## 6. What the brain assumes (and what happens if it's wrong)

| Assumption | Detail | If the real elevator differs |
|---|---|---|
| Start | every car starts idle at **floor 1** | the plan starts from a wrong position |
| Travel time | trapezoid motion: acceleration 1 m/s², deceleration 1 m/s², top speed 2.5 m/s, 3.5 m per floor, 0.5 s start delay | predictions off; still works |
| Door time | 8 s doors open per stop | predictions off; still works |
| Capacity | at most **3 passenger parties** (1-3 people each) on board per car | a heavier or bigger car is under-used |
| Weight and overload | **simulator and live run.** The car reports its load as its doors close (`?loadKg=`, and `&peakKg=` after an overload) with its next `next-destination` call. In the live run `sim/live/CarLoads` plays the people (same rules as `Runner`: 630 kg, one newcomer steps out at a time, never emptying the car, 3 s per step-out, the refused party presses again after 10 s) and is each `ElevatorController`'s `LoadSensor` | an elevator that sends nothing: nothing breaks; no overload safety net |
| Lobby queues | **on in the simulator and in the live run** (`Main` gives each `BrainServer` the same lobby floors as `Runner`). Where on: the ground floor and the tower's transfer floors, a car takes the longest-waiting booked parties that fit, the others wait for its next visit | see below |

**Lobby queue assumption (not built).** The brain plans as if a queue display or ticket existed at those floors:
each booked party knows its car and its turn, and only boards then. Keypads today only show the car. To make it
real: a display ("car A, ticket 14, next trip"), keypads showing the turn, and no passenger boarding before it.
On every other floor, everyone booked for the car tries to board at its first visit.
In the live run the "turn" travels in the `boarding` field of `next-destination` (section 4): the elevator hands it
to its door listener, and a simulated passenger only gets on at an opening whose `boarding` has their request id.

Wrong timing assumptions only make the brain's waiting-time predictions less accurate; the car always goes where it
is told, in the order it is told.

## 7. Known limitations (so nobody is surprised)
1. **No acknowledgement of `next-destination`.** A lost answer means a lost stop and its passenger is never served.
   (PROPOSED fix in 8.3.)
2. **No cancel and no re-assignment.** A passenger who walks away stays booked; a broken car keeps its passengers.
3. **No request status, no door events, no position report.** The brain only knows what it planned.
4. **Brain restart loses everything** (nothing is stored).
5. A group's cars are all-or-nothing with one brain: if its brain dies, that group stops.

## 8. PROPOSED additions (not implemented)

### 8.1 Overload signals (two optional flags, sent when the doors close)
> **Revised 2026-12-18:** weight is part of the protocol, because the other team's status call has `currentWeightKg`
> and `operatingState`. Instead of the two flags below, the elevator would report those two fields (same names) on each
> `next-destination` call, and the brain derives "full" (at or above 80% of the rated load) and "overloaded" itself.
> Their elevators: the brain reads the same fields from their status call. Open: how an overload is seen when the
> reading is taken after someone has stepped out (an `operatingState` raised while the doors are open, or a weight
> readable at that moment), and where the rated load comes from. Needs a live load tracker and sensor
> (see `interop-ledger.md`, C4). The flags below are kept as the earlier proposal.
```
GET /api/elevators/A1/next-destination?full=true&overloaded=false
```
| Parameter | Meaning | If missing |
|---|---|---|
| `full` | at door close, the load was at or above 80% of the car's **own** rated load | `false` |
| `overloaded` | the overload alarm went off at the floor it's leaving and someone had to step out | `false` |

- The car judges itself with its own rating: the brain never needs weights.
- `full`: the car's next stop must include a drop-off. `overloaded`: don't send this car back to that floor for
  pickups while the people who were inside then are still inside; give the refused party's next press priority.
- Backward compatible. Alternative for teams that want GETs without state:
  `POST /api/elevators/{id}/status` with `{"full":true,"overloaded":false}` just before the GET.

### 8.2 Status report (for displays and tools)
The other team's draft has `GET /api/v1/elevators/{id}/status` returning `elevatorId`, `operatingState`, `currentFloor`,
`doorState`, `currentWeightKg` and `nextStops` (see `other-team-api-draft.md`). If we offer a status call, it should use
the same fields. Two ways:
- **A. Brain answers for all cars:** `GET /api/elevators/{id}/status` →
  `{"elevatorID":"A1","lastFloor":12,"nextStops":[20,31]}`. `lastFloor` is the last floor the brain sent the car to
  (its prediction, not a measurement), `nextStops` its remaining planned stops. No server needed on each elevator.
- **B. Elevators push their real state** to the brain: `POST /api/elevators/{id}/status` with the measured floor.
  Needs the brain to store it; nothing uses it yet.
We lean towards A for the first version. **To be agreed.**

### 8.3 Making `next-destination` safe to retry
Add `?done=<sequence>` or an answer counter: the brain keeps the last answer per car until the car confirms it with
its next call, and repeats it if asked with the same sequence number. Removes limitation 1.

## 9. What each side must implement

**Keypad**
- [ ] Knows its own floor and the brain URL(s) it can reach (group URL + floor range).
- [ ] Rejects destination = own floor; refuses floors no group serves (the passenger types the transfer floor).
- [ ] `POST /api/requests` with the group's own floor numbers; shows `elevatorID` from a `200`.
- [ ] Handles `400` and an unreachable brain with a message.

**Elevator**
- [ ] Knows its id and its brain URL; starts at floor 1.
- [ ] Loop: `GET next-destination` → on `200` go there, open doors, close → ask again; on `204` ask again at once.
- [ ] No HTTP timeout, or one above 25 s; on connection failure wait (ours: 2 s) and retry; on `404` stop.
- [ ] Asks again only after its doors have closed.
- [ ] (PROPOSED) sends `full` and `overloaded`.

**Brain** (ours): everything in sections 4-6. Another team's brain would have to offer the same two calls.

**Display / tool** (optional): nothing today (see 8.2).

## 10. Test checklist (curl; `curl.exe` ships with Windows 10 and 11)
```
# 1. a request is accepted                     expect 200 and {"elevatorID":"A1","requestId":"r-00001"}
curl.exe -i -X POST http://localhost:8080/api/requests -H "Content-Type: application/json" -d "{\"fromFloor\":5,\"toFloor\":12}"
# 2. bad floors                                expect 400 and {"error":"fromFloor and toFloor must differ"}
curl.exe -i -X POST http://localhost:8080/api/requests -H "Content-Type: application/json" -d "{\"fromFloor\":5,\"toFloor\":5}"
# 3. wrong method                              expect 405
curl.exe -i http://localhost:8080/api/requests
# 4. the car gets its stop                     expect 200 and {"nextFloor":5}
curl.exe -i http://localhost:8080/api/elevators/A1/next-destination
# 5. then the drop-off                         expect {"nextFloor":12}
curl.exe -i http://localhost:8080/api/elevators/A1/next-destination
# 6. nothing left: held open ~25 s             expect 204
curl.exe -i http://localhost:8080/api/elevators/A1/next-destination
# 7. unknown car                               expect 404
curl.exe -i http://localhost:8080/api/elevators/Z9/next-destination
```
(The first idle car that is assigned depends on the brain; use the id from step 1.)
Also check with the real devices: a keypad with each error, an elevator that is stopped for 1 minute (long polls
return `204` and nothing is lost), the brain started after the elevators, and a tower trip across two groups.

## 11. Decisions for the meeting
| # | Topic | Our proposal | Their answer |
|---|---|---|---|
| 1 | One brain per group, ports `8080 + group`, ids `A1…` | as in section 2 | |
| 2 | Floors: each brain's own numbering vs building floors in the API | brain's own (3.1) | |
| 3 | Who produces each component (brain, keypads, elevators, display) | | |
| 4 | Field names (`elevatorID`, `requestId`, `fromFloor`, `toFloor`, `nextFloor`) | keep | |
| 5 | Elevator status report: option A or B (8.2); who calls it | A | |
| 6 | Overload flags `full` / `overloaded` (8.1): sent or not | yes, optional | |
| 7 | Safe retry of `next-destination` (8.3) | yes | |
| 8 | Capacity: 3 parties per car is a planning cap; real rated load? | keep for now | |
| 9 | Lobby queues: do keypads/displays show a turn? | assumed, not built | |
| 10 | Long-poll length (25 s) and elevator timeout | as is | |
| 11 | Transfers: passenger types each hop (3.1), or the keypad does | passenger | |
| 12 | Cancel, request status, door/position events | not now | |
