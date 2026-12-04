package dev.toka.worlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Saving a road plan change that came from the web. The change is made by tokaTerrain's own road command (the one code path
 * that writes the plan), and then the plan file is read again: only when the file holds what was asked is it a success.
 * Who opened the page, whether that player is online, and what permission the player has do not matter here: a valid code
 * was checked when the request came in, and planning does not touch a block.
 */
final class RoadSave {
    record Result(boolean ok, String reason) {
        static Result saved() { return new Result(true, ""); }
        static Result failed(String reason) { return new Result(false, reason); }
    }

    private RoadSave() {}

    /** The rows tokaTerrain writes for a road, as the plan file holds them (id,x1,z1,x2,z2,mode); empty for a removal. */
    static List<String> expected(WebMap.RoadEdit edit) {
        List<String> rows = new ArrayList<>();
        if (edit.op().equals("remove")) return rows;
        boolean vertical = edit.x1() == edit.x2();
        int lo = vertical ? Math.min(edit.z1(), edit.z2()) : Math.min(edit.x1(), edit.x2()), hi = vertical ? Math.max(edit.z1(), edit.z2()) : Math.max(edit.x1(), edit.x2());
        int c = vertical ? edit.x1() : edit.z1();
        if (edit.kind().equals(WebMap.ARTERIAL)) {
            rows.add(row(edit.id(), vertical, c - 5, c - 1, lo, hi, "pave"));
            rows.add(row(edit.id(), vertical, c, c, lo, hi, "median"));
            rows.add(row(edit.id(), vertical, c + 1, c + 5, lo, hi, "pave"));
        } else rows.add(row(edit.id(), vertical, c - 2, c + 2, lo, hi, "pave"));
        return rows;
    }

    private static String row(String id, boolean vertical, int a, int b, int lo, int hi, String mode) {
        return vertical ? id + "," + a + "," + lo + "," + b + "," + hi + "," + mode : id + "," + lo + "," + a + "," + hi + "," + b + "," + mode;
    }

    /** Null when the plan file holds exactly the rows of the road (none for a removal), otherwise what is different. */
    static String check(Path plan, WebMap.RoadEdit edit) throws IOException {
        List<String> found = new ArrayList<>();
        for (String line : Files.readAllLines(plan, StandardCharsets.UTF_8)) {
            String text = line.replace("﻿", "").trim();
            if (!text.isEmpty() && !text.startsWith("#") && text.split(",")[0].equals(edit.id())) found.add(text);
        }
        // An edit keeps the class of the road: three rows (paved, median, paved) are an arterial.
        WebMap.RoadEdit kept = edit.op().equals("edit") && edit.kind().isEmpty() && found.size() == 3
                ? new WebMap.RoadEdit(edit.by(), edit.op(), edit.id(), edit.x1(), edit.z1(), edit.x2(), edit.z2(), WebMap.ARTERIAL) : edit;
        List<String> want = expected(kept);
        return found.equals(want) ? null : want.isEmpty() ? "still in the plan" : "plan holds " + found.size() + " row(s) of " + edit.id() + ", not the asked " + want.size();
    }

    /**
     * Makes the change with {@code command} (it returns what the command said) and reads the plan back.
     * Never throws: any failure, a read-only file included, comes back as a failed result with the reason.
     */
    static Result apply(WebMap.RoadEdit edit, Path plan, Function<String, String> command) {
        String said;
        try {
            said = command.apply(edit.command());
        } catch (RuntimeException failure) {
            return Result.failed(String.valueOf(failure.getMessage()));
        }
        try {
            String wrong = check(plan, edit);
            if (wrong == null) return Result.saved();
            return Result.failed(said == null || said.isBlank() ? wrong : said.strip());
        } catch (IOException | RuntimeException unreadable) {
            return Result.failed(said == null || said.isBlank() ? String.valueOf(unreadable.getMessage()) : said.strip());
        }
    }
}
