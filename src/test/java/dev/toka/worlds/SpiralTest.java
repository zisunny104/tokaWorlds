package dev.toka.worlds;

import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import org.junit.Test;

public class SpiralTest {
    @Test public void theSpiralVisitsEveryPositionOfTheSquareOnce() {
        var seen = new HashSet<String>();
        for (int n = 0; n < 11 * 11; n++) {
            int[] at = WebMap.spiral(n);
            assertTrue(Math.abs(at[0]) <= 5 && Math.abs(at[1]) <= 5);
            assertTrue(seen.add(at[0] + "," + at[1]));
        }
    }
}
