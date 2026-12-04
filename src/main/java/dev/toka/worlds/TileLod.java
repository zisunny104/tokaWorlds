package dev.toka.worlds;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Smaller pictures of a region file for a map zoomed far out: level L averages f×f blocks (f = 2^L, 1..3) into one pixel.
 * Body: 128 bytes, one bit per chunk (index bit i is byte i/8, bit i%8) set where the chunk is drawn, then (512/f)² RGB in rows;
 * pixels of chunks that are not drawn are 0, so nothing is blended across a missing chunk.
 */
final class TileLod {
    static final int MAX_LEVEL = 3, REGION = 512, MAP_BYTES = 128, KEPT = 1024;

    private record Held(String stamp, byte[] gzip) {}

    private final Map<String, Held> held = new LinkedHashMap<>(256, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Held> eldest) { return size() > KEPT; }
    };

    /** The level asked for, 0 for the original picture, or -1 for a value that is not allowed. */
    static int level(String asked) {
        if (asked == null || asked.isEmpty() || asked.equals("0")) return 0;
        if (asked.length() == 1 && asked.charAt(0) >= '1' && asked.charAt(0) <= '0' + MAX_LEVEL) return asked.charAt(0) - '0';
        return -1;
    }

    /** The gzipped body of a level for a region file in the current version, or null when it cannot be made yet. */
    byte[] get(TileCache cache, String world, int rx, int rz, int level, String stamp) throws IOException {
        String key = world + "/" + rx + "/" + rz + "/" + level;
        synchronized (held) {
            Held known = held.get(key);
            if (known != null && known.stamp.equals(stamp)) return known.gzip;
        }
        byte[] file = cache.stored(world, rx, rz);
        if (file == null) return null;
        byte[] made = gzip(shrink(file, level));
        // The file is only trusted when it did not change while it was read and shrunk.
        if (!stamp.equals(cache.stamp(world, rx, rz))) return made;
        synchronized (held) {
            held.put(key, new Held(stamp, made));
        }
        return made;
    }

    int size() {
        synchronized (held) { return held.size(); }
    }

    /** The body of a level from a region file (gzip of a count and tiles), not yet compressed. */
    static byte[] shrink(byte[] file, int level) throws IOException {
        int f = 1 << level, side = REGION / f;
        byte[] out = new byte[MAP_BYTES + side * side * 3];
        int per = 16 / f;
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(file)))) {
            byte[] tile = new byte[TileCache.TILE];
            for (int n = in.readInt(); n > 0; n--) {
                int index = in.readShort() & 0xffff;
                in.readFully(tile);
                out[index >> 3] |= (byte) (1 << (index & 7));
                int left = (index & 31) * per, top = (index >> 5) * per;
                for (int py = 0; py < per; py++)
                    for (int px = 0; px < per; px++) {
                        int r = 0, g = 0, b = 0;
                        for (int dy = 0; dy < f; dy++)
                            for (int dx = 0; dx < f; dx++) {
                                int at = ((py * f + dy) * 16 + px * f + dx) * 3;
                                r += tile[at] & 0xff;
                                g += tile[at + 1] & 0xff;
                                b += tile[at + 2] & 0xff;
                            }
                        int count = f * f, to = MAP_BYTES + ((top + py) * side + left + px) * 3;
                        out[to] = (byte) ((r + count / 2) / count);
                        out[to + 1] = (byte) ((g + count / 2) / count);
                        out[to + 2] = (byte) ((b + count / 2) / count);
                    }
            }
        }
        return out;
    }

    static byte[] gzip(byte[] body) throws IOException {
        var out = new ByteArrayOutputStream(body.length / 3 + 64);
        try (var zip = new GZIPOutputStream(out)) { zip.write(body); }
        return out.toByteArray();
    }
}
