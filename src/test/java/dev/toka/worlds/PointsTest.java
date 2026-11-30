package dev.toka.worlds;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public class PointsTest {
    @Test public void numbersAreKeptAndNeverUsedAgain() throws Exception {
        Path file = Files.createTempDirectory("points").resolve("points.json");
        Points points = new Points(file);
        points.add("w", 1, null, 2, false, "a", "");
        points.add("w", 3, 70, 4, true, "a", "站前");
        points.remove(1);
        Points again = new Points(file);
        assertNull(again.get(1));
        assertEquals("站前", again.get(2).note());
        assertEquals(3, again.add("w", 0, null, 0, false, "a", "").id());
        assertNull(WebMap.block("1,2,3"));
        assertEquals(-5, WebMap.block("-5,9")[0]);
    }
}
