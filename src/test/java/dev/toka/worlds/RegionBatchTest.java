package dev.toka.worlds;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;

public class RegionBatchTest {
    @Test public void frameCarriesStampAndBody() throws Exception {
        byte[] frame = RegionBatch.frame(List.of(new RegionBatch.Entry(-2, 5, "123-456", new byte[]{1, 2, 3}), new RegionBatch.Entry(0, 0, null, null)));
        var in = new DataInputStream(new ByteArrayInputStream(frame));
        assertEquals(2, in.readInt());
        assertEquals(-2, in.readInt());
        assertEquals(5, in.readInt());
        assertEquals(3, in.readInt());
        byte[] stamp = new byte[in.readShort()];
        in.readFully(stamp);
        assertEquals("123-456", new String(stamp, StandardCharsets.UTF_8));
        byte[] body = new byte[3];
        in.readFully(body);
        assertArrayEquals(new byte[]{1, 2, 3}, body);
        assertEquals(0, in.readInt());
        assertEquals(0, in.readInt());
        assertEquals(-1, in.readInt());
        assertEquals(0, in.readShort());
        assertEquals(0, in.available());
    }

    @Test public void placesAreCheckedAndLimited() {
        assertEquals(2, RegionBatch.places("0,0;-1,3").length);
        assertNull(RegionBatch.places(null));
        assertNull(RegionBatch.places(""));
        assertNull(RegionBatch.places("0,0;x"));
        var many = new StringBuilder();
        for (int i = 0; i <= RegionBatch.MAX; i++) many.append(i).append(",0;");
        assertNull(RegionBatch.places(many.substring(0, many.length() - 1)));
    }
}
