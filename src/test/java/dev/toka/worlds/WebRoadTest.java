package dev.toka.worlds;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class WebRoadTest {
    @Test
    public void anEditIsAnIdAndAStraightCentreLine() {
        var edit = WebMap.road("A", "edit,72,-492,536,-492,1943");
        assertEquals(new WebMap.RoadEdit("A", "edit", "72", -492, 536, -492, 1943, ""), edit);
        assertEquals("tokaterrain road edit 72 -492 536 -492 1943", edit.command());
    }

    @Test
    public void anAddNamesItsClass() {
        assertEquals("tokaterrain road add w1x -497 1068 -297 1068 幹道", WebMap.road("A", "add,w1x,-497,1068,-297,1068,a").command());
        assertEquals("tokaterrain road add w1x -497 1068 -297 1068 一般", WebMap.road("A", "add,w1x,-497,1068,-297,1068,g").command());
        assertNull(WebMap.road("A", "add,w1x,-497,1068,-297,1068"));
        assertNull(WebMap.road("A", "add,w1x,-497,1068,-297,1068,x"));
    }

    @Test
    public void aRemoveIsAnId() {
        assertEquals("tokaterrain road remove c4-x", WebMap.road("A", "remove,c4-x").command());
        assertNull(WebMap.road("A", "remove,a b"));
        assertNull(WebMap.road("A", "remove,a;b"));
    }

    @Test
    public void crookedOrMalformedChangesAreRefused() {
        assertNull(WebMap.road("A", "edit,72,-492,536,-490,1943"));
        assertNull(WebMap.road("A", "edit,72,-492,536,-492,536"));
        assertNull(WebMap.road("A", "edit,72,1,2,3"));
        assertNull(WebMap.road("A", "72,-492,536,-492,1943"));
        assertNull(WebMap.road("A", "edit,7 2,1,2,1,5"));
        assertNull(WebMap.road("A", "edit,72;rm,1,2,1,5"));
        assertNull(WebMap.road("A", "edit,72,1,2,1,99999999"));
    }
}
