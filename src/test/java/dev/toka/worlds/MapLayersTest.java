package dev.toka.worlds;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MapLayersTest {
    @Test public void visitorsDoNotReadTheNamesOfPlayerClaims() {
        MapLayers layers = new MapLayers();
        layers.update("[{\"name\":\"Town\",\"color\":\"\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]}]",
                "[{\"name\":\"MyHome\",\"kind\":\"PLAYER\",\"type\":\"\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]},"
                        + "{\"name\":\"Road\",\"kind\":\"FACILITY\",\"type\":\"road\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]}]");
        String visitor = layers.json("w", false), coded = layers.json("w", true);
        assertTrue(visitor.contains("Town") && visitor.contains("Road"));
        assertFalse(visitor.contains("MyHome"));
        assertTrue(coded.contains("MyHome"));
        assertTrue(layers.json("other", false).contains("\"claims\":[]"));
    }
}
