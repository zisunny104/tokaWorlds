package dev.toka.worlds;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class RoadSaveTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    /** Stands in for tokaTerrain's road command: it rewrites the plan the way the real one does. */
    private static Function<String, String> terrain(Path plan, WebMap.RoadEdit edit) {
        return command -> {
            try {
                List<String> lines = new ArrayList<>();
                for (String line : Files.readAllLines(plan)) if (!line.split(",")[0].equals(edit.id())) lines.add(line);
                lines.addAll(RoadSave.expected(edit));
                if (edit.op().equals("remove")) lines.removeAll(RoadSave.expected(edit));
                Files.write(plan, lines);
                return "saved";
            } catch (IOException e) { throw new IllegalStateException(e); }
        };
    }

    private Path plan() throws IOException {
        Path file = new java.io.File(temp.newFolder(), "roads-full.csv").toPath();
        Files.write(file, List.of("# plan", "7,0,0,4,50,pave"), StandardCharsets.UTF_8);
        return file;
    }

    /** The result does not look at who asked: an offline player, a player without the permission and a standing code are the same request. */
    @Test public void savedWhoeverAsked() throws IOException {
        for (String by : new String[]{"OfflinePlayer", "NoPermissionPlayer", "web:XTU2"}) {
            Path plan = plan();
            var edit = WebMap.road(by, "edit,7,2,0,2,60");
            assertTrue(by, RoadSave.apply(edit, plan, terrain(plan, edit)).ok());
            assertEquals(List.of("# plan", "7,0,0,4,60,pave"), Files.readAllLines(plan));
        }
    }

    /** Editing an arterial keeps its class: the three rows tokaTerrain writes are what the check expects. */
    @Test public void arterialEditIsRecognised() throws IOException {
        Path plan = Files.createTempFile("plan", ".csv");
        var edit = WebMap.road("web:XTU2", "edit,9,0,10,40,10");
        Files.write(plan, List.of("# plan", "9,0,5,40,9,pave", "9,0,10,40,10,median", "9,0,11,40,15,pave"));
        assertNull(RoadSave.check(plan, edit));
    }

    @Test public void addAndRemoveAreChecked() throws IOException {
        Path plan = plan();
        var add = WebMap.road("web:XTU2", "add,9,0,10,40,10,a");
        assertTrue(RoadSave.apply(add, plan, terrain(plan, add)).ok());
        assertEquals(5, Files.readAllLines(plan).size());
        var gone = WebMap.road("web:XTU2", "remove,9");
        assertTrue(RoadSave.apply(gone, plan, terrain(plan, gone)).ok());
        assertEquals(2, Files.readAllLines(plan).size());
    }

    /** The command ran but the file was not changed (busy, paved road, ...): a failure that carries what the command said. */
    @Test public void unchangedPlanIsAFailureWithTheReason() throws IOException {
        Path plan = plan();
        var edit = WebMap.road("web:XTU2", "edit,7,2,0,2,60");
        var result = RoadSave.apply(edit, plan, command -> "road is paved");
        assertFalse(result.ok());
        assertEquals("road is paved", result.reason());
    }

    /** The write itself fails (a read-only file): nothing changed, and the answer says so. */
    @Test public void writeFailureIsAFailure() throws IOException {
        Path plan = plan();
        var edit = WebMap.road("web:XTU2", "edit,7,2,0,2,60");
        var result = RoadSave.apply(edit, plan, command -> { throw new IllegalStateException("access denied"); });
        assertFalse(result.ok());
        assertEquals("access denied", result.reason());
        assertEquals(List.of("# plan", "7,0,0,4,50,pave"), Files.readAllLines(plan));
    }

    @Test public void missingPlanIsAFailure() {
        var edit = WebMap.road("web:XTU2", "remove,7");
        assertFalse(RoadSave.apply(edit, temp.getRoot().toPath().resolve("none.csv"), c -> "").ok());
    }
}
