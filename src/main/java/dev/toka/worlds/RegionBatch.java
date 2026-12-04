package dev.toka.worlds;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The answer that carries many region pictures at once. Frame: int count, then per region int x, int z, int length
 * (-1 when there is no picture), short stamp length, the stamp (UTF-8, empty when the region has no file), and the body
 * (already gzip). The stamp tells the page which version it holds, so it can later ask only whether that changed.
 */
final class RegionBatch {
    static final int MAX = 64;

    record Entry(int x, int z, String stamp, byte[] body) {}

    private RegionBatch() {}

    /** "x,z;x,z;…" as places, or null when it is empty, too long or anything else. */
    static int[][] places(String list) {
        if (list == null || list.isEmpty()) return null;
        String[] asked = list.split(";", -1);
        if (asked.length > MAX) return null;
        int[][] out = new int[asked.length][];
        for (int i = 0; i < asked.length; i++) {
            out[i] = WebMap.chunk(asked[i]);
            if (out[i] == null) return null;
        }
        return out;
    }

    static byte[] frame(List<Entry> entries) throws IOException {
        var out = new ByteArrayOutputStream();
        var data = new DataOutputStream(out);
        data.writeInt(entries.size());
        for (Entry e : entries) {
            data.writeInt(e.x());
            data.writeInt(e.z());
            data.writeInt(e.body() == null ? -1 : e.body().length);
            byte[] stamp = (e.stamp() == null ? "" : e.stamp()).getBytes(StandardCharsets.UTF_8);
            data.writeShort(stamp.length);
            data.write(stamp);
            if (e.body() != null) data.write(e.body());
        }
        return out.toByteArray();
    }
}
