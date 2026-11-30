package dev.toka.worlds;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MapLayersTest {
    @Test public void claimsAreSortedByKindWithNamesAndOwners() {
        MapLayers layers = new MapLayers();
        layers.update("[{\"name\":\"Town\",\"color\":\"\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]}]",
                "[{\"name\":\"MyHome\",\"owner\":\"Alex\",\"kind\":\"PLAYER\",\"type\":\"\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]},"
                        + "{\"name\":\"Road\",\"kind\":\"FACILITY\",\"type\":\"road\",\"world\":\"w\",\"boxes\":[[0,0,1,1]]}]", "[{\"world\":\"w\",\"name\":\"Plan\",\"color\":\"#fff\"}]");
        String json = layers.json("w");
        assertTrue(json.contains("Town") && json.contains("MyHome") && json.contains("Alex"));
        assertTrue(json.indexOf("\"facilities\"") < json.indexOf("Road") && json.indexOf("Road") < json.indexOf("\"claims\""));
        assertTrue(json.indexOf("\"overlays\"") < json.indexOf("Plan"));
        assertTrue(layers.json("other").contains("\"claims\":[]"));
    }
}
