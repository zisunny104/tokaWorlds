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
}
