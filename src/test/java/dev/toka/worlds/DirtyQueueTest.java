package dev.toka.worlds;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public class DirtyQueueTest {
    @Test public void doublesAreOneAndOldestComesFirst() {
        var q = new DirtyQueue(100);
        q.add("w", 1, 2);
        q.add("w", 3, 4);
        q.add("w", 1, 2);
        assertEquals(2, q.size());
        var got = q.poll(1);
        assertEquals("1", got.get(0)[1]);
        assertEquals(1, q.size());
    }

    @Test public void areaTakesBothOrdersAndStopsWhenFull() {
        var q = new DirtyQueue(5);
        assertEquals(4, q.addArea("w", 1, 1, 0, 0));
        assertEquals(1, q.addArea("w", 10, 10, 12, 12));
        assertFalse(q.add("w", 99, 99));
        assertTrue(q.takeOverflow());
        assertFalse(q.takeOverflow());
    }

    @Test public void survivesARestartAndWorldNamesMayHaveSpaces() throws Exception {
        Path file = Files.createTempDirectory("dirty").resolve("dirty-chunks.txt");
        var q = new DirtyQueue(100);
        q.add("my world", -5, 7);
        q.add("n", 0, 0);
        q.save(file);
        var again = new DirtyQueue(100);
        again.load(file);
        assertEquals(2, again.size());
        var first = again.poll(1).get(0);
        assertEquals("my world", first[0]);
        assertEquals("-5", first[1]);
        assertEquals("7", first[2]);
    }
}
