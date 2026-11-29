package dev.toka.worlds;

import cn.nukkit.level.Level;
import cn.nukkit.level.format.leveldb.LevelDBKey;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * Reads and replaces the stored records of one chunk through the LevelDB provider's own database. The core is not changed, so
 * this reaches into its private fields; {@link #open} fails before anything is touched when they are not what is expected.
 * All work runs on the provider's save thread, after the saves already queued.
 */
final class ChunkRecords {
    private final Object db;
    private final ExecutorService executor;
    private final Method get, batch, put, delete, write;
    private final int dimension;

    private ChunkRecords(Level level) throws ReflectiveOperationException {
        Object provider = level.getProvider();
        Field database = provider.getClass().getDeclaredField("db");
        Field saver = provider.getClass().getDeclaredField("executor");
        database.setAccessible(true);
        saver.setAccessible(true);
        this.db = database.get(provider);
        this.executor = (ExecutorService) saver.get(provider);
        Class<?> type = database.getType();
        this.get = type.getMethod("get", byte[].class);
        this.batch = type.getMethod("createWriteBatch");
        Class<?> writes = batch.getReturnType();
        this.put = writes.getMethod("put", byte[].class, byte[].class);
        this.delete = writes.getMethod("delete", byte[].class);
        this.write = type.getMethod("write", writes);
        this.dimension = level.getDimension();
    }

    static ChunkRecords open(Level level) throws ReflectiveOperationException {
        return new ChunkRecords(level);
    }

    /** Every database key a chunk can have, whether or not it is stored. */
    private List<byte[]> keys(int x, int z) {
        Map<ByteBuffer, byte[]> keys = new LinkedHashMap<>();
        for (LevelDBKey type : LevelDBKey.values()) {
            byte[] key = type.getKey(x, z, dimension);
            keys.put(ByteBuffer.wrap(key), key);
        }
        for (LevelDBKey type : new LevelDBKey[]{LevelDBKey.SUB_CHUNK_PREFIX, LevelDBKey.NUKKIT_BLOCK_LIGHT, LevelDBKey.NUKKIT_SKY_LIGHT}) {
            for (int y = -64; y < 64; y++) {
                byte[] key = type.getKey(x, z, y, dimension);
                keys.put(ByteBuffer.wrap(key), key);
            }
        }
        return new ArrayList<>(keys.values());
    }

    /** The stored records as {key, value} pairs; empty when the chunk was never saved. */
    List<byte[][]> read(int x, int z) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                List<byte[][]> records = new ArrayList<>();
                for (byte[] key : keys(x, z)) {
                    byte[] value = (byte[]) get.invoke(db, (Object) key);
                    if (value != null) records.add(new byte[][]{key, value});
                }
                return records;
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        }, executor).join();
    }

    /** Replaces everything stored for the chunk in one write; an empty list deletes it, so it generates anew. */
    void replace(int x, int z, List<byte[][]> records) {
        CompletableFuture.runAsync(() -> {
            try {
                Object changes = batch.invoke(db);
                for (byte[] key : keys(x, z)) delete.invoke(changes, (Object) key);
                for (byte[][] record : records) put.invoke(changes, record[0], record[1]);
                write.invoke(db, changes);
                if (changes instanceof AutoCloseable closeable) closeable.close();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }, executor).join();
    }
}
