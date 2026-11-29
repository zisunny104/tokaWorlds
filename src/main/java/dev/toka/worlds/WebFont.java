package dev.toka.worlds;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The pixel font of the web map. It is not shipped in the jar: a pinned release archive is downloaded once and used only when
 * its SHA-256 is the configured one; one file is taken out of it. Without the font the page uses the system fonts.
 */
final class WebFont {
    static final int MAX_BYTES = 12 * 1024 * 1024;

    private WebFont() {}

    /** Downloads, checks and unpacks; nothing is written unless the checksum matches and the wanted entry is there. */
    static void fetch(String url, String sha256, String suffix, Path target) throws IOException, InterruptedException {
        if (!url.startsWith("https://")) throw new IOException("font url must use https");
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(2)).header("User-Agent", "tokaWorlds").build();
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        byte[] archive;
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
            archive = body.readNBytes(MAX_BYTES + 1);
        }
        unpack(archive, sha256, suffix, target);
    }

    static void unpack(byte[] archive, String sha256, String suffix, Path target) throws IOException {
        if (archive.length > MAX_BYTES) throw new IOException("font archive is too large");
        String actual;
        try {
            actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException(impossible);
        }
        if (!actual.equalsIgnoreCase(sha256)) throw new IOException("checksum mismatch: " + actual);
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (!entry.getName().endsWith(suffix)) continue;
                byte[] font = zip.readNBytes(MAX_BYTES + 1);
                if (font.length > MAX_BYTES) throw new IOException("font is too large");
                Files.createDirectories(target.getParent());
                // The entry's own name is never used as a path.
                Path part = target.resolveSibling(target.getFileName() + ".part");
                Files.write(part, font);
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                return;
            }
        }
        throw new IOException("no entry ending with " + suffix);
    }
}
