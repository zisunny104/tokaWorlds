package dev.toka.worlds;

import static org.junit.Assert.*;
import org.junit.Test;

public class RefreshAreaTest {
    @Test public void cornersInAnyOrder() {
        var a = RefreshArea.parse("100,-50,-20,40");
        assertEquals(new RefreshArea(-20, -50, 100, 40), a);
    }
    @Test public void countsChunksTouched() {
        assertEquals(1, RefreshArea.parse("0,0,15,15").chunks());
        assertEquals(4, RefreshArea.parse("8,8,24,24").chunks());
        assertEquals(4, RefreshArea.parse("-1,-1,0,0").chunks());
    }
    @Test public void limit() {
        assertFalse(RefreshArea.parse("0,0," + (16 * 38 - 1) + "," + (16 * 39 - 1)).tooLarge());  // 38 x 39 = 1482
        assertTrue(RefreshArea.parse("0,0," + (16 * 40 - 1) + "," + (16 * 40 - 1)).tooLarge());   // 1600
    }
    @Test public void garbageIsRefused() {
        assertNull(RefreshArea.parse(null));
        assertNull(RefreshArea.parse("1,2,3"));
        assertNull(RefreshArea.parse("a,b,c,d"));
        assertNull(RefreshArea.parse("1,2,3,4;5"));
    }
}
