package dev.toka.worlds;

import cn.nukkit.level.Level;
import cn.nukkit.level.format.leveldb.LevelDBProvider;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.iq80.leveldb.DB;
import org.iq80.leveldb.DBIterator;

/**
 * Which chunks a world has on disk, read without loading any of them. Only keys and region headers are read, so it is run
 * off the server thread.
 */
final class ChunkIndex {
    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mc[ar]");

    private ChunkIndex() {
    }

    /** What reads the chunks of a world: called on the server thread, the result runs anywhere. */
    static Source of(Level level) throws ReflectiveOperationException {
        if (level.getProvider() instanceof LevelDBProvider provider) {
            var field = LevelDBProvider.class.getDeclaredField("db");
            field.setAccessible(true);
            DB db = (DB) field.get(provider);
            int dimension = level.getDimension();
            return going -> leveldb(db, dimension, going);
        }
        Path regions = Path.of(level.getProvider().getPath(), "region");
        return going -> regions(regions, going);
    }

    interface Source {
        /** The chunks as x, z; stops early once going says no. */
        List<int[]> chunks(BooleanSupplier going) throws IOException;
    }

    private static List<int[]> leveldb(DB db, int dimension, BooleanSupplier going) throws IOException {
        var found = new HashSet<Long>();
        try (DBIterator keys = db.iterator()) {
            for (keys.seekToFirst(); keys.hasNext() && going.getAsBoolean(); ) {
                int[] at = versionKey(keys.next().getKey(), dimension);
                if (at != null) found.add((long) at[0] << 32 | at[1] & 0xffffffffL);
            }
        }
        var chunks = new ArrayList<int[]>(found.size());
        for (long at : found) chunks.add(new int[]{(int) (at >> 32), (int) at});
        return chunks;
    }

    /**
     * The chunk a key says exists, or null. Every chunk has a version record: x and z, the dimension unless it is 0, and
     * ',' (or 'v' in old worlds), all little-endian.
     */
    static int[] versionKey(byte[] key, int dimension) {
        if (key.length != (dimension == 0 ? 9 : 13)) return null;
        byte tag = key[key.length - 1];
        if (tag != ',' && tag != 'v') return null;
        if (dimension != 0 && number(key, 8) != dimension) return null;
        return new int[]{number(key, 0), number(key, 4)};
    }

    private static int number(byte[] key, int at) {
        return key[at] & 0xff | (key[at + 1] & 0xff) << 8 | (key[at + 2] & 0xff) << 16 | (key[at + 3] & 0xff) << 24;
    }

    /** Anvil and McRegion files start with 1024 locations; a chunk is there when its location is not 0. */
    static List<int[]> regions(Path folder, BooleanSupplier going) throws IOException {
        var chunks = new ArrayList<int[]>();
        if (!Files.isDirectory(folder)) return chunks;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (Path file : files) {
                Matcher name = REGION.matcher(file.getFileName().toString());
                if (!name.matches() || !going.getAsBoolean() || Files.size(file) < 4096) continue;
                byte[] header = new byte[4096];
                try (var in = new RandomAccessFile(file.toFile(), "r")) {
                    in.readFully(header);
                }
                int baseX = Integer.parseInt(name.group(1)) << 5, baseZ = Integer.parseInt(name.group(2)) << 5;
                for (int i = 0; i < 1024; i++) {
                    if ((header[i * 4] | header[i * 4 + 1] | header[i * 4 + 2] | header[i * 4 + 3]) != 0)
                        chunks.add(new int[]{baseX + (i & 31), baseZ + (i >> 5)});
                }
            }
        }
        return chunks;
    }

    /** Nearest the centre first, one region of 32×32 chunks at a time so that its tile file is not reopened over and over. */
    static void order(List<int[]> chunks, int centerX, int centerZ) {
        chunks.sort(Comparator.<int[]>comparingLong(c -> square((c[0] >> 5) - (centerX >> 5), (c[1] >> 5) - (centerZ >> 5)))
                .thenComparingInt(c -> c[0] >> 5).thenComparingInt(c -> c[1] >> 5)
                .thenComparingLong(c -> square(c[0] - centerX, c[1] - centerZ)));
    }

    private static long square(long x, long z) {
        return x * x + z * z;
    }
}
