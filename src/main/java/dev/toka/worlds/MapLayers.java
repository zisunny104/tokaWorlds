package dev.toka.worlds;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.HashMap;
import java.util.Map;

/**
 * The outlines drawn over the web map: regions, facilities and claims. Gathered from tokaRegions and tokaLand on the
 * server thread and kept as ready answers, one per world, for the web threads. The names of players' own claims are
 * left out of the answer for visitors without a code.
 */
final class MapLayers {
    private record Answer(String open, String named) {}

    private volatile Map<String, Answer> answers = Map.of();

    /** @param regions and claims as the plugins' mapLayerJson() answers them */
    void update(String regions, String claims) {
        Map<String, JsonObject[]> worlds = new HashMap<>();
        for (JsonElement element : JsonParser.parseString(regions).getAsJsonArray()) {
            JsonObject row = element.getAsJsonObject();
            for (JsonObject world : of(worlds, row)) world.getAsJsonArray("regions").add(row);
        }
        for (JsonElement element : JsonParser.parseString(claims).getAsJsonArray()) {
            JsonObject row = element.getAsJsonObject();
            JsonObject[] world = of(worlds, row);
            if (row.get("kind").getAsString().equals("FACILITY")) {
                for (JsonObject side : world) side.getAsJsonArray("facilities").add(row);
                continue;
            }
            world[1].getAsJsonArray("claims").add(row);
            JsonObject bare = row.deepCopy();
            if (row.get("kind").getAsString().equals("PLAYER")) bare.remove("name");
            world[0].getAsJsonArray("claims").add(bare);
        }
        Map<String, Answer> built = new HashMap<>();
        worlds.forEach((name, sides) -> built.put(name, new Answer(sides[0].toString(), sides[1].toString())));
        answers = built;
    }

    private static JsonObject[] of(Map<String, JsonObject[]> worlds, JsonObject row) {
        return worlds.computeIfAbsent(row.get("world").getAsString(), name -> new JsonObject[]{empty(), empty()});
    }

    private static JsonObject empty() {
        JsonObject layers = new JsonObject();
        for (String name : new String[]{"regions", "facilities", "claims"}) layers.add(name, new JsonArray());
        return layers;
    }

    /** @param named whether the viewer holds a code */
    String json(String world, boolean named) {
        Answer answer = answers.get(world);
        if (answer == null) return empty().toString();
        return named ? answer.named() : answer.open();
    }
}
