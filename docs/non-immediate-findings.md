# Non-immediate dispatch: measured, not pursued (2026-12-07)

Personal notes. Not for the repo.

## Question
Is exact non-immediate dispatch (pool all WAITING requests, search every split over the cars, minimise
summed delivery mean, commit when a request is BOARDED) worth optimising, compared with immediate dispatch
(each request goes to one car on arrival)?

## Setup
- `dispatcher.experiments.CompareModes`, 20 seeds, same passengers in both modes (paired).
- SMALL and MEDIUM buildings, 10 and 30 minute scenarios, constant load of 1-12 passengers/minute.
- No search time cap, fixed simulated search cost 0.1 s per decision, real-time limit 300 s per run.
- A setting that timed out was skipped on later seeds (so borderline loads only have the early seeds).
- Analysis: `analysis/analyze_compare.py` (paired differences, t-based 95% CI, better/equal/worse counts).
- Data: `compare-modes.csv` in the repo folder (not committed). Keep a copy.

## Result: mean journey, immediate -> non-immediate (20 paired seeds)
| Setting | immediate mean | difference | 95% CI | better/equal/worse |
|---|---|---|---|---|
| SMALL 10 min, 2/min | 40.3 s | -0.9% | +-0.37 s | 8/10/2 |
| SMALL 10 min, 3/min | 51.8 s | -3.6% | +-1.11 s | 16/1/3 |
| SMALL 30 min, 2/min | 42.2 s | -2.8% | +-0.48 s | 17/0/3 |
| SMALL 30 min, 3/min | 56.5 s | -6.1% | +-1.00 s | 20/0/0 |
| MEDIUM 10 min, 2/min | 49.2 s | -0.3% | +-0.14 s | 4/16/0 |
| MEDIUM 30 min, 2/min | 46.4 s | -0.1% | +-0.13 s | 8/9/3 |

- 1/min: identical or within noise, in both buildings.
- Mean wait improves more than mean journey (7-11% at SMALL 3/min). The pickup objective is parked (section 13).
- Max journey and max wait: no reliable difference (CIs include zero). The early "fairness cost" was small-sample noise.

## Feasibility
- SMALL: non-immediate times out from 4/min on (10 min: only seeds 1-4 finished), and at 6/min in every run.
- MEDIUM: times out from 4/min (30 min) / 4-6/min (10 min).
- Even immediate times out at the top loads (MEDIUM 12/min, SMALL 30 min 6/min), because the per-car exact search
  explodes once a backlog builds. Those loads are overloaded anyway (max journeys 300-440 s).
- Single decisions took up to 55 s at SMALL 30 min 3/min (the setting with the biggest gain). Live use needs well under 1 s.

## Decision
Not pursued. Gains: nothing at MEDIUM (and the tower is 5 MEDIUM-like sectors), 3-6% at SMALL only, bought with
a search that is 100x too slow. Immediate mode stays the product. The code is still in BrainCore/Runner
(flag `nonImmediate`), off by default. Decide separately whether to keep or remove it.

## Why it can't do more (reasoning, not measured)
Each decision is optimal only for the requests known at that moment. Future requests are unknown, so the plan
is re-made as they come. The remaining gap to a perfect plan is the price of not knowing the future.
Next test: measure that gap (hindsight / clairvoyant plan), see below once designed.

## Caveats
- Tower sectors were not simulated; "MEDIUM-like" is an assumption (the tower has a busier top floor per sector).
- The loads where gains grow (above ~3/min SMALL) have no paired data: exact search cannot finish there.
- Borderline loads kept only the seeds that finished before the first timeout (selection toward easier seeds).
- `maxPending` in the CSV is per car, not pool size.

## Status update (same day): findings are PROVISIONAL, redo the comparison by utilisation
the coordinator questioned the sweep (10/30 min, small lambdas). Checked against the code:
- Building.SMALL = 20 floors / 2 cars, MEDIUM = 40 floors / 4 cars, TOWER sector = 40 floors / 4 cars (MEDIUM-like).
- lambda = party arrivals per minute for the WHOLE building (parties of 1-3, mean about 1.4 people), not per car.
- Only TrafficType.MIXED (uniform random from/to) was tested. UP_PEAK (lobby traffic) was not, and that is the case
  parked in section 5 as the one where a non-immediate lobby might matter.
- Same lambda means a different load per car in each building. Reading the max journeys (SMALL saturates around
  4/min, MEDIUM around 8/min) suggests about 2 parties/min per car under MIXED traffic (NOT measured; section 9 guessed 3).
  On that reading: rho = lambda / (2 x cars) gives SMALL 1,2,3,4,6 -> 0.25, 0.5, 0.75, 1.0, 1.5 and
  MEDIUM 2,4,6,8,12 -> 0.25, 0.5, 0.75, 1.0, 1.5.
- So the MEDIUM data we trust only covers rho <= 0.5, where SMALL also showed ~0-3%. MEDIUM at rho 0.75 timed out.
  "No gain at MEDIUM" is therefore NOT established. The conclusion that exact non-immediate is far too slow stands.
- 10-30 minute runs start with an empty building and include the drain at the end; 60-90 minutes is more sensible.
- At rho >= 1 a longer run only makes the backlog longer, so it measures overload, not a rush.
Next: measure mu per building with immediate dispatch only (cheap), then rerun by rho on 60-90 min scenarios,
with a rush shaped as lambda knots (calm -> ramp to rho about 0.9-1.0 -> calm) and with UP_PEAK as well as MIXED.
The hindsight benchmark also bounds the possible gain at loads where the exact version can't finish.
