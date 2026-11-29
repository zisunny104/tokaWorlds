package dev.toka.worlds;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Drawn map tiles (one chunk = 16×16 RGB) kept on disk, one compressed file per 32×32 chunks per world. Used from the server
 * thread only. A few region files are held in memory; changed ones are written when they leave or on {@link #flush}.
 */
final class TileCache {
    static final int TILE = 16 * 16 * 3;
    private static final int HELD = 24;

    private static final class Region {
        final Path file;
        final Map<Integer, byte[]> tiles = new HashMap<>();
        boolean dirty;

        Region(Path file) { this.file = file; }
    }

    private final Path root;
    private final LinkedHashMap<Path, Region> regions = new LinkedHashMap<>(32, .75f, true);

    TileCache(Path root) { this.root = root; }

    /**
     * Where the tiles are kept: always map-cache. Tiles drawn into map-cache2 by an earlier version are moved back under
     * that name; what was there before is set aside as map-cache-old, nothing is deleted.
     */
    static Path folder(Path data) throws IOException {
        Path folder = data.resolve("map-cache"), second = data.resolve("map-cache2");
        if (!Files.isDirectory(second)) return folder;
        if (Files.exists(folder)) Files.move(folder, data.resolve("map-cache-old"));
        Files.move(second, folder);
        return folder;
    }

    private Region region(String world, int x, int z) throws IOException {
        Path file = root.resolve(world).resolve((x >> 5) + "." + (z >> 5) + ".bin");
        Region region = regions.get(file);
        if (region != null) return region;
        region = new Region(file);
        if (Files.exists(file)) {
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(file)))) {
                for (int n = in.readInt(); n > 0; n--) {
                    int index = in.readShort();
                    byte[] tile = new byte[TILE];
                    in.readFully(tile);
                    region.tiles.put(index, tile);
                }
            } catch (IOException damaged) {
                // It is only a cache: a damaged file is drawn again.
                region.tiles.clear();
            }
        }
        regions.put(file, region);
        while (regions.size() > HELD) {
            var eldest = regions.values().iterator();
            Region old = eldest.next();
            write(old);
            eldest.remove();
        }
        return region;
    }

    /**
     * The file of a region of 32×32 chunks as it was last written, gzip and all, or null. Safe from any thread: files are
     * replaced whole.
     */
    byte[] stored(String world, int regionX, int regionZ) throws IOException {
        Path file = root.resolve(world).resolve(regionX + "." + regionZ + ".bin");
        return Files.exists(file) ? Files.readAllBytes(file) : null;
    }

    /** Which chunks of a stored region are drawn, by their index. Safe from any thread. */
    java.util.Set<Integer> drawn(String world, int regionX, int regionZ) throws IOException {
        var found = new java.util.HashSet<Integer>();
        byte[] file = stored(world, regionX, regionZ);
        if (file == null) return found;
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new java.io.ByteArrayInputStream(file)))) {
            for (int n = in.readInt(); n > 0; n--) {
                found.add((int) in.readShort());
                in.readNBytes(TILE);
            }
        }
        return found;
    }

    static int index(int x, int z) { return (z & 31) << 5 | x & 31; }

    byte[] get(String world, int x, int z) throws IOException {
        return region(world, x, z).tiles.get(index(x, z));
    }

    void put(String world, int x, int z, byte[] tile) throws IOException {
        if (tile.length != TILE) throw new IllegalArgumentException("tile size");
        Region region = region(world, x, z);
        region.tiles.put(index(x, z), tile);
        region.dirty = true;
    }

    void remove(String world, int x, int z) throws IOException {
        Region region = region(world, x, z);
        if (region.tiles.remove(index(x, z)) != null) region.dirty = true;
    }

    void flush() throws IOException {
        for (Region region : regions.values()) write(region);
    }

    private static void write(Region region) throws IOException {
        if (!region.dirty) return;
        Files.createDirectories(region.file.getParent());
        Path part = region.file.resolveSibling(region.file.getFileName() + ".part");
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(part)))) {
            out.writeInt(region.tiles.size());
            for (var tile : region.tiles.entrySet()) {
                out.writeShort(tile.getKey());
                out.write(tile.getValue());
            }
        }
        Files.move(part, region.file, StandardCopyOption.REPLACE_EXISTING);
        region.dirty = false;
    }
}
