# AI usage log

The course asks for AI trailers in every commit (AI-Tool, AI-Model, AI-Task, AI-Prompt-n, AI-Tokens, AI-Role).
We learned about that rule late, so the commits made before it don't have them. This log records the AI's part
per commit instead. New entries are written when the commit is made.

- AI: Claude (Anthropic), used as a coding agent inside the IDE.
- Full prompts and answers: the exported chat sessions (to be delivered with the project).
- Lampis reviewed every AI-written line after it was written, and corrected the AI's mistakes when he found them.
  The review notes are in `SPECS/code-review-log.md`.

| Commit | What | Who wrote it | Claude's role |
|---|---|---|---|
| c747827, d5e653b, a812569, ac8c098, a06f12e, 0a6e42c, 17c516f | Design docs, diagrams, SPECS notes, learning exercises, task lists | Claude | wrote the text; used by Lampis for planning and keeping track of progress |
| 170fc40 | Maven setup with dependencies | Lampis | none |
| b79bd50 | Traffic generation module | Lampis | none |
| c564ecd | Elevator travel-times model | Lampis | none |
| 16fbf88 | V1.0 brute-force tree search | Lampis, with Claude's help | helped design the data structure |
| f93be39 | Constraint checking in the search | Lampis | none |
| 04b9838 | Plain-search 1-car DES dispatcher | Claude and Lampis | wrote most of it; Lampis wrote parts and reviewed the rest |
| 8117d69 | Search deadline, abort fallback, runner stats | Claude, reviewed by Lampis | wrote the code |
| d249f95 | Multi-car sim | Lampis, mostly | small parts |
| ef44471 | Assign cars by insertion cost (greedy kept as a switch) | Lampis, mostly | small parts |
| ba0ac4e | Code moved into api, devices, dispatch.brain and app packages (no logic changes) | Claude, structure by Lampis | moved the files; Lampis chose the package layout |
| b5d5529 | Dispatch decisions moved into BrainCore | Claude, reviewed by Lampis | wrote the code |
| b7a27af | BrainServer (requests and next-destination endpoints) | Claude, reviewed by Lampis | wrote the code, based on gtriad's HTTP code |
| eb9bfb6 | Long polling on next-destination | Claude, reviewed by Lampis | wrote the code |
| 425cebd | Must-board rule (everyone at a visited floor boards) | Claude, design by Lampis | wrote the code; Lampis made the design choice |
| 946ee13 | app/Main starts BrainServer on 8080 | Claude, reviewed by Lampis | wrote the code |
| a6d352e | Count overweight departures in the sim | Lampis | none |
| fa70a61 | Overweight handling in the sim (step-out and re-request rules) | Lampis | none |
| 03bae9e | Fixed Keypad main | Claude, reviewed by Lampis | wrote the fix |
| af159d2 | Fixed BrainServer structure for the Keypad | Claude, reviewed by Lampis | wrote the fix |
| 7f5369f | BrainApiClient returns null at HTTP 204 | Claude, reviewed by Lampis | wrote the fix |
| e68ba9d | Fixed 8 s dwell in one place (timing/Dwell) | Lampis | none (later replaced by the physics profiles) |
| 3200378 | Full HTTP sim on the demo scenario | Claude, reviewed by Lampis | wrote the code |
| e089bbf | Minor naming fixes | Claude, reviewed by Lampis | wrote the fixes |
| bba1453 | Shorter demo scenario run with timestamps | Claude, reviewed by Lampis | wrote the code |
| 00205ff | Tower with 5 sector brains and transfers | Lampis and Claude together | wrote code alongside Lampis |
| 00205ff | Scenario files and scenario creator | Claude, design by Lampis | implemented Lampis' design; PanagiotisPlat verified it and built the GUI on it |
| 84a2149 | Non-immediate experiment, CompareModes, manual passengers, car panels, trips.csv | Claude, reviewed by Lampis | wrote the code |
| e69a4d3 | Overweight handling, LoadModel, CompareRules | Claude, reviewed by Lampis | wrote most of the code and tests from Lampis' design |
| 963652e | Lobby queue and weights in the live run, LiveSystem, protocol docs | Claude, reviewed by Lampis | wrote most of the code, tests and docs |
| e45393c | Buildings as data, REST contract interop, push mode, CentralMain / ElevatorMain / KeypadMain | Claude, heavy | wrote nearly all of it; Lampis chose the design (simplest model that works with the contract) |
| a20b0cd | EvaluationMain (REST evaluation program) | Lampis | hints and review; wrote the option parsing and `printStats` |

Only Lampis' commits are listed; merges and file cleanups are left out. Teammates log their own commits.

## Tests

Claude wrote nearly all the unit tests by itself: Lampis said what to test, Claude wrote the test code.

## Cost

Exact token counts weren't recorded. Lampis' estimate: about 1000 credits in total, roughly 20 euros.
Most of it went on formulating the problem (search, capacity, sectors, interop) and on planning and support
during the project, not only on writing code.
