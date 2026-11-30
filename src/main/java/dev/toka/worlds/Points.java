package dev.toka.worlds;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Numbered anchor points for planning. One set roughly on the web map has no height and is not exact until an
 * administrator stands where it belongs. Changed on the server thread only; web threads read the list as it was swapped in.
 * Numbers are never used again.
 */
final class Points {
    record Point(int id, String world, int x, Integer y, int z, boolean exact, String by, String note) {}

    private static final class Stored {
        int next = 1;
        List<Point> points = new ArrayList<>();
    }

    private static final int MOST = 500;
    private final Path file;
    private int next;
    private volatile List<Point> points;

    Points(Path file) throws IOException {
        this.file = file;
        Stored stored = Files.exists(file) ? new Gson().fromJson(Files.readString(file, StandardCharsets.UTF_8), Stored.class) : new Stored();
        if (stored == null) stored = new Stored();
        next = stored.next;
        points = List.copyOf(stored.points);
    }

    List<Point> all() { return points; }

    List<Point> in(String world) { return points.stream().filter(p -> p.world().equals(world)).toList(); }

    Point get(int id) { return points.stream().filter(p -> p.id() == id).findFirst().orElse(null); }

    /** Null when there are already too many. */
    Point add(String world, int x, Integer y, int z, boolean exact, String by, String note) throws IOException {
        if (points.size() >= MOST) return null;
        Point point = new Point(next, world, x, y, z, exact, by, note);
        var changed = new ArrayList<>(points);
        changed.add(point);
        write(next + 1, changed);
        return point;
    }

    /** Replaces the point of the same number. */
    void put(Point point) throws IOException {
        write(next, points.stream().map(p -> p.id() == point.id() ? point : p).toList());
    }

    boolean remove(int id) throws IOException {
        if (get(id) == null) return false;
        write(next, points.stream().filter(p -> p.id() != id).toList());
        return true;
    }

    private void write(int following, List<Point> changed) throws IOException {
        Stored stored = new Stored();
        stored.next = following;
        stored.points = changed;
        Files.createDirectories(file.getParent());
        Path part = file.resolveSibling(file.getFileName() + ".part");
        Files.writeString(part, new Gson().toJson(stored), StandardCharsets.UTF_8);
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
        next = following;
        points = List.copyOf(changed);
    }
}
