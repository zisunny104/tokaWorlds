package dev.toka.worlds;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MapLayersTest {
    @Test public void visitorsDoNotReadTheNamesOfPlayerClaims() {
        MapLayers layers = new MapLayers();
        layers.update("[{\"name\":\"Town\",\"color\":\"\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]}]",
                "[{\"name\":\"MyHome\",\"owner\":\"Alex\",\"kind\":\"PLAYER\",\"type\":\"\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]},"
                        + "{\"name\":\"Road\",\"kind\":\"FACILITY\",\"type\":\"road\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]}]");
        String visitor = layers.json("w", false), coded = layers.json("w", true);
        assertTrue(visitor.contains("Town") && visitor.contains("Road"));
        assertFalse(visitor.contains("MyHome"));
        // Who owns a claim is shown to anyone, as in the game.
        assertTrue(visitor.contains("Alex"));
        assertTrue(coded.contains("MyHome"));
        assertTrue(layers.json("other", false).contains("\"claims\":[]"));
    }
}
