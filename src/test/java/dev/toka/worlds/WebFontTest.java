package dev.toka.worlds;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

public class WebFontTest {
    private static byte[] zip() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("../font-zh_hant.otf.woff2"));
            zip.write(new byte[]{1, 2, 3});
        }
        return bytes.toByteArray();
    }

    @Test public void onlyTheExpectedArchiveIsUnpackedAndOnlyToTheTarget() throws Exception {
        byte[] archive = zip();
        String good = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive));
        Path target = Files.createTempDirectory("font").resolve("web").resolve("font.woff2");
        assertThrows(IOException.class, () -> WebFont.unpack(archive, "00", "zh_hant.otf.woff2", target));
        assertFalse(Files.exists(target));
        WebFont.unpack(archive, good, "zh_hant.otf.woff2", target);
        assertEquals(3, Files.size(target));
    }
}
