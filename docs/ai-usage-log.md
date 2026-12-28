# AI usage log

The course asks for AI trailers in every commit (AI-Tool, AI-Model, AI-Task, AI-Prompt-n, AI-Tokens, AI-Role).
We learned about that rule late, so the commits made before it don't have them. This log records the AI's part
per commit instead. New entries are written when the commit is made.

- AI tool: Kiro IDE (coding agent). Model: Claude (Anthropic), picked by the IDE's "Auto" setting.
- Full prompts and answers: `chat_histories/`, one file per team member. Tool calls (file reads, edits,
  commands) aren't shown; personal messages and Java study outside the project were removed.
- The coordinator reviewed every AI-written line after it was written, and corrected the AI's mistakes when he found them.
  He kept review notes in his own project notes (not in the repo), available on request.

| Commit | What | Who wrote it | Claude's role |
|---|---|---|---|
| c747827, d5e653b, a812569, ac8c098, a06f12e, 0a6e42c, 17c516f | Design docs, diagrams, SPECS notes, learning exercises, task lists | Claude | wrote the text; used by the coordinator for planning and keeping track of progress |
| 170fc40 | Maven setup with dependencies | The coordinator | none |
| b79bd50 | Traffic generation module | The coordinator | none |
| c564ecd | Elevator travel-times model | The coordinator | none |
| 16fbf88 | V1.0 brute-force tree search | The coordinator, with Claude's help | helped design the data structure |
| f93be39 | Constraint checking in the search | The coordinator | none |
| 04b9838 | Plain-search 1-car DES dispatcher | Claude and the coordinator | wrote most of it; the coordinator wrote parts and reviewed the rest |
| 8117d69 | Search deadline, abort fallback, runner stats | Claude, reviewed by the coordinator | wrote the code |
| d249f95 | Multi-car sim | The coordinator, mostly | small parts |
| ef44471 | Assign cars by insertion cost (greedy kept as a switch) | The coordinator, mostly | small parts |
| ba0ac4e | Code moved into api, devices, dispatch.brain and app packages (no logic changes) | Claude, structure by the coordinator | moved the files; the coordinator chose the package layout |
| b5d5529 | Dispatch decisions moved into BrainCore | Claude, reviewed by the coordinator | wrote the code |
| b7a27af | BrainServer (requests and next-destination endpoints) | Claude, reviewed by the coordinator | wrote the code, based on a team member's HTTP code |
| eb9bfb6 | Long polling on next-destination | Claude, reviewed by the coordinator | wrote the code |
| 425cebd | Must-board rule (everyone at a visited floor boards) | Claude, design by the coordinator | wrote the code; the coordinator made the design choice |
| 946ee13 | app/Main starts BrainServer on 8080 | Claude, reviewed by the coordinator | wrote the code |
| a6d352e | Count overweight departures in the sim | The coordinator | none |
| fa70a61 | Overweight handling in the sim (step-out and re-request rules) | The coordinator | none |
| 03bae9e | Fixed Keypad main | Claude, reviewed by the coordinator | wrote the fix |
| af159d2 | Fixed BrainServer structure for the Keypad | Claude, reviewed by the coordinator | wrote the fix |
| 7f5369f | BrainApiClient returns null at HTTP 204 | Claude, reviewed by the coordinator | wrote the fix |
| e68ba9d | Fixed 8 s dwell in one place (timing/Dwell) | The coordinator | none (later replaced by the physics profiles) |
| 3200378 | Full HTTP sim on the demo scenario | Claude, reviewed by the coordinator | wrote the code |
| e089bbf | Minor naming fixes | Claude, reviewed by the coordinator | wrote the fixes |
| bba1453 | Shorter demo scenario run with timestamps | Claude, reviewed by the coordinator | wrote the code |
| 00205ff | Tower with 5 sector brains and transfers | The coordinator and Claude together | wrote code alongside the coordinator |
| 00205ff | Scenario files and scenario creator | Claude, design by the coordinator | implemented the coordinator's design; a team member verified it and built the GUI on it |
| 84a2149 | Non-immediate experiment, CompareModes, manual passengers, car panels, trips.csv | Claude, reviewed by the coordinator | wrote the code |
| e69a4d3 | Overweight handling, LoadModel, CompareRules | Claude, reviewed by the coordinator | wrote most of the code and tests from the coordinator's design |
| 963652e | Lobby queue and weights in the live run, LiveSystem, protocol docs | Claude, reviewed by the coordinator | wrote most of the code, tests and docs |
| e45393c | Buildings as data, REST contract interop, push mode, CentralMain / ElevatorMain / KeypadMain | Claude, heavy | wrote nearly all of it; the coordinator chose the design (simplest model that works with the contract) |
| a20b0cd | EvaluationMain (REST evaluation program) | The coordinator | hints and review; wrote the option parsing and `printStats` |

Only the coordinator's commits are listed; merges and file cleanups are left out. Teammates log their own commits.

## Tests

Claude wrote nearly all the unit tests by itself: the coordinator said what to test, Claude wrote the test code.

## Cost

Kiro counts usage in credits, not tokens, so token counts by type aren't available. The numbers below come
from the usage records in the coordinator's exported chat, counting only the project prompts (the ones in his chat
history file), from 5 October to 26 December 2026. Price: Kiro's plan at 40 euros for 2000 credits a month, so 0.02 euros per credit.

| Month | Credits | Euros |
|---|---|---|
| October 2026 | 892 | 17.8 |
| November 2026 | 1 043 | 20.9 |
| December 2026 | 1 006 | 20.1 |
| **Total** | **2 941** | **58.8** |

Not counted above: 276 credits (5.5 euros) on drafts that were interrupted and sent again at once with more
text, before their answer was read. The rest of the plan's credits went on other work, not this project.

The other team members used only the free AI tools offered by the university.

Most of the cost went on formulating the problem (search, capacity, sectors, interop) and on planning and
support during the project, not only on writing code.

## Energy

The 2 941 credits came from 3 412 model requests (each step of the agent is one request). Published estimates
for one request range from about 0.3 Wh for a short chat query ([Epoch AI](https://epoch.ai/gradient-updates/how-much-energy-does-chatgpt-use))
to about 2.9 Wh on average when long tasks are included (OpenAI's figure, as reported by
[TechJournal](https://techjournal.org/how-much-energy-does-chatgpt-use)). An agent's requests carry long
context (whole source files), so they are nearer the high end.

Estimate: between 1 kWh (3 412 × 0.3 Wh) and 10 kWh (3 412 × 2.9 Wh), most likely a few kWh. That's about
what a household fridge uses in a few days. Model training and building the data centres are not included.

## Human value added

Claude wrote much of the code; the design of the system is the coordinator's. The numbers in brackets are prompt numbers
in `chat_histories/t8250148.md`, where each idea first appears.

**Design and research choices (the coordinator):**
- Destination dispatch with a tree search over each car's stops, later the branch-and-bound / MCTS-style search
  (the idea: [389]).
- The building in stages: one car, then a realistic 4 cars / 40 floors, then the 20-car / 200-floor tower split
  into sectors with transfer floors, and the sector logic ([266]–[278], [379]).
- The study design: comparing two dispatch models (our search and the LOOK baseline) and against a theoretical best.
- The constraints: must-board, capacity by parties, weight rules for overload, lobby queues.
- Long polling for our elevators; keeping the simplest model that works with the other team's REST contract,
  after checking their code.
- Elevators that move with real physics (acceleration and doors), and passenger traffic generated as a
  non-homogeneous Poisson process (NHPP) from the scenario's curve.
- The GUI designs: the keypad and car panels, and the building view with the cars moving.
- Many parked ideas for later work: operational-research methods and further search optimisations.

**Code written by the coordinator:** traffic generation, the travel-times model, the first tree search and its
constraint checking, the overweight rules in the simulator, `EvaluationMain` (see the commit table above).

**Checking the AI:** every AI-written line was reviewed after it was written, and the mistakes found were fixed.

**Cost:** the coordinator kept the AI on one paid plan and the rest of the team on the university's free tools
(see Cost above).
