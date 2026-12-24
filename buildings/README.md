# Building templates

A building is a list of **sectors**. Each sector has its own brain and its own cars, and covers floors
`minFloor` to `maxFloor`. Neighbouring sectors **share one floor** (the transfer floor): a trip that leaves a
sector rides to the shared floor, and the passenger presses again there for the next sector.

To make a new building, copy a file in this folder, change the numbers, and save it as `NAME.json`:

```json
{
  "name": "MIDRISE",
  "sectors": [
    { "minFloor": 1,  "maxFloor": 30, "cars": 3 },
    { "minFloor": 30, "maxFloor": 60, "cars": 3 }
  ]
}
```

Rules (a file that breaks one is refused with a message saying which):
- the first sector starts on floor 1, and each next sector starts on the floor where the previous one ends;
- every sector has at least 2 floors and at least 1 car;
- 3 to 200 floors and 2 to 20 cars in all.

Using it, by name (letter case doesn't matter) or by path:

```
java -cp target\alpha-destination-dispatcher-1.0-SNAPSHOT.jar dispatcher.app.CentralMain --building MIDRISE
java -jar target\alpha-destination-dispatcher-1.0-SNAPSHOT.jar MIDRISE
```

Without a file, `--floors F --elevators K` (or `FxK`, e.g. `30x3`) makes the plain building of the REST
contract: one sector over all floors, no transfers. SMALL, MEDIUM and TOWER are built in.
