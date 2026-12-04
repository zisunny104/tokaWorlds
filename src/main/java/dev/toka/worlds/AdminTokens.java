package dev.toka.worlds;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Standing codes of the web map for the whole map: they never expire and survive a restart. Only a salted hash of each code is
 * stored, in a file only the server's user may read; the full code is shown once, when it is made.
 */
final class AdminTokens {
    static final String LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    static final int LENGTH = 24;

    record Entry(String id, String salt, String hash, long created, String tail, String by) {}

    private final Path file;
    private final SecureRandom random = new SecureRandom();
    private List<Entry> entries = new ArrayList<>();

    AdminTokens(Path file) throws IOException {
        this.file = file;
        if (Files.exists(file)) {
            for (var row : JsonParser.parseString(Files.readString(file)).getAsJsonArray()) {
                JsonObject o = row.getAsJsonObject();
                entries.add(new Entry(o.get("id").getAsString(), o.get("salt").getAsString(), o.get("hash").getAsString(),
                        o.get("created").getAsLong(), o.get("tail").getAsString(), o.get("by").getAsString()));
            }
        }
    }

    /** Makes a code, stores its hash and returns the code: the only time it exists in full. */
    synchronized String create(String by) throws IOException {
        var code = new StringBuilder();
        for (int i = 0; i < LENGTH; i++) code.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String saltText = HexFormat.of().formatHex(salt), token = code.toString();
        String id = Long.toString(System.currentTimeMillis() / 1000, 36) + token.substring(0, 2).toLowerCase(java.util.Locale.ROOT);
        var next = new ArrayList<>(entries);
        next.add(new Entry(id, saltText, hash(saltText, token), System.currentTimeMillis(), token.substring(LENGTH - 4), by));
        save(next);
        entries = next;
        return token;
    }

    /** The entry a code belongs to, or null. Every entry is compared, so the time does not tell which one was close. */
    synchronized Entry find(String code) {
        if (code == null || code.length() != LENGTH) return null;
        String token = code.toUpperCase(java.util.Locale.ROOT);
        Entry found = null;
        for (Entry e : entries)
            if (MessageDigest.isEqual(hash(e.salt, token).getBytes(StandardCharsets.US_ASCII), e.hash.getBytes(StandardCharsets.US_ASCII))) found = e;
        return found;
    }

    synchronized List<Entry> list() {
        return List.copyOf(entries);
    }

    /** Removes the codes that end with these four characters (or have this id); returns how many. */
    synchronized int revoke(String which) throws IOException {
        String key = which.toUpperCase(java.util.Locale.ROOT);
        var next = new ArrayList<>(entries);
        int before = next.size();
        next.removeIf(e -> e.tail.equals(key) || e.id.equalsIgnoreCase(which));
        if (next.size() != before) {
            save(next);
            entries = next;
        }
        return before - next.size();
    }

    private void save(List<Entry> list) throws IOException {
        JsonArray rows = new JsonArray();
        for (Entry e : list) {
            JsonObject o = new JsonObject();
            o.addProperty("id", e.id);
            o.addProperty("salt", e.salt);
            o.addProperty("hash", e.hash);
            o.addProperty("created", e.created);
            o.addProperty("tail", e.tail);
            o.addProperty("by", e.by);
            rows.add(o);
        }
        Path part = file.resolveSibling(file.getFileName() + ".part");
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(part, rows.toString());
        try {
            Files.setPosixFilePermissions(part, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException notPosix) {
            // No file permissions on this system.
        }
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static String hash(String salt, String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((salt + ":" + token).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
