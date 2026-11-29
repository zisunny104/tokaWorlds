package dev.toka.worlds;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ChunkIndexTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void aVersionKeyNamesItsChunk() {
        byte[] key = {-2, -1, -1, -1, 3, 0, 0, 0, ','};
        assertArrayEquals(new int[]{-2, 3}, ChunkIndex.versionKey(key, 0));
        assertNull(ChunkIndex.versionKey(key, 1));
        key[8] = '/';
        assertNull(ChunkIndex.versionKey(key, 0));
        byte[] nether = {1, 0, 0, 0, 2, 0, 0, 0, 1, 0, 0, 0, 'v'};
        assertArrayEquals(new int[]{1, 2}, ChunkIndex.versionKey(nether, 1));
    }

    @Test public void aRegionHeaderListsItsChunks() throws IOException {
        byte[] header = new byte[8192];
        header[(2 * 32 + 5) * 4 + 3] = 1;
        Files.write(folder.getRoot().toPath().resolve("r.-1.1.mca"), header);
        List<int[]> chunks = ChunkIndex.regions(folder.getRoot().toPath(), () -> true);
        assertEquals(1, chunks.size());
        assertArrayEquals(new int[]{-27, 34}, chunks.get(0));
    }

    @Test public void theNearestRegionComesFirst() {
        var chunks = new ArrayList<int[]>(List.of(new int[]{100, 0}, new int[]{3, 0}, new int[]{1, 0}));
        ChunkIndex.order(chunks, 0, 0);
        assertEquals(1, chunks.get(0)[0]);
        assertEquals(100, chunks.get(2)[0]);
    }
}
