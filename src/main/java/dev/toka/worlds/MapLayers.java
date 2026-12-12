package dev.toka.worlds;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.HashMap;
import java.util.Map;

/**
 * What is drawn over the web map: regions, facilities and claims, with the names and owners the game shows to anyone,
 * and the layers of {@link Overlays}. Gathered from tokaRegions and tokaLand on the server thread and kept as ready answers, one per world, for
 * the web threads.
 */
final class MapLayers {
    private volatile Map<String, String> answers = Map.of();
    private String lastRegions, lastClaims, lastOverlays;

    /** @param regions and claims as the plugins' mapLayerJson() answers them */
    void update(String regions, String claims, String overlays) {
        // Parsing and writing everything again costs server time, and most gatherings bring nothing new.
        if (regions.equals(lastRegions) && claims.equals(lastClaims) && overlays.equals(lastOverlays)) return;
        Map<String, JsonObject> worlds = new HashMap<>();
        for (JsonElement element : JsonParser.parseString(regions).getAsJsonArray()) {
            JsonObject row = element.getAsJsonObject();
            of(worlds, row).getAsJsonArray("regions").add(row);
        }
        for (JsonElement element : JsonParser.parseString(claims).getAsJsonArray()) {
            JsonObject row = element.getAsJsonObject();
            of(worlds, row).getAsJsonArray(row.get("kind").getAsString().equals("FACILITY") ? "facilities" : "claims").add(row);
        }
        for (JsonElement element : JsonParser.parseString(overlays).getAsJsonArray()) {
            JsonObject row = element.getAsJsonObject();
            of(worlds, row).getAsJsonArray("overlays").add(row);
        }
        Map<String, String> built = new HashMap<>();
        worlds.forEach((name, layers) -> built.put(name, layers.toString()));
        answers = built;
        lastRegions = regions;
        lastClaims = claims;
        lastOverlays = overlays;
    }

    private static JsonObject of(Map<String, JsonObject> worlds, JsonObject row) {
        return worlds.computeIfAbsent(row.get("world").getAsString(), name -> empty());
    }

    private static JsonObject empty() {
        JsonObject layers = new JsonObject();
        for (String name : new String[]{"regions", "facilities", "claims", "overlays"}) layers.add(name, new JsonArray());
        return layers;
    }

    String json(String world) {
        String answer = answers.get(world);
        return answer == null ? empty().toString() : answer;
    }
}
