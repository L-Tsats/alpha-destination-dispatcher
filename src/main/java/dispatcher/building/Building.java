package dispatcher.building;

public enum Building {
    SMALL(20, 2),
    MEDIUM(40, 4),
    TOWER(200, 20);

    private final int floors;
    private final int cars;
    private static final int SECTOR_SIZE = 40;

    Building(int floors, int cars) {
        this.floors = floors;
        this.cars = cars;
    }

    public int floors() { return floors; }
    public int cars() { return cars; }
    public static int SECTOR_SIZE() { return SECTOR_SIZE; }

    // ---------- sectors (only the 200-floor TOWER has more than one) ----------
    // Sectors share their boundary floors: 1-40, 40-80, 80-120, 120-160, 160-200

    public int sectorCount() { return this == TOWER ? floors / SECTOR_SIZE : 1; }
    public int carsPerSector() { return cars / sectorCount(); }

    // Lowest floor of a sector (global numbering)
    public int sectorMin(int sector) { return sector == 0 ? 1 : sector * SECTOR_SIZE; }

    // How many floors the sector's brain sees (40 for the first tower sector, 41 for the rest)
    public int sectorFloors(int sector) {
        return sectorCount() == 1 ? floors : (sector + 1) * SECTOR_SIZE - sectorMin(sector) + 1;
    }

    // Which sector carries a trip that starts on `from` and goes toward `to`.
    // On a boundary floor (40, 80, ...) going up means the sector above.
    public static int sectorOf(int nFloors, int from, int to) {
        if (nFloors != 200) return 0;
        if (from % SECTOR_SIZE == 0 && to > from) return from / SECTOR_SIZE;
        return (from - 1) / SECTOR_SIZE;
    }

    // Where a passenger on `from` who wants `to` rides next: `to` itself if this sector reaches it,
    // otherwise the sector's boundary floor in that direction (the transfer floor).
    // 5 -> 90 gives 40, then 40 -> 90 gives 80, then 80 -> 90 gives 90.
    public static int nextHop(int nFloors, int from, int to) {
        if (nFloors != 200) return to;
        int sector = sectorOf(nFloors, from, to);
        int min = sector == 0 ? 1 : sector * SECTOR_SIZE;
        int max = (sector + 1) * SECTOR_SIZE;
        if (to >= min && to <= max) return to;
        return to > from ? max : min;
    }

    // Global floor (1-200 on a tower) -> the sector brain's floor (1-40 in each sector), and back
    public static int toLocal(int globalFloor, int sector) {
        return sector == 0 ? globalFloor : globalFloor - sector * SECTOR_SIZE + 1;
    }
    public static int toGlobal(int localFloor, int sector) {
        return sector == 0 ? localFloor : localFloor + sector * SECTOR_SIZE - 1;
    }

    // Each sector's brain listens on the first brain's port + sector:
    // "http://localhost:8080" -> sector 2 -> "http://localhost:8082"
    public static String sectorUrl(String firstBrainUrl, int sector) {
        int colon = firstBrainUrl.lastIndexOf(':');
        int port = Integer.parseInt(firstBrainUrl.substring(colon + 1));
        return firstBrainUrl.substring(0, colon + 1) + (port + sector);
    }

    // Turn the string into the building classifier
    public static Building parse(String name) {
        return valueOf(name.trim().toUpperCase());
    }

}
