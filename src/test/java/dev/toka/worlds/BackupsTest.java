package dev.toka.worlds;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.Test;

public class BackupsTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 6, 30, 12, 0);

    private static Path backups(String... ids) throws Exception {
        Path root = Files.createTempDirectory("backups");
        for (String id : ids) {
            Files.createDirectories(root.resolve(id));
            Files.write(root.resolve(id).resolve("chunks.bin"), new byte[100]);
        }
        return root;
    }

    @Test public void oldOnesGoButNeverTheNewest() throws Exception {
        Path root = backups("20260101-000000", "20260201-000000");
        assertEquals(List.of("20260101-000000"), Backups.prune(root, 30, 0, NOW));
        assertTrue(Files.exists(root.resolve("20260201-000000")));
    }

    @Test public void oldestGoWhenTooBigAndOtherFoldersStay() throws Exception {
        Path root = backups("20260628-000000", "20260629-000000", "20260630-000000", "keep-me");
        assertEquals(List.of("20260628-000000"), Backups.prune(root, 30, 250, NOW));
        assertTrue(Files.exists(root.resolve("keep-me")));
        assertEquals(List.of(), Backups.prune(root, 0, 0, NOW));
    }
}
