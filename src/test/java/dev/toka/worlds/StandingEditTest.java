package dev.toka.worlds;

import static org.junit.Assert.*;
import org.junit.Test;

public class StandingEditTest {
    @Test public void standingCodeRunsFromConsole() {
        assertTrue(WebMap.fromConsole("web:XTU2", "CONSOLE"));
        assertTrue(WebMap.fromConsole("CONSOLE", "CONSOLE"));
        assertFalse(WebMap.fromConsole("Steve", "CONSOLE"));
    }
}
