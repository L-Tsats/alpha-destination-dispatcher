# Scenario creator: the building choice

What changed for the creator, and what its form needs to do. Nothing else in the creator changes.

## What the code now offers

- `Building` is a class, no longer an enum. `Building.SMALL`, `MEDIUM` and `TOWER` are still there.
- `Building.available()` returns the list for the drop-down: the three built-ins first, then every valid
  template found in `buildings/` (see `buildings/README.md`). `Building.values()` still returns only the three built-ins.
- `Building.custom(floors, elevators)` makes a one-sector building. It throws `IllegalArgumentException` with a plain
  message for numbers outside the limits: `Building.MIN_FLOORS`..`MAX_FLOORS` (3-200) and `MIN_CARS`..`MAX_CARS` (2-20).
- `toString()` of a building is its name, so a `JComboBox<Building>` shows it as is.
- `ScenarioFile.generate(name, building, ...)` is unchanged. The saved file now carries the building's full sector
  list, so a scenario made with a custom building opens anywhere, without the template file next to it.
  Old scenario files (only a building name) still open.

## What the form does

1. **Drop-down:** fill it from `Building.available()` and add one last entry, "Custom...".
2. **Custom:** when "Custom..." is selected, show two number fields (floors, elevators). On every change try
   `Building.custom(floors, elevators)`: if it works, use that building; if it throws, show the exception's message
   (it says what is wrong, e.g. "floors must be 3-200, not 2") and don't enable Save.
3. **Save:** pass the selected building (or the custom one) to `ScenarioFile.generate(...)` as before.
4. **Open:** `scenarioFile.building()` may not be in the drop-down (a custom or an unknown template):
   - one sector from floor 1 with F floors and K cars: select "Custom..." and put F and K in the two fields;
   - anything else: add it to the drop-down as an extra entry and select it.
5. Treat a building that fails to load as a failed Open (`ScenarioFile.load` throws `IOException` with a message).
