package dev.toka.worlds;

import cn.nukkit.Player;
import cn.nukkit.command.CommandSender;
import cn.nukkit.event.EventHandler;
import cn.nukkit.event.EventPriority;
import cn.nukkit.event.Listener;
import cn.nukkit.event.level.ChunkPopulateEvent;
import cn.nukkit.level.Level;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.toka.i18n.Messages;
import dev.toka.storage.DocumentStore;
import java.util.ArrayList;
import java.util.List;

/**
 * World maintenance: while a world is under maintenance every newly generated chunk is recorded for regeneration, and chunks
 * can also be marked by hand. Marking changes nothing in the map. A chunk that a claim reaches into is only taken when it was
 * marked by hand with --force, and then those claims go with it.
 */
final class Regen implements Listener {
    private static final String KEY = "regen";
    private static final int MAX_RADIUS = 8;
    private final Main plugin;
    private final DocumentStore store;
    private final Messages messages;
    private final JsonObject state;

    Regen(Main plugin, DocumentStore store, Messages messages) throws Exception {
        this.plugin = plugin;
        this.store = store;
        this.messages = messages;
        this.state = store.load(KEY).orElseGet(JsonObject::new);
        if (!state.has("maintenance")) state.add("maintenance", new JsonArray());
        if (!state.has("marks")) state.add("marks", new JsonObject());
    }

    private String t(String key, Object... args) { return messages.text(key, args); }

    private void save() throws Exception { store.save(KEY, state); }

    private boolean maintained(String world) {
        for (JsonElement e : state.getAsJsonArray("maintenance")) if (e.getAsString().equals(world)) return true;
        return false;
    }

    private boolean dirty;

    /** Remembers terrain made during maintenance; saved a few seconds later so a burst of new chunks is one write. */
    @EventHandler(priority = EventPriority.MONITOR) public void populated(ChunkPopulateEvent event) {
        String world = event.getLevel().getFolderName();
        if (!maintained(world)) return;
        JsonObject all = state.getAsJsonObject("marks");
        if (!all.has(world)) all.add(world, new JsonObject());
        String key = event.getChunk().getX() + "," + event.getChunk().getZ();
        if (all.getAsJsonObject(world).has(key)) return;
        JsonObject entry = new JsonObject();
        entry.add("claims", new JsonArray());
        entry.addProperty("auto", true);
        all.getAsJsonObject(world).add(key, entry);
        if (dirty) return;
        dirty = true;
        plugin.getServer().getScheduler().scheduleDelayedTask(plugin, this::flush, 100);
    }

    void flush() {
        if (!dirty) return;
        dirty = false;
        try {
            save();
        } catch (Exception failure) {
            plugin.getLogger().error(t("log.regen.saveFailed"), failure);
        }
    }

    /** /world maintain [世界]：進入維護；已在維護中則退出。沒有指定世界時用玩家所在的世界。 */
    void maintain(CommandSender sender, String[] args) throws Exception {
        if (args.length > 2 || args.length < 2 && !(sender instanceof Player)) throw new IllegalArgumentException(t("err.usage.maintain"));
        Level level = args.length == 2 ? plugin.getServer().getLevelByName(args[1]) : ((Player) sender).getLevel();
        if (level == null) throw new IllegalArgumentException(t("err.biome.notLoaded", args[1]));
        boolean on = !maintained(level.getFolderName());
        JsonArray next = new JsonArray();
        for (JsonElement e : state.getAsJsonArray("maintenance")) if (!e.getAsString().equals(level.getFolderName())) next.add(e);
        if (on) next.add(level.getFolderName());
        state.add("maintenance", next);
        save();
        sender.sendMessage(t(on ? "msg.regen.on" : "msg.regen.off", level.getFolderName()));
    }

    /** /world mark [半徑] [--force]，/world unmark [半徑]：以腳下區塊為中心 */
    void mark(Player player, String[] args, boolean add) throws Exception {
        int radius = 0;
        boolean force = false;
        for (int i = 1; i < args.length; i++) {
            if (args[i].equalsIgnoreCase("--force")) force = true;
            else radius = Integer.parseInt(args[i]);
        }
        if (radius < 0 || radius > MAX_RADIUS) throw new IllegalArgumentException(t("err.regen.radius", MAX_RADIUS));
        String world = player.getLevel().getFolderName();
        if (add && !maintained(world)) throw new IllegalStateException(t("err.regen.notMaintained"));
        JsonObject all = state.getAsJsonObject("marks");
        JsonObject marks = all.has(world) ? all.getAsJsonObject(world) : new JsonObject();
        int cx = player.getFloorX() >> 4, cz = player.getFloorZ() >> 4;
        int changed = 0, refused = 0;
        List<String> claimNames = new ArrayList<>();
        for (int x = cx - radius; x <= cx + radius; x++) for (int z = cz - radius; z <= cz + radius; z++) {
            String key = x + "," + z;
            if (!add) {
                if (marks.remove(key) != null) changed++;
                continue;
            }
            JsonArray claims = claims(world, x, z);
            for (JsonElement claim : claims) {
                String name = claim.getAsJsonObject().get("name").getAsString();
                if (!claimNames.contains(name)) claimNames.add(name);
            }
            if (!claims.isEmpty() && !force) { refused++; continue; }
            JsonObject entry = new JsonObject();
            entry.add("claims", claims);
            marks.add(key, entry);
            changed++;
        }
        all.add(world, marks);
        save();
        player.sendMessage(t(add ? "msg.regen.marked" : "msg.regen.unmarked", changed, marks.size()));
        if (refused > 0) player.sendMessage(t("msg.regen.refused", refused, String.join(", ", claimNames)));
        else if (add && force && !claimNames.isEmpty()) player.sendMessage(t("msg.regen.forced", String.join(", ", claimNames)));
    }

    /** Claims reaching into the chunk. Without tokaLand there are none; a tokaLand that cannot answer stops the marking. */
    private JsonArray claims(String world, int x, int z) throws Exception {
        var land = plugin.getServer().getPluginManager().getPlugin("tokaLand");
        if (land == null) return new JsonArray();
        Object json = land.isEnabled() ? Links.call(land, "claimsInChunkJson", new Class[]{String.class, int.class, int.class}, world, x, z) : null;
        if (json == null) throw new IllegalStateException(t("err.landDisabled"));
        return JsonParser.parseString((String) json).getAsJsonArray();
    }

    /** /world marks：各世界的維護狀態與已標記區塊 */
    void list(CommandSender sender) {
        JsonObject all = state.getAsJsonObject("marks");
        for (JsonElement e : state.getAsJsonArray("maintenance")) sender.sendMessage(t("msg.regen.maintained", e.getAsString()));
        boolean any = false;
        for (var world : all.entrySet()) {
            JsonObject marks = world.getValue().getAsJsonObject();
            if (marks.size() == 0) continue;
            any = true;
            long claimed = marks.entrySet().stream().filter(m -> !m.getValue().getAsJsonObject().getAsJsonArray("claims").isEmpty()).count();
            String some = String.join(" ", marks.keySet().stream().limit(20).toList());
            sender.sendMessage(t("msg.regen.list", world.getKey(), marks.size(), claimed, some));
        }
        if (!any) sender.sendMessage(t("msg.regen.none"));
    }

    // ---- applying and restoring ----

    private record Plan(String world, List<int[]> chunks, List<String> claimIds, long createdAt) {}

    private final java.util.Map<String, Plan> plans = new java.util.HashMap<>();

    private Level idle(String world) {
        Level level = plugin.getServer().getLevelByName(world);
        if (level == null) throw new IllegalArgumentException(t("err.biome.notLoaded", world));
        if (!maintained(world)) throw new IllegalStateException(t("err.regen.notMaintained"));
        if (!level.getPlayers().isEmpty()) throw new IllegalStateException(t("err.regen.players"));
        return level;
    }

    private void unload(Level level, int x, int z) throws Exception {
        if (level.getChunkIfLoaded(x, z) == null) return;
        level.getProvider().saveChunk(x, z);
        if (!level.unloadChunk(x, z, false, false)) throw new IllegalStateException(t("err.regen.unload", x, z));
    }

    private Object land() {
        var land = plugin.getServer().getPluginManager().getPlugin("tokaLand");
        if (land == null || !land.isEnabled()) throw new IllegalStateException(t("err.landDisabled"));
        return land;
    }

    @SuppressWarnings("unchecked")
    private <T> T await(Object future) throws Exception {
        return ((java.util.concurrent.CompletableFuture<T>) future).get(30, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** /world regen <世界>：預覽；/world regen confirm：執行最後一次預覽 */
    void regen(CommandSender sender, String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException(t("err.usage.regen"));
        if (args[1].equalsIgnoreCase("confirm")) {
            Plan plan = plans.remove(sender.getName());
            if (plan == null || System.currentTimeMillis() - plan.createdAt() > 120_000L) throw new IllegalStateException(t("err.regen.noPlan"));
            run(sender, plan);
            return;
        }
        String world = args[1];
        Level level = idle(world);
        JsonObject all = state.getAsJsonObject("marks");
        if (!all.has(world) || all.getAsJsonObject(world).size() == 0) throw new IllegalStateException(t("msg.regen.none"));
        ChunkRecords.open(level);
        List<int[]> chunks = new ArrayList<>();
        List<String> claimIds = new ArrayList<>();
        List<String> names = new ArrayList<>();
        int limit = plugin.getConfig().getInt("regen.max-chunks", 1);
        int manual = 0, auto = 0, claimed = 0, later = 0;
        var marks = new ArrayList<>(all.getAsJsonObject(world).entrySet());
        marks.sort(java.util.Comparator.comparing(m -> m.getValue().getAsJsonObject().has("auto")));
        for (var mark : marks) {
            String[] at = mark.getKey().split(",");
            int x = Integer.parseInt(at[0]), z = Integer.parseInt(at[1]);
            JsonObject entry = mark.getValue().getAsJsonObject();
            boolean forced = !entry.getAsJsonArray("claims").isEmpty();
            // Claims are looked up again: a claim made after the marking keeps its chunk out.
            JsonArray now = claims(world, x, z);
            if (!now.isEmpty() && !forced) { claimed++; continue; }
            if (chunks.size() >= limit) { later++; continue; }
            for (JsonElement claim : now) {
                String id = claim.getAsJsonObject().get("id").getAsString();
                if (!claimIds.contains(id)) {
                    claimIds.add(id);
                    names.add(claim.getAsJsonObject().get("name").getAsString());
                }
            }
            if (entry.has("auto")) auto++; else manual++;
            chunks.add(new int[]{x, z});
        }
        if (claimed > 0) sender.sendMessage(t("msg.regen.skipped", claimed));
        if (chunks.isEmpty()) throw new IllegalStateException(t("msg.regen.none"));
        plans.put(sender.getName(), new Plan(level.getFolderName(), chunks, claimIds, System.currentTimeMillis()));
        sender.sendMessage(t("msg.regen.preview", world, chunks.size(), manual, auto));
        if (later > 0) sender.sendMessage(t("msg.regen.later", later, limit));
        if (!claimIds.isEmpty()) sender.sendMessage(t("msg.regen.forced", String.join(", ", names)));
    }

    /** Backs up everything first; nothing is deleted unless the whole backup is on disk. */
    private void run(CommandSender sender, Plan plan) throws Exception {
        Level level = idle(plan.world());
        ChunkRecords records = ChunkRecords.open(level);
        String id = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        var folder = plugin.getDataFolder().toPath().resolve("regen").resolve(id);
        java.nio.file.Files.createDirectories(folder);
        if (!plan.claimIds().isEmpty()) {
            Object json = Links.call(land(), "exportClaimsJson", new Class[]{List.class}, plan.claimIds());
            java.nio.file.Files.writeString(folder.resolve("claims.json"), (String) json);
        }
        try (var out = new java.io.DataOutputStream(java.nio.file.Files.newOutputStream(folder.resolve("chunks.bin")))) {
            out.writeUTF(plan.world());
            out.writeInt(plan.chunks().size());
            for (int[] chunk : plan.chunks()) {
                unload(level, chunk[0], chunk[1]);
                List<byte[][]> stored = records.read(chunk[0], chunk[1]);
                out.writeInt(chunk[0]);
                out.writeInt(chunk[1]);
                out.writeInt(stored.size());
                for (byte[][] record : stored) for (byte[] part : record) {
                    out.writeInt(part.length);
                    out.write(part);
                }
            }
        }
        // Claims go first: if tokaLand refuses, the map is still untouched.
        if (!plan.claimIds().isEmpty()) await(Links.call(land(), "removeClaims", new Class[]{List.class}, plan.claimIds()));
        for (int[] chunk : plan.chunks()) {
            unload(level, chunk[0], chunk[1]);
            records.replace(chunk[0], chunk[1], List.of());
            state.getAsJsonObject("marks").getAsJsonObject(plan.world()).remove(chunk[0] + "," + chunk[1]);
        }
        save();
        plugin.getLogger().info(t("log.regen.done", sender.getName(), plan.world(), plan.chunks().size(), id));
        sender.sendMessage(t("msg.regen.done", plan.chunks().size(), id));
    }

    /** /world restore <備份編號> */
    void restore(CommandSender sender, String[] args) throws Exception {
        if (args.length != 2 || !args[1].matches("[0-9-]+")) throw new IllegalArgumentException(t("err.usage.restore"));
        var folder = plugin.getDataFolder().toPath().resolve("regen").resolve(args[1]);
        if (!java.nio.file.Files.isDirectory(folder)) throw new IllegalArgumentException(t("err.regen.noBackup", args[1]));
        int count;
        try (var in = new java.io.DataInputStream(java.nio.file.Files.newInputStream(folder.resolve("chunks.bin")))) {
            Level level = idle(in.readUTF());
            ChunkRecords stored = ChunkRecords.open(level);
            count = in.readInt();
            for (int i = 0; i < count; i++) {
                int x = in.readInt(), z = in.readInt(), size = in.readInt();
                List<byte[][]> records = new ArrayList<>(size);
                for (int r = 0; r < size; r++) {
                    byte[] key = in.readNBytes(in.readInt());
                    byte[] value = in.readNBytes(in.readInt());
                    records.add(new byte[][]{key, value});
                }
                unload(level, x, z);
                stored.replace(x, z, records);
            }
        }
        sender.sendMessage(t("msg.regen.restored", count));
        var claimsFile = folder.resolve("claims.json");
        if (java.nio.file.Files.exists(claimsFile)) {
            int claims = await(Links.call(land(), "restoreClaims", new Class[]{String.class}, java.nio.file.Files.readString(claimsFile)));
            sender.sendMessage(t("msg.regen.claimsRestored", claims));
        }
    }
}
