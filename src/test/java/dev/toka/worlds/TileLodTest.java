package dev.toka.worlds;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import org.junit.Test;

public class TileLodTest {
    /** A region file with the given chunks, every pixel of chunk (x,z) coloured by fill(x,z, pixel index). */
    private static byte[] file(int[][] chunks, int[] colour) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(chunks.length);
            for (int[] c : chunks) {
                out.writeShort(c[1] << 5 | c[0]);
                for (int i = 0; i < 256; i++) {
                    // Even columns carry the colour and odd columns are 0, so a 2×2 average is half of it.
                    boolean even = (i & 1) == 0;
                    for (int k = 0; k < 3; k++) out.writeByte(even ? colour[k] : 0);
                }
            }
        }
        return bytes.toByteArray();
    }

    @Test public void theLevelsAreOneToThreeAndNothingElse() {
        assertEquals(0, TileLod.level(null));
        assertEquals(0, TileLod.level("0"));
        assertEquals(1, TileLod.level("1"));
        assertEquals(3, TileLod.level("3"));
        assertEquals(-1, TileLod.level("4"));
        assertEquals(-1, TileLod.level("-1"));
        assertEquals(-1, TileLod.level("01"));
        assertEquals(-1, TileLod.level("x"));
    }

    @Test public void aLevelHasTheBitmapAndAveragedPixelsAndMissingChunksStayBlack() throws Exception {
        byte[] file = file(new int[][]{{0, 0}, {31, 31}}, new int[]{200, 100, 50});
        for (int level = 1; level <= 3; level++) {
            int f = 1 << level, side = 512 / f;
            byte[] body = TileLod.shrink(file, level);
            assertEquals(128 + side * side * 3, body.length);
            assertEquals(1, body[0] & 1);
            assertEquals(0x80, body[127] & 0xff);
            assertEquals(0, body[1]);
            // Chunk (0,0): the first f×f block holds f*f/2 coloured pixels of 200,100,50 and the rest 0.
            int expected = (200 * (f * f / 2) + f * f / 2) / (f * f);
            assertEquals(expected, body[128] & 0xff);
            // A chunk that is not drawn is not blended: its pixels are 0 right next to a drawn one.
            int next = 128 + (16 / f) * 3;
            assertEquals(0, body[next]);
            assertEquals(0, body[next + 1]);
        }
    }

    @Test public void aChangedFileIsShrunkAgainAndTheSameStampIsServedFromMemory() throws Exception {
        Path root = Files.createTempDirectory("lod");
        TileCache cache = new TileCache(root);
        byte[] tile = new byte[TileCache.TILE];
        java.util.Arrays.fill(tile, (byte) 80);
        cache.put("w", 0, 0, tile);
        cache.flush();
        var lods = new TileLod();
        String stamp = cache.stamp("w", 0, 0);
        byte[] first = lods.get(cache, "w", 0, 0, 2, stamp);
        assertEquals(1, lods.size());
        assertTrue(first == lods.get(cache, "w", 0, 0, 2, stamp));
        java.util.Arrays.fill(tile, (byte) 160);
        cache.put("w", 0, 0, tile);
        cache.flush();
        Files.setLastModifiedTime(root.resolve("w").resolve("0.0.bin"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        String changed = cache.stamp("w", 0, 0);
        assertTrue(!changed.equals(stamp));
        byte[] second = lods.get(cache, "w", 0, 0, 2, changed);
        java.io.DataInputStream in = new java.io.DataInputStream(new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(second)));
        byte[] body = in.readAllBytes();
        assertEquals(160, body[128] & 0xff);
        assertArrayEquals(TileLod.shrink(cache.stored("w", 0, 0), 2), body);
        assertEquals(null, lods.get(cache, "w", 5, 5, 1, "x"));
    }
}
