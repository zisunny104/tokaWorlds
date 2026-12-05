package dev.toka.worlds;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

/**
 * Drawings put over the web map from outside the plugin: every *.json file in a folder is one layer,
 * {"world", "name", "color", "group" (terrain, road, rail or admin; otherwise other), "lines": [[[x, z], ...]], "points": [{"x", "z", "name"}]}. Anyone who sees the map sees them.
 */
final class Overlays {
    private Overlays() {}

    /** The layers in the folder, in file name order, as a JSON array; a file that cannot be read is told and left out. */
    static String read(Path folder, BiConsumer<String, String> broken) {
        var layers = new JsonArray();
        if (!Files.isDirectory(folder)) return layers.toString();
        List<Path> files;
        try (Stream<Path> found = Files.list(folder)) {
            files = found.filter(file -> file.getFileName().toString().endsWith(".json")).sorted().toList();
        } catch (IOException failure) {
            broken.accept(folder.toString(), String.valueOf(failure.getMessage()));
            return layers.toString();
        }
        for (Path file : files) {
            try {
                JsonObject layer = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
                check(layer);
                layers.add(layer);
            } catch (IOException | RuntimeException failure) {
                broken.accept(file.getFileName().toString(), String.valueOf(failure.getMessage()));
            }
        }
        return layers.toString();
    }

    /** The page draws what it is given, so the shape is checked here. */
    private static void check(JsonObject layer) {
        for (String key : new String[]{"world", "name", "color"}) layer.get(key).getAsString();
        if (layer.has("group")) layer.get("group").getAsString();
        if (layer.has("lines")) for (JsonElement line : layer.getAsJsonArray("lines"))
            for (JsonElement point : line.getAsJsonArray()) {
                point.getAsJsonArray().get(0).getAsDouble();
                point.getAsJsonArray().get(1).getAsDouble();
            }
        if (layer.has("points")) for (JsonElement element : layer.getAsJsonArray("points")) {
            JsonObject point = element.getAsJsonObject();
            point.get("x").getAsDouble();
            point.get("z").getAsDouble();
        }
    }
}
