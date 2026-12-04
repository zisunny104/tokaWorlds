package dev.toka.worlds;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public class AdminTokensTest {
    @Test public void aCodeSurvivesAReopenAndIsNeverStoredInPlain() throws Exception {
        Path file = Files.createTempDirectory("tokens").resolve("admin-tokens.json");
        String code = new AdminTokens(file).create("console");
        assertEquals(AdminTokens.LENGTH, code.length());
        assertFalse(Files.readString(file).contains(code));
        var again = new AdminTokens(file);
        assertNotNull(again.find(code));
        assertNotNull(again.find(code.toLowerCase()));
        assertNull(again.find(code.substring(1) + "A"));
        assertNull(again.find("SHORT"));
        assertEquals(code.substring(code.length() - 4), again.list().get(0).tail());
    }

    @Test public void severalCodesAreRevokedOneByOne() throws Exception {
        Path file = Files.createTempDirectory("tokens").resolve("admin-tokens.json");
        var tokens = new AdminTokens(file);
        String first = tokens.create("a"), second = tokens.create("b");
        assertEquals(2, tokens.list().size());
        assertEquals(1, tokens.revoke(first.substring(first.length() - 4)));
        assertNull(tokens.find(first));
        assertTrue(new AdminTokens(file).find(second) != null);
        assertEquals(0, tokens.revoke("ZZZZ"));
    }
}
