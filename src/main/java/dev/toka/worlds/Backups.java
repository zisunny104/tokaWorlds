package dev.toka.worlds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Region backups are only a safety net, so old ones go by themselves. */
final class Backups {
    static final DateTimeFormatter ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private Backups() {}

    /**
     * Deletes backups older than {@code days} and then the oldest ones while all together exceed {@code maxBytes}; zero turns a
     * limit off. The newest backup is always kept, and folders not named like a backup are left alone. Returns the deleted ids.
     */
    static List<String> prune(Path root, int days, long maxBytes, LocalDateTime now) throws IOException {
        List<String> deleted = new ArrayList<>();
        if (!Files.isDirectory(root)) return deleted;
        List<Path> folders;
        try (var found = Files.list(root)) {
            folders = found.filter(path -> Files.isDirectory(path) && made(path) != null)
                    .sorted(Comparator.comparing(Backups::made).reversed()).toList();
        }
        long total = 0;
        boolean full = false;
        for (int i = 0; i < folders.size(); i++) {
            Path folder = folders.get(i);
            total += size(folder);
            // once one no longer fits, everything older goes too
            full |= maxBytes > 0 && total > maxBytes;
            if (i == 0 || !full && !(days > 0 && made(folder).isBefore(now.minusDays(days)))) continue;
            try (var files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
            deleted.add(folder.getFileName().toString());
        }
        return deleted;
    }

    private static LocalDateTime made(Path folder) {
        try {
            return LocalDateTime.parse(folder.getFileName().toString(), ID);
        } catch (DateTimeParseException other) {
            return null;
        }
    }

    private static long size(Path folder) throws IOException {
        long bytes = 0;
        try (var files = Files.walk(folder)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) bytes += Files.size(file);
        }
        return bytes;
    }
}
