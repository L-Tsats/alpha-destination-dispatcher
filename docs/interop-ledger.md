# Interoperability ledger: differences to resolve, one by one

> **Superseded 2026-12-24.** Everything here was settled by the group's contract (`rest-api.md` in the Elevate
> repository) and is built; what works with what is in `elevator-protocol.md`, section 5. Kept as history.

Their side: `other-team-api-draft.md` (four slides). Ours: `elevator-protocol.md`.
DECIDED = Lampis decided (2026-12-18). Nothing below is built yet. "Cheapest" = smallest change on OUR side.

## S. Scope
| # | Question | Decision |
|---|---|---|
| S0 | Which combinations must work together? | **DECIDED: Tier A first** (UI / keypad with the central system). Tier B (evaluation) later. Tier C: their elevators with our brain only if required. |
| S1 | Ask Spinellis which combinations are tested and whether Tier A is enough | open (email not yet requested) |

## Tier A: keypad / user interface with the central system
| # | Difference | Decision |
|---|---|---|
| A1 | Path: theirs `POST /api/v1/central/requests`, ours `POST /api/requests` | **DECIDED: only theirs.** Our own keypad, client and tests move to the new path. |
| A2 | Fields: `originFloor`/`destinationFloor` against `fromFloor`/`toFloor` | **DECIDED: only theirs.** (A rename of the two JSON fields and the path; nothing else changes.) |
| A3 | Floor base: their ground floor (the lobby) is `0`; ours is `1` | **DECIDED in principle: API floors are 0-based.** Open: translate at the edge (proposed: our brains keep 1..N internally; +1 on the way in, −1 on the way out, in 4 places: keypad, brain request handler, brain next-destination answer, elevator controller) or make all internal numbering 0-based (every sector then has 41 floors 0..40, no special first sector; large refactor: parked). |
| A4 | Answer fields | **DECIDED: send both** (superset), and try to talk them into ours: `{"status":200,"assignedElevator":"B","elevatorID":"B","requestId":"r-00007"}` |
| A5 | Error answer | **DECIDED: both** `{"status":400,"error":"…"}` with HTTP 400, keeping our specific messages |
| A6 | Elevator id: `"B"` against `"B1"` | **DECIDED: one letter per car across the tower**, sector 1 = A-D, sector 2 = E-H, sector 3 = I-L, sector 4 = M-P, sector 5 = Q-T. No group suffix. (Small and medium buildings stay A-B and A-D.) |
| A7 | Tower and transfers | **DECIDED: the tower only with our own parts.** Their UI has no transfers and stays untouched. (A same-sector-only front door for their UI is possible later; a cross-sector trip needs their UI to show a second step.) |

## Tier B: evaluation system
| # | Difference | Decision |
|---|---|---|
| B1 | `GET /api/v1/central/config` | later |
| B2 | `POST /api/v1/evaluation/scenarios` | later |
| B3 | `GET …/scenarios/{id}/metrics` | later |

## Tier C: elevators with the brain
| # | Difference | Decision |
|---|---|---|
| C1 | Their elevators receive `POST …/elevators/{id}/stops` {origin, destination}; ours pull | their elevators + our brain: only if required. **Our elevators + their central: DECIDED not supported** (our elevators stay simple: no stop-ordering logic). |
| C2 | Who orders a car's stops | with their elevators: stateless, `GET …/status` of every car, `nextStops` as its route, our insertion cost, `POST` the pair to the cheapest |
| C3 | Status report | **DECIDED: needed, and served by our brain** for all cars: `GET /api/v1/elevators/{id}/status` (same fields as theirs). Limits: `currentFloor` is the last floor the brain sent the car to, `nextStops` its plan; door state and weight are not known in a live run. |
| C4 | Weight and overload | **DECIDED: weight is part of the protocol** (the other team uses it), in their field names `currentWeightKg` and `operatingState`. When it is sent, how an overload is signalled and the rated load are settled after the code review. Today only the simulator knows the load: a live run needs a load tracker and a sensor on the elevator (see `elevator-protocol.md` 8.1). |

## Needed from them for correct dispatcher calculations (not in the slides)
See section 6 of `other-team-api-draft.md`.
