package dev.toka.worlds;

/** The part of the map an administrator asks to be drawn again from the page: a box of blocks, checked before anything is queued. */
record RefreshArea(int x1, int z1, int x2, int z2) {
    static final int MAX_CHUNKS = 1500;

    /** "x1,z1,x2,z2" in blocks, corners in any order; null when it is anything else. */
    static RefreshArea parse(String text) {
        if (text == null || !text.matches("-?[0-9]{1,8}(,-?[0-9]{1,8}){3}")) return null;
        String[] part = text.split(",");
        int a = Integer.parseInt(part[0]), b = Integer.parseInt(part[1]), c = Integer.parseInt(part[2]), d = Integer.parseInt(part[3]);
        return new RefreshArea(Math.min(a, c), Math.min(b, d), Math.max(a, c), Math.max(b, d));
    }

    /** How many chunks the box touches. */
    long chunks() { return ((long) (x2 >> 4) - (x1 >> 4) + 1) * ((long) (z2 >> 4) - (z1 >> 4) + 1); }

    boolean tooLarge() { return chunks() > MAX_CHUNKS; }
}
