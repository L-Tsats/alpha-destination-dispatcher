# Parked ideas (not decided, not lost)

## 1. Possible pivot: non-immediate guidance + web app (THOUGHT ONLY)

Context: we currently use eager commitment (keypad shows the car letter at once, no floor screen). A different team may be building the non-immediate variant with a web app and has nobody to cooperate with. This could suit both teams.

What would change if we went that way:
- Assignment is delayed, so a request is not locked to a car. This removes indebting, which was the hardest part of the multi-car layer. Planning can also use the full pool for better plans.
- It needs a display or app to tell people which car to take, which was our rejected floor-screen idea. A web app could fill that role.
- The 3-message core contract would probably change.

Open questions (nothing here is checked):
- Who the team is, what they have built, and what they expect from us.
- Whether the non-immediate design fits the interoperability requirement (the keypad is the shared interface).
- Ask Spinellis before committing to this.

Until then: no change to the current plan.

## 2. Overweight / capacity (still open)

- Current placeholder: capacity K = 3 requests. This is not people-aware.
- Overweight rule: people left behind re-request as a NEW request. Do not erase them from the car's boarded list. The sim measures their wait from the original request time.
- First step is only to COUNT how often a boarding party's summed weight would exceed the rated capacity in generated scenarios. Decide on any action only if the count is not trivial.
- The 630 kg rating is unverified.
- Tier 2: weight sensor plus party-size distribution gives a people-aware capacity.

## 3. Experiment setup and stats (next)

Order:
1. Peak pending counter: max `unfinishedCount()` seen when a search runs, as a `Runner` field with a getter. It tells us how many pending requests per car the search can take before it times out.
2. Stats helper: mean, p90 and max for waits and journeys, using `DescriptiveStatistics`.
3. One experiment function: takes a config (floors, cars, scenario shape, traffic type, seeds, search budget cap, `fixedSearchSeconds`) and returns the summary stats for every run. Prints the cap with every result line so a number never appears without it.
4. Later: an interactive replay. The Runner writes events to a JSON log (Gson is already a dependency), and a small HTML page replays them. This also fits the web app idea in section 1.

## 4. Known caveats on current results

- The sweep in `RunnerScenarioTest` uses a 0.1 s search cap for speed. Heavy rows show a brain limited to 0.1 s per search, not the real budget. Don't quote those numbers in the study without the cap.
- 5 seeds and short scenarios are a sanity check, not a result.
- `pickCar` counts requests and ignores car positions.

---

## Where we stopped (after the multi-car sweep, 2026-11-11)

Done and green: 10 Runner tests (incl. 2-car split, 3-car burst, late path, re-search), generated-scenario sweep with maxPending. Greedy `pickCar` (fewest unfinished requests).

### ACTIVE: brain over real HTTP (target: working for the Java presentation on 26 Nov)
Plan, smallest realistic version:
1. **Extract a `Brain` class out of `Runner`.** No HTTP inside. Methods roughly: handle a new request (returns request id + chosen car), give a car its next stop, accept a car status. It owns the `CarPlan`s, `Search` and `pickCar`. `Runner` then calls `Brain` instead of holding that logic. The existing Runner tests are the safety net and must stay green.
2. **HTTP layer.** The JDK `HttpServer` (as in exercises 40-45) plus Gson, with the 3 core endpoints from `BRIEFING/02-contracts.md`. Each handler only parses JSON and calls `Brain`. Test it with a JUnit test using `HttpClient`.
3. **Replay client.** Replays a generated scenario against the server over HTTP: keypad posts, car pulls `next-destination`, car posts status. For a repeatable demo the brain should use the time carried in the messages, not wall-clock.
4. **Presentation:** what the server does, a live replay, and the numbers from the sweep.

Before step 2: look at the teammates' `ElevatorHttpServer` and `Main`, so we don't build a second server. Keep the contract as it is for now (`boardingCount` stays, the brain just ignores it).

### PARKED (decide later, in this order)
1. **Weight-based capacity with no boarding count from the keypad.** Design is in the conversation notes: `Request.estimatedWeightKg` starts at a prior (~111 kg, from mean party 1.39 people x 80 kg), is overwritten at boarding from the sensor change; true weights stay in `Passenger`; departure load tracked in the Runner, count-only first; then a weight guard in `Search` replaces K=3; oracle run to measure the cost of not knowing counts. It also changes the contracts (`boardingCount` optional, `boarding[].count` gone, status carries weight, `needCount` mode unnecessary) and touches teammates, so ask them first.
2. **Non-immediate guidance + web app pivot** (section 1 above). Ask Spinellis before any commitment.
3. **Stats and experiments:** per-request records table, `Summary` (mean, median, p90, max), CSV output, one experiment function that takes all the hyperparameters, `minAbortPending`.

---

## 5. Crowded up-peak: wrong-car boarding and a non-immediate lobby (found 2026-11-13, NOT for the 26 Nov demo)

The problem:
- In a crowded up-peak, everyone at the lobby has been assigned a car (eager commitment). When a car opens its doors, a waiting person cannot tell whether it is the car assigned to them for this pass or for a later one.
- Making people wait at the keypad until the brain shows a car letter does not fix it, because of the keypad queue (one person at a time per keypad).
- So people board the wrong car, and nobody knows if they will be dropped off correctly.

Earlier rule (from the action queue, "Same-floor, same-car board both at once"): if several parties wait for the same car on one floor, we expect them all to board. That was listed as a deferred refinement. As far as the notes show, it is NOT implemented. `Search` builds one stop per request, and nothing models people boarding a car that was not assigned to them. Check the code before relying on it.

Idea (to keep, not decide):
- Treat the lobby (floor 1) as special: non-immediate guidance there, with a big screen showing which car is boarding now. That is the physical workaround discussed at the very start.
- The mobile-app version covers this already, since the phone tells each person their car. Both variants have to work.
- It fits the `assign(request)` seam in `brain-async-plan.md`: for a non-immediate floor, `assign` returns nothing, and the request waits in a pool until a car pulls its stop. The mode could be a per-floor setting.

Open questions:
- How often does wrong-car boarding happen in a crowded up-peak? Measure it in the sim before designing anything (count first, as with overweight).
- What happens to a person who boards the wrong car: dropped at the wrong floor, re-requests, or the car's plan is updated to include them?
- How does this interact with the capacity limit and the overweight handling?

Order: after the connections work end to end (BrainCore, the HTTP layer, the replay), as an improvement on a stable base.

---

## 6. Optimisation ideas (for after the demo)

- **Rolling horizon.** Only the next few stops of a plan really matter, because the plan is re-searched on the next request anyway. Search exhaustively over the first k stops, complete the rest cheaply (insertion), and score the whole thing. This bounds search time regardless of the pending count.
- **Least laxity first.** Order the search's children by how little slack each request has left, so the first complete plan found (the one used if the search is cut off) is already a good one. This also helps pruning later.
- Compare both against brute force and against insertion-only, with the existing sweep, before choosing. RL/DQN stays parked; it would face the same horizon question and needs training.

---

## 7. Assignment ideas (2026-11-15, after must-board)

**Same-floor spreading.** When assigning, avoid an elevator that already has a pickup at the same floor, so many parties don't board one elevator at once.
- Trade-off: sharing a stop is also cheap (one stop instead of two), so a hard rule can make plans worse.
- Once must-board is in, the capacity check already rejects an elevator whose combined boarding at that floor would exceed K. Start with that.
- Then try a soft penalty in the insertion cost (a parameter, 0 = off) and compare in the sweep.

**Predictive assignment (eager commitment loses flexibility).**
- First MEASURE the loss: run the sim once with eager assignment and once with a "free reassignment" oracle (requests may move between elevators until pickup, i.e. non-immediate). The gap is the most any predictive rule could win. If it is small, stop there.
- Learning from finished runs is NOT leakage. Leakage is only using the current run's future requests at decision time. Training on outcomes of past simulated runs, then deciding from the current state only, is legitimate.
- Simplest learned version: cost = insertion delta + a few weighted features (elevator's pending count, its distance to the floor, load). Tune the weights by running sweeps (policy search). This is a small, explainable step.
- DQN would learn the same kind of value function. It would still face eager commitment, so it is not a shortcut around it; it is a bigger version of the step above.
- Non-immediate mode removes most of this problem by design.

---

## 8. Scenario creator app (after the presentation)

A separate app builds a scenario with all the generator's options (length, lambda knots, traffic type, seed, floors, party sizes, weights) and saves it to a file. The main app loads that file, so both modes (tree search, directional) can run on exactly the same passengers, and a few saved default scenarios can be offered to choose from.

For the 26 Nov demo: only the fixed demo list in `app/Main` (8 passengers within the first minute of a 2-minute run).

---

## 8. Scenario creator app (after the demo runs end to end)

A separate app where a scenario is built with all the customisable generator options and SAVED to a file. `app/Main` then loads that file instead of the hard-coded demo list, so both modes (search, directional) can be run on exactly the same scenario. Until then `app/Main` uses only the hard-coded 8-passenger demo.

---

## 9. Utilisation ρ as a load setting (parked 2026-11-25)

ρ = λ / (c·μ): arrival rate over the total service rate (c cars, μ parties one car serves per minute). Below 1 the queue stays bounded; at or above 1 it grows for the whole rush, whatever the dispatcher does.

- Rough reading of the 40-floor sweep: one car serves about 3 parties per minute. Not measured properly.
- The heavy tower rush (λ up to 20/min, about 2.7 rides per party) put each sector at ρ ≈ 0.9 on average, the middle sectors probably above 1.
- Possible uses: a peak-ρ warning in the scenario creator, a λ sweep per building to measure μ, and picking demo or stats loads by ρ (e.g. 0.5, 0.8, 1.1) instead of by raw λ.
- μ depends on stop sharing and trip length, so ρ = 1 is a rough threshold, not an exact line.

---

## 10. Whole-trip statistics across sectors (parked 2026-11-30, removed from the code)

The tower's dispatchers are judged per sector, on single rides; that is the modelling. Statistics for a passenger's WHOLE trip (all rides, transfers included) were built and then removed, because nothing optimises them. Possibly revisit for non-immediate dispatch, where the building routes a trip end to end and trip-level service becomes the real target.

What it was, so it can be rebuilt:
- Only the passenger side can compute it: a sector brain doesn't know that `S2 r-00001` and `S1 r-00002` are the same person (by design).
- KeypadFeeder kept per passenger: total wait = sum of each ride's pickup wait; trip = first keypad press -> drop-off at the final floor; number of rides. Maps keyed by Passenger (ConcurrentHashMap, written by the passenger threads).
- Runner kept the same as `trueWaits` (merged across rides, measured from when the party reached each keypad) and `trueJourneys` (final drop-off minus first press), keyed by the party's first request id; exposed as `getTripResult()`.
- Main printed a "Trips with transfers (information only)" section: `p03  100 -> 10  3 rides  wait 62.0 s  trip 221.0 s`.
- Check used: for demo-tower, ride journeys added up to the trip (100 -> 10: 70.0 + 98.0 + 53.0 = 221.0; waits 31 + 31 + 0 = 62).
- Also removed: the feeder's list of booked rides (sector, request id, floors), used only to print each ride with its floors. If per-ride rows with floors are wanted again, better to have BrainServer.results() return each request's floors.

---

## 11. Built-in demo scenarios live with the scenario planner (parked 2026-11-30)

The demo passenger lists are hard-coded in `app/Main` (`demoScenario()`, `towerDemoScenario()`) and duplicated as `scenarios/demo-small.json` / `demo-tower.json`. They belong with the scenario planner, as built-in scenarios that can't be deleted and are the default when nothing is given.

Likely shape:
- Ship them inside the jar: `src/main/resources/scenarios/demo-small.json`, `demo-tower.json` (one per building if wanted). Read with `getResourceAsStream`, so they are always there and the user can't delete or edit them.
- `ScenarioFile.load(...)`: a name like `demo-small` loads the built-in one; a path loads a user file from `scenarios/`.
- `Main` with no arguments runs the default built-in demo; `Main TOWER` runs that building's built-in demo. Then delete the two lists and the fixed 2-minute length from `Main`.
- The creator (and later the GUI) lists built-ins first, marked as such, then the user's saved scenarios; it refuses to overwrite a built-in name.

Note (2026-12-03, the coordinator) on the rolling horizon in section 6: search exhaustively over the first stops only and don't care much about the later ones, because new requests will probably change those anyway. To VERIFY first with the stats harness: how often does the tail of a plan survive until the car actually reaches it?

---

## 6b. Joint (whole-sector) search: counts and the decomposition (2026-12-03)

Symbols: n cars, r uncommitted (waiting) requests (pickup + drop-off, any car), b_c on board car c (drop-off only, committed), r_c = waiting requests a split gives car c, m_c = 2 r_c + b_c stops.

- Orders for one car: (2 r_c + b_c)! / 2^{r_c}   (each waiting pair keeps pickup before drop-off: halve once per pair)
- Full joint count:  N_full = SUM over splits (r_1+...+r_n = r) of  [ r!/(r_1!...r_n!) ] * PRODUCT over cars of (2 r_c + b_c)!/2^{r_c}
  - stars and bars lists the size splits: C(r+n-1, n-1) when a car may get 0; the multinomial counts which requests per split; summed, the multinomials give n^r.
  - AND multiplies (product over cars), OR adds (sum over splits).
  - Check: n=2, r=3, b=0 -> 90 + 18 + 18 + 90 = 216.
- Horizon l (each car fixes its next l stops): N_horizon <= same sum with m_c!/(m_c - l)! per car; the learned cost-to-go scores the rest. Capacity and same-floor stops only lower the counts.
- Decomposition (exact): total wait is a sum over passengers and each rides one car, so for a fixed split the best plan = each car's best route chosen separately (product -> sum).
  Memoize: best route cost per (car, subset of waiting requests) computed ONCE (n * 2^r route searches), then pick the best split from stored costs with a DP over subsets (~ n * 3^r). Same idea as the travel table: the answer depends only on a small key, so store it under that key.
  Example 4 cars, 5 waiting: ~706,000 full plans (~2.8M car-route gradings) vs ~508,000 car-route gradings.
- Cuts, in order: decomposition + memo (exact) -> branch and bound (exact) -> horizon l, only each request's 2 cheapest cars (measure vs exact) -> learned tail.
- Training/benchmark runs: no time cap, run every search to completion (fixedSearchSeconds keeps simulated times right); still log real search ms per decision.

---

## 12. Building visual: elevators moving up and down (for the GUI team, 2026-12-03)

Wanted: a view of the building (floors, sectors in the tower) with each car moving between floors and its doors opening, live during a run (and ideally replayable afterwards).

What exists to drive it:
- `devices/elevator/DoorListener`: `doorsOpened(car, floor)`, building floor numbers. Passed to every `ElevatorController` (Main passes the DoorBoard today).
- `events.jsonl` / `events-N.jsonl`: timestamped requests and handed-out destinations per sector, enough for a replay.
- `Building`: floors, sectors (`sectorMin`, `sectorFloors`), cars per sector, car ids A1..D5.

Missing for smooth movement: the moment a car LEAVES and how long the trip takes. Small extension: grow DoorListener into an ElevatorListener with
  `departed(car, fromFloor, toFloor, travelSeconds)`, `doorsOpened(car, floor)`, `doorsClosed(car, floor)`
(ElevatorController already knows all three: it computes travelTime before sleeping). The GUI then interpolates the car's position between from and to over travelSeconds. Several listeners (DoorBoard + GUI) can be supported with a list, or one listener that forwards to both.

---

## 13. Pickup-focused objective for the joint search (parked 2026-12-03)

The joint (whole-sector) search first uses delivery: each car's route minimises its delivery mean, and splits are compared by the SUM of the cars' delivery totals (means can't be added across cars; within one car mean and total pick the same route).

Idea for later: score mainly on pickup (what passengers feel at the landing). Problem: with pickup only, drop-offs cost nothing, so riders can be carried around until capacity (K = 3) forces a drop-off. Options to try against the delivery version:
- pickup total + a small weight on delivery
- pickup only + a rule (e.g. a rider may not be passed over at their floor more than once)
- the "promoting" rule: weight a request by how long it has already waited (fixed per search, so it still fits the memo table); deadline/percentile rules only as a check outside the table
Measure p90 and max wait and journey in the stats harness for each.

---

## 14. Foresight benchmark: gap to the best hindsight plan (parked 2026-12-07)

See non-immediate-findings.md. Idea: separate foresightOptimalRoute, offline plan with release times in Evaluator, built by large neighbourhood search seeded with immediate's plan (reusing the exact search on small subproblems), plus a lower bound, validated against exact on tiny instances. Literature: offline dial-a-ride (exact up to about 30-55 requests, heuristics beyond), competitive ratio against a clairvoyant solver, Nikovski and Brand 2003, arXiv 1212.2499. Needs first: measure mu per building with immediate only, rerun by rho on 60-90 min scenarios, UP_PEAK as well as MIXED. Decided: no solver dependency for now; own package, kept out of BrainCore.


---

## 15. Lambda chart in the scenario creator GUI (parked 2026-12-08)

Told the GUI team: cap the chart at 50 (most aggressive value). Parked refinements: per-building axis cap at about 2x saturation (SMALL 10, MEDIUM 20, TOWER 40); auto-scale to the highest knot within the cap; don't block larger values, clip and label them with an overload warning; shaded zones calm/busy/overload from rough MIXED saturation (SMALL ~4, MEDIUM ~8, TOWER ~15-20 parties/min; TOWER and UP_PEAK not measured). Ties to section 9 (rho).


---

## 16. Next exact speedup and a start-floor experiment (parked 2026-12-14)

the coordinator's observation: the rest of a route depends only on (floor, who waits, who is inside); not on the time (every remaining delivery is clock + travel, so the best tail order is the same, its total just shifts by clock x people left). Memo per state = Held-Karp style DP (see 6b), exact, combines with the branch and bound now in Search. Experiment: random request sets solved exactly from every start floor; how many first stops change, from which stop on the orders agree - deep the full search is worth. Non-exact option: limit direction reversals (good routes on a line rarely turn back much).


---

## 17. Statistics, experiments and checks (parked 2026-12-17, after the first lobby-queue rows)

Findings so far (lobby queue, 3-request cap): failures gone (MEDIUM UP_PEAK 8/min finished, 20/20 used to livelock; seed-1 rows only), but mean wait up at saturation (MEDIUM 6/min: wait 86 - s, ride 64 - s; journey = wait + ride). Hypothesis: cap 3 is stricter than the real limit (630 kg is about 5.7 average parties).

- Cap sweep with the lobby queue: requests(3), (4), (5), maybe weight rule at 90%; looser rule only at lobbies (they are ordered anyway). Does extra capacity pay at heavy loads without longer worst waits?
- CompareRules extras: percentile columns (median, p90, p95, p99 for wait and journey), mean ride time (journey - wait), optional per-ride dump file (one row per ride) for histograms and cumulative curves.
- Plots in Python (matplotlib), outside the repo: paired differences, boxplots, cumulative curves per load.
- Split BrainCore overdueSearches into late vs noPlan (null result); today the counter mixes them.
- Indicators that a scenario exceeds the building: saturation warning from rho, pending-request backlog size, search hitting its cap, waits growing through the run (not steady). Ties to section 9.
- Results are noisy run to run (real search time is charged): max values vary a lot (SMALL 4/min max journey 251 s vs 432 s, same seed); only paired means over 20 seeds are stable.
- Re-press after a step-out gets a NEW request time, so it goes to the back of the lobby line; a real queue would keep its place.
- Search speed in overload (cap hit constantly): Held-Karp memo (section 16), planning horizon.
- Live mode: lobby queue and overweight handling not modelled (live passengers board at their car's first door opening); needs the load sensor, flags on the GET, refusals in trips.csv.
- A config in Main that runs many combinations of the system (buildings, modes, rules, options) as a smoke test that nothing crashes.


---

## 17. Parked after the first lobby-queue runs (2026-12-17). NOTHING of this is built yet.

Observed (compare-lobby.csv / compare-lobbyonly.csv, UP_PEAK, 1-2 seeds so far):
- Booked lobby queue: every run finished (ok), incl. MEDIUM 8/min that livelocked 20/20 without it. Step-outs ~0.
- Cost at saturation: mean wait up (MEDIUM 6/min seed 1: wait 86 -> 133 s, journey 150 -> 188 s), ride time (journey - wait)
  slightly down (64 -> 55 s). Reason (not measured): the cap of 3 parties is stricter than the real weight limit
  (630 kg ~ 5.7 average parties; 80% ~ 4.5).
- Same setting twice gave the same mean journey (106.15 vs 106.46 s) but very different max (251 vs 432 s): real-time search
  charging makes single runs noisy; means over 20 paired seeds are fine, maxima stay noisy.
- In overload (SMALL 5/min, MEDIUM 8/min) the search sits at its 1 s cap (e.g. 366 of 373 real seconds searching):
  next bottleneck there = search time -> section 16 (memo / horizon).

Ideas, to do AFTER the review of the code written so far:
1. Cap sweep with the lobby queue on: requests(3) / (4) / (5) and weight rule at ~90%. Looser rule at lobbies, since the
   queue already imposes order and the doors' weight check + overload memory catch the rare overload.
2. More statistics in CompareRules: percentile columns (median, p90, p95, p99) of wait and journey, mean ride time
   (journey - wait), per-passenger dump (one row per ride) for chosen settings, so distributions can be plotted.
3. Plots with Python (matplotlib, outside the repo): per load paired differences, boxplots, cumulative curves.
   Java options exist (JFreeChart / XChart) but would add a dependency.
4. Indicator that a scenario exceeds the building's capacity (rho from section 9; flag runs where waits grow without
   bound, e.g. final backlog, search at its cap, mean wait above a threshold), shown in the creator and in results.
5. Split BrainCore's overdueSearches into lateSearches and noPlan (the counter adds up both: next event before the search
   ended, OR the search returned no plan). Needed to read the column correctly.
6. A config/launcher in Main that runs many combinations (building x mode x rule x lobby queue x traffic) as a smoke test
   that nothing crashes.
7. A re-pressing (refused) party loses its place in the lobby line (the brain sees a new, later request): decide whether
   it should keep its original turn.
8. A Spinellis findings doc: non-immediate study, weight rule vs request cap, lobby queue; honest negative results.

DECISION (2026-12-17): no paired comparison against the old no-queue behaviour. It livelocked at every heavy load; it
is not a baseline. The booked lobby queue IS the baseline from now on (compare-lobbyonly.csv, 20 seeds, UP_PEAK,
SMALL 3/4/5 and MEDIUM 4/6/8 per minute). Improvements (cap sweep, looser rule at lobbies, search speed in overload)
are judged against those numbers.

## 18. Capacity observations and experiments (parked 2026-12-18; nothing built)

From the 20-seed lobby baseline (SPECS/lobby-queue-baseline.md):
- Sustained limit in the lobby rush: SMALL about 4 parties/min, MEDIUM about 6 (8 is overload: 10-minute waits).
  Service rate per car about 2 (SMALL) and 1.6 (MEDIUM) parties/min: feeds section 9 (rho).
- Back-of-envelope (not measured): MEDIUM lobby round trip ~130 s (8 s door, ~45 s up, 2 extra stops, ~45 s down);
  4 cars x 3 parties / 130 s = ~5.5/min. So the limit is mostly physics + the 3-party cap, and rises with the cap.

Experiments to run after the code review:
1. Cap sweep with the lobby queue (see section 17 item 1): the limit should move with the cap.
2. Tower under the lobby rush (Runner with Building.TOWER, UP_PEAK, several rates). Prediction: sector 0 is the
   bottleneck (everyone starts at floor 1; ~80% only ride to floor 40, so many share one stop and sector 0 may beat a
   MEDIUM building at the same rate); sector 1 sees ~80% of the load at its transfer lobby, sector 2 less, ...
3. Peak shapes (non-constant rate through knots): ramp up, hold, ramp down. Measure the worst wait, the backlog at the
   end of the peak and the time to drain: how large and how long a peak a building can absorb. The constant-rate hour
   used so far is the harshest case.

## 19. Uneven sectors: cars per sector sized by expected traffic (parked 2026-12-18; far ahead, only an idea)
the coordinator: in the tower, sector 0 carries everyone in the morning rush and the upper sectors only those going up through
them (via the sky lobbies), so the number of cars could shrink with height instead of being 4 in every sector.
- Today: Building.TOWER = 200 floors, 20 cars, 4 per sector (carsPerSector() = cars / sectorCount()).
- To do it: cars per sector as a list (e.g. 6, 5, 4, 3, 2) and a way to derive it: expected traffic through each sector
  (population above it, rate of arrivals), handling capacity per car (round trip time x cap), a target such as
  "peak demand = X% of the population in 5 minutes". Needs the tower experiment (section 18 item 2) first.
- Note: the number of cars a building needs depends on its population and its traffic, not on its floor count alone.

## 20. Learn each party's weight from the reading differences (the coordinator's idea, parked 2026-12-18; nothing built)
Today (weight rule only, retired): LoadReading.share() splits the total reading equally over everyone the brain thinks is
inside. Better: a reading after every stop gives each boarder's weight exactly.
- Parties x, y, z boarded at different stops: weight of the party that boarded at a stop = reading after it - reading before.
  z = a - b (a = x+y+z, b = x+y); next stop, v boards and z leaves: v = (c - b) where c is the new reading.
- Several parties boarding at the SAME stop: only their sum is known (an equal split inside the group only).
- Boarding and leaving at the same stop: boarder = change in reading + weight of the one who left (known from before).
  Only two unknown parties at one stop stay blurred.
- Ghosts (refused parties still counted inside): the group's total is right, the split inside the group is not.
- Helps: predicting the load at later stops of a plan (what stays inside after someone leaves).
  Does NOT help: the reservation for parties not yet picked up (the main cost of the weight rule).
- Second step: every observed single-party weight is a sample. Keep a running mean and spread and use them instead of the
  generator's borrowed distribution (LoadModel table): the brain learns the real distribution, as a real building would.
- Hook already exists: Request.knownKg is used by LoadModel.fits. Change: set it in BrainCore.recordReading from the
  reading difference, and prefer it over LoadReading.share().
- Needs a reading at every stop. Live elevators have none; their elevators report currentWeightKg in the status call,
  so a brain acting as their central system could poll it (interop ledger C3/C4).
- Default 3-request rule needs none of this.

(Added to section 20, 2026-12-18) LoadModel.buildTable gets the k-party weight quantiles by simulation (20,000 draws per k).
An exact calculation exists: N = number of people in k parties (convolution of the party-size distribution 0.70/0.21/0.09),
given N the weight is normal(80 N, 12^2 N), so P(T <= t) = sum_n P(N=n) Phi((t - 80 n) / (12 sqrt(n))), quantile by bisection.
analysis/analytic_quantiles.py checks it: the simulation is within 0-5 kg of exact (sampling noise). If the weight rule
returns, or the distribution is learned online (the idea above), use the formula with a learned mean and spread.

## 21. No second overload for the same party: headroom by known weight (the coordinator, parked 2026-12-18; nothing built)
Problem: the overload-floor memory (Capacity.allows, last loop) only waits until the riders who were inside at the overload
have left. That is a proxy, not a guarantee: the refused party can come back with a different, heavier set of riders and be
refused again. the coordinator: the overload is the accumulated weight, so the refused party must get enough headroom next time.
1. Measure first: add a counter "parties refused more than once" (Runner/CompareRules). Baseline step-outs are only
   0.1-1.2 per hour, so repeats may already be ~0.
2. If it matters, weighted slots: the 3-party cap counts each party as 1 slot, but a party with a known weight counts
   ceil(kg / (rated / cap)) slots (630 / 3 = 210 kg per slot). The refused party's weight = peak kg - kg after the step-out
   (BrainCore already keeps it as steppedOutKg and sets Request.knownKg when attachSteppedOutWeight is on, but the
   request-cap branch of LoadModel.fits ignores weights). Change: LoadModel.fits (+ the rated load in the request model).
3. Limits: only a guarantee in expectation (other riders can still be heavier than a slot); the match of the refused party
   is a guess (same floor, a destination of someone inside, within 30 s): a wrong match costs one party an extra slot.
   A certain guarantee needs the riders' weights (section 20) or an empty car.

## 22. Retest the weight rule under the lobby queue, and with heavier traffic (the coordinator, parked 2026-12-18; nothing built)
Why: the first rules comparison (SPECS/overweight-rules-findings.md) only counted pairs where BOTH rules finished. At the
heaviest lobby-rush loads the old pile-up livelocked every rule (MEDIUM 8/min: 0 pairs, 6/min: 15 of 20), so the weight rule
was never fairly tested where it should help most. With the lobby queue those runs finish.
Experiment (after the code review; a CompareRules preset):
1. Lobby queue on, UP_PEAK, SMALL 3-5 and MEDIUM 4-8 per minute: requests(3) against weight rule 90 / 95 / 99 %, with and
   without +kg (and with the weighted slots of section 21 for the cap rule). 20 paired seeds.
2. Heavier traffic: generator options for bigger groups (up to 4-5 people), a heavier mean weight, or a smaller rating.
   The 3-party cap only fails when parties are heavy enough to overfill a car; with 1-3 people at ~80 kg it rarely does.
Note: the refused party's known weight already replaces the 99% estimate in the weight rule (LoadModel.fits); the 3-party
cap needs the weighted-slot rule of section 21 to use it. "Statistically guaranteed" would be too strong: it lowers the
chance of a second refusal, it does not remove it.

## Weighted slots result and decision (compare-slots.csv, 20 seeds)
- Journey time vs base: SMALL 4/min 0.00 s, SMALL 5/min +1.14 s (+-2.13), MEDIUM 6/min +1.79 s (+-3.72). No measurable cost.
- About 0.4 step-outs per run; repeatRefusals was 0 in all 120 runs (base too), so the run cannot show the rule "enforcing" anything.
- Decision (the coordinator): on by default. LoadModel.DEFAULT = requests(3, 630), BrainCore and Runner attachSteppedOutWeight = true.
  CompareRules presets requests3 / base / lobby / nolobby still pass false explicitly, so old runs stay reproducible.
- Still to test: heavy loads or a forced repeated-refusal case (a unit test with a heavy party), see 22.
