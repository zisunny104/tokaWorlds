package dev.toka.worlds;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public class TileCacheTest {
    @Test public void tilesSurviveAReopenAndCanBeDropped() throws Exception {
        Path root = Files.createTempDirectory("tiles");
        byte[] tile = new byte[TileCache.TILE];
        tile[5] = 9;
        TileCache cache = new TileCache(root);
        cache.put("world", -1, 40, tile);
        cache.flush();
        TileCache again = new TileCache(root);
        assertArrayEquals(tile, again.get("world", -1, 40));
        assertNull(again.get("world", 0, 40));
        again.remove("world", -1, 40);
        again.flush();
        assertNull(new TileCache(root).get("world", -1, 40));
    }

    @Test public void rewriteMergesWithTheFileAndNothingIsDropped() throws Exception {
        Path root = Files.createTempDirectory("tiles");
        byte[] old = new byte[TileCache.TILE], fresh = new byte[TileCache.TILE], other = new byte[TileCache.TILE];
        old[0] = 1; fresh[0] = 2; other[0] = 3;
        TileCache first = new TileCache(root);
        first.put("w", 0, 0, old);
        first.put("w", 1, 0, old);
        first.flush();
        // A cache that loaded the region before a file with more tiles appeared (hand merge), then redraws one chunk.
        TileCache second = new TileCache(root);
        second.put("w", 0, 0, fresh);
        TileCache writer = new TileCache(root);
        writer.put("w", 2, 0, other);
        writer.flush();
        second.flush();
        TileCache check = new TileCache(root);
        assertArrayEquals(fresh, check.get("w", 0, 0));
        assertArrayEquals(old, check.get("w", 1, 0));
        assertArrayEquals(other, check.get("w", 2, 0));
    }
}
