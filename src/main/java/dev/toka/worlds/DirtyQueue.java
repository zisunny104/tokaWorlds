package dev.toka.worlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Chunks whose map tile is out of date, oldest first and without doubles. The queue only says what to draw again; the tile
 * cache is never emptied. Safe from any thread. It is kept in a text file so a restart does not lose the list.
 */
final class DirtyQueue {
    private final LinkedHashSet<String> chunks = new LinkedHashSet<>();
    private final int max;
    private boolean changed;
    private boolean overflowed;

    DirtyQueue(int max) { this.max = Math.max(1, max); }

    /** False when the queue is full and the chunk was not taken. */
    synchronized boolean add(String world, int x, int z) {
        String key = world + " " + x + " " + z;
        if (chunks.contains(key)) return true;
        if (chunks.size() >= max) {
            overflowed = true;
            return false;
        }
        chunks.add(key);
        changed = true;
        return true;
    }

    /** Every chunk of the rectangle (corners in any order); stops when the queue is full. Returns how many were taken. */
    synchronized int addArea(String world, int x1, int z1, int x2, int z2) {
        int taken = 0;
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
            for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                if (!add(world, x, z)) return taken;
                taken++;
            }
        return taken;
    }

    /** Takes up to n chunks as {world, x, z}, oldest first. */
    synchronized List<String[]> poll(int n) {
        var out = new ArrayList<String[]>();
        var it = chunks.iterator();
        while (out.size() < n && it.hasNext()) {
            String key = it.next();
            int last = key.lastIndexOf(' '), first = key.lastIndexOf(' ', last - 1);
            out.add(new String[]{key.substring(0, first), key.substring(first + 1, last), key.substring(last + 1)});
            it.remove();
            changed = true;
        }
        return out;
    }

    synchronized int size() { return chunks.size(); }

    /** True once if chunks were turned away since the last call. */
    synchronized boolean takeOverflow() {
        boolean was = overflowed;
        overflowed = false;
        return was;
    }

    synchronized void save(Path file) throws IOException {
        if (!changed) return;
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path part = file.resolveSibling(file.getFileName() + ".part");
        Files.write(part, chunks, StandardCharsets.UTF_8);
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
        changed = false;
    }

    synchronized void load(Path file) throws IOException {
        if (!Files.exists(file)) return;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String key = line.trim();
            int last = key.lastIndexOf(' '), first = last < 1 ? -1 : key.lastIndexOf(' ', last - 1);
            if (first < 1) continue;
            try {
                Integer.parseInt(key.substring(first + 1, last));
                Integer.parseInt(key.substring(last + 1));
            } catch (NumberFormatException bad) {
                continue;
            }
            if (chunks.size() < max) chunks.add(key);
        }
    }
}
