package dev.toka.worlds;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class TileFolderTest {
    @Test public void movesTheSecondFolderBackAndKeepsTheFirst() throws Exception {
        Path data = Files.createTempDirectory("map");
        Files.createDirectories(data.resolve("map-cache"));
        Files.writeString(data.resolve("map-cache/mark"), "old");
        Files.createDirectories(data.resolve("map-cache2"));
        Files.writeString(data.resolve("map-cache2/mark"), "drawn");

        Path folder = TileCache.folder(data);

        assertEquals(data.resolve("map-cache"), folder);
        assertEquals("drawn", Files.readString(folder.resolve("mark")));
        assertEquals("old", Files.readString(data.resolve("map-cache-old/mark")));
        assertFalse(Files.exists(data.resolve("map-cache2")));
        // The next start finds nothing to do.
        assertEquals("drawn", Files.readString(TileCache.folder(data).resolve("mark")));
    }
}
