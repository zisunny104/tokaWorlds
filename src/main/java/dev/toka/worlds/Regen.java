package dev.toka.worlds;

import cn.nukkit.Player;
import cn.nukkit.command.CommandSender;
import cn.nukkit.event.EventHandler;
import cn.nukkit.event.EventPriority;
import cn.nukkit.event.Listener;
import cn.nukkit.event.entity.EntityLevelChangeEvent;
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
        prune();
    }

    /** At start and after each job; a restore that is reading a backup is left to finish first. */
    private void prune() {
        if (restoring != null) return;
        try {
            var deleted = Backups.prune(plugin.getDataFolder().toPath().resolve("regen"),
                    plugin.getConfig().getInt("regen.backup-days", 30),
                    plugin.getConfig().getLong("regen.backup-max-mb", 1024) << 20, java.time.LocalDateTime.now());
            if (!deleted.isEmpty()) plugin.getLogger().info(t("log.regen.pruned", deleted.size(), String.join(", ", deleted)));
        } catch (java.io.IOException failure) {
            plugin.getLogger().warning(t("log.regen.pruneFailed", failure.getMessage()));
        }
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
        sender.sendMessage(t(on ? "msg.regen.entered" : "msg.regen.left", level.getFolderName()));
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

    private Level loaded(String world) {
        Level level = plugin.getServer().getLevelByName(world);
        if (level == null) throw new IllegalArgumentException(t("err.biome.notLoaded", world));
        return level;
    }

    /** The world, only while nobody is in it. */
    private Level empty(String world) {
        Level level = loaded(world);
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
        if (args.length > 3) throw new IllegalArgumentException(t("err.usage.regen"));
        if (args.length < 2 || args[1].equalsIgnoreCase("status")) {
            sender.sendMessage(status());
            return;
        }
        String action = args[1].toLowerCase(java.util.Locale.ROOT);
        if (action.equals("pause") || action.equals("resume") || action.equals("cancel")) {
            control(sender, action);
            return;
        }
        if (action.equals("confirm")) {
            int delay = args.length == 3 ? Integer.parseInt(args[2]) : 0;
            if (delay < 0 || delay > 86_400) throw new IllegalArgumentException(t("err.delayRange"));
            if (job != null || restoring != null) throw new IllegalStateException(t("err.regen.running"));
            Plan plan = plans.remove(sender.getName());
            if (plan == null || System.currentTimeMillis() - plan.createdAt() > 120_000L) throw new IllegalStateException(t("err.regen.noPlan"));
            if (!maintained(plan.world())) throw new IllegalStateException(t("err.regen.notMaintained"));
            empty(plan.world());
            schedule(sender, plan, delay);
            sender.sendMessage(t("msg.regen.scheduled", plan.chunks().size(), delay));
            return;
        }
        String world = args[1];
        if (!maintained(world)) throw new IllegalStateException(t("err.regen.notMaintained"));
        Level level = empty(world);
        JsonObject all = state.getAsJsonObject("marks");
        if (!all.has(world) || all.getAsJsonObject(world).size() == 0) throw new IllegalStateException(t("msg.regen.none"));
        ChunkRecords.open(level);
        List<int[]> chunks = new ArrayList<>();
        List<String> claimIds = new ArrayList<>();
        List<String> names = new ArrayList<>();
        int limit = plugin.getConfig().getInt("regen.max-chunks", 64);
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

    private Job job;

    /** The world a restore is writing into, or null. */
    private String restoring;

    private void schedule(CommandSender sender, Plan plan, int delay) {
        if (job != null || restoring != null) throw new IllegalStateException(t("err.regen.running"));
        job = new Job(sender, plan);
        job.handle = plugin.getServer().getScheduler().scheduleDelayedRepeatingTask(plugin, job, Math.max(1, delay * 20), 1);
    }

    void control(CommandSender sender, String action) {
        if (job == null) throw new IllegalStateException(t("err.regen.noJob"));
        if (action.equals("cancel")) job.finish("msg.regen.cancelled");
        else if (action.equals("pause")) job.paused = true;
        else if (action.equals("resume")) job.paused = false;
        if (job != null) sender.sendMessage(t(job.paused ? "msg.regen.paused" : "msg.regen.progress", job.done, job.total));
        else sender.sendMessage(t("msg.regen.stopped"));
    }

    /** Nobody may enter a world while its chunks are being deleted. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void entering(EntityLevelChangeEvent event) {
        if (job != null && job.level != null && event.getEntity() instanceof Player player && event.getTarget() == job.level) {
            event.setCancelled();
            player.sendMessage(t("msg.regen.closed"));
        }
    }

    /**
     * One scheduled deletion, a few chunks per tick. Each chunk is written to the backup and flushed before it is deleted, so
     * stopping anywhere (cancel, a player in the world, a shutdown) leaves everything deleted so far restorable. A job is never
     * resumed by itself after a restart; the chunks not reached stay marked.
     */
    private final class Job implements Runnable {
        private final CommandSender sender;
        private final Plan plan;
        private final java.util.ArrayDeque<int[]> left;
        private int total;
        private int done;
        private boolean paused;
        private cn.nukkit.scheduler.TaskHandler handle;
        private Level level;
        private ChunkRecords records;
        private java.io.DataOutputStream out;
        private String id;

        Job(CommandSender sender, Plan plan) {
            this.sender = sender;
            this.plan = plan;
            this.left = new java.util.ArrayDeque<>(plan.chunks());
            this.total = plan.chunks().size();
        }

        private void start() throws Exception {
            Level target = empty(plan.world());
            // It may have waited for players to leave: drop chunks unmarked or newly claimed since.
            JsonObject marks = state.getAsJsonObject("marks").getAsJsonObject(plan.world());
            int before = left.size();
            for (var it = left.iterator(); it.hasNext(); ) {
                int[] chunk = it.next();
                boolean keep = marks.has(chunk[0] + "," + chunk[1]);
                if (keep) for (JsonElement claim : claims(plan.world(), chunk[0], chunk[1]))
                    keep &= plan.claimIds().contains(claim.getAsJsonObject().get("id").getAsString());
                if (!keep) it.remove();
            }
            total = left.size();
            if (total < before) sender.sendMessage(t("msg.regen.dropped", before - total));
            if (left.isEmpty()) return;
            records = ChunkRecords.open(target);
            id = java.time.LocalDateTime.now().format(Backups.ID);
            var folder = plugin.getDataFolder().toPath().resolve("regen").resolve(id);
            java.nio.file.Files.createDirectories(folder);
            if (!plan.claimIds().isEmpty()) {
                Object json = Links.call(land(), "exportClaimsJson", new Class[]{List.class}, plan.claimIds());
                java.nio.file.Files.writeString(folder.resolve("claims.json"), (String) json);
            }
            out = new java.io.DataOutputStream(java.nio.file.Files.newOutputStream(folder.resolve("chunks.bin")));
            out.writeUTF(plan.world());
            out.flush();
            // Claims go first: if tokaLand refuses, the map is still untouched.
            if (!plan.claimIds().isEmpty()) await(Links.call(land(), "removeClaims", new Class[]{List.class}, plan.claimIds()));
            level = target;
        }

        private int ticks;

        @Override public void run() {
            if (ticks++ % 20 == 0) bar(status());
            if (paused) return;
            try {
                if (level == null) {
                    // Not started yet: wait until the world is empty.
                    if (!loaded(plan.world()).getPlayers().isEmpty()) return;
                    start();
                    if (level == null) {
                        finish("msg.regen.stopped");
                        return;
                    }
                }
                for (int n = Math.max(1, plugin.getConfig().getInt("regen.chunks-per-tick", 1)); n > 0 && !left.isEmpty(); n--) {
                    empty(plan.world());
                    int[] chunk = left.peek();
                    unload(level, chunk[0], chunk[1]);
                    List<byte[][]> stored = records.read(chunk[0], chunk[1]);
                    out.writeInt(chunk[0]);
                    out.writeInt(chunk[1]);
                    out.writeInt(stored.size());
                    for (byte[][] record : stored) for (byte[] part : record) {
                        out.writeInt(part.length);
                        out.write(part);
                    }
                    out.flush();
                    records.replace(chunk[0], chunk[1], List.of());
                    plugin.forgetTile(plan.world(), chunk[0], chunk[1]);
                    state.getAsJsonObject("marks").getAsJsonObject(plan.world()).remove(chunk[0] + "," + chunk[1]);
                    left.poll();
                    done++;
                    if (total >= 4 && done % (total / 4) == 0 && done < total) sender.sendMessage(t("msg.regen.progress", done, total));
                }
                if (left.isEmpty()) finish("msg.regen.done");
            } catch (Exception failure) {
                plugin.getLogger().error(t("log.regen.failed"), failure);
                sender.sendMessage(t("err.show", failure.getMessage()));
                finish("msg.regen.cancelled");
            }
        }

        void finish(String message) {
            if (handle != null) handle.cancel();
            job = null;
            if (id != null) bar(t("ui.regen.barDone", plan.world(), done, total));
            try {
                if (out != null) out.close();
                save();
            } catch (Exception failure) {
                plugin.getLogger().error(t("log.regen.saveFailed"), failure);
            }
            if (id == null) {
                sender.sendMessage(t("msg.regen.stopped"));
                return;
            }
            plugin.getLogger().info(t("log.regen.done", sender.getName(), plan.world(), done, id));
            sender.sendMessage(t(message, done, id));
            prune();
        }
    }

    private void bar(String text) {
        for (Player player : plugin.getServer().getOnlinePlayers().values())
            if (player.hasPermission("tokaWorlds.admin")) player.sendActionBar(text);
    }

    boolean running() { return job != null; }

    boolean paused() { return job != null && job.paused; }

    /** One line on what is being done right now. */
    String status() {
        if (restoring != null) return t("ui.regen.restoring", restoring);
        if (job == null) return t("ui.regen.idle");
        Plan plan = job.plan;
        if (job.paused) return t("ui.regen.statusPaused", plan.world(), job.done, job.total);
        Level waitingFor = plugin.getServer().getLevelByName(plan.world());
        if (job.level == null && waitingFor != null && !waitingFor.getPlayers().isEmpty()) return t("ui.regen.statusWaiting", plan.world(), job.total);
        return t("ui.regen.statusRunning", plan.world(), job.done, job.total, job.done * 100 / Math.max(1, job.total));
    }

    List<String> maintainedWorlds() {
        List<String> names = new ArrayList<>();
        state.getAsJsonArray("maintenance").forEach(e -> names.add(e.getAsString()));
        return names;
    }

    /** Worlds with marked chunks and how many. */
    java.util.Map<String, Integer> markCounts() {
        java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
        for (var world : state.getAsJsonObject("marks").entrySet()) {
            int size = world.getValue().getAsJsonObject().size();
            if (size > 0) counts.put(world.getKey(), size);
        }
        return counts;
    }

    /** Deletes the marked chunks of a world, up to one batch, once it is empty; manually marked ones come first. */
    void apply(CommandSender sender, String world) throws Exception {
        JsonObject all = state.getAsJsonObject("marks");
        if (!all.has(world) || all.getAsJsonObject(world).size() == 0) throw new IllegalStateException(t("msg.regen.none"));
        Level level = loaded(world);
        ChunkRecords.open(level);
        int limit = plugin.getConfig().getInt("regen.max-chunks", 64);
        List<int[]> chunks = new ArrayList<>();
        List<String> claimIds = new ArrayList<>();
        var marks = new ArrayList<>(all.getAsJsonObject(world).entrySet());
        marks.sort(java.util.Comparator.comparing(m -> m.getValue().getAsJsonObject().has("auto")));
        for (var mark : marks) {
            if (chunks.size() >= limit) break;
            String[] at = mark.getKey().split(",");
            int x = Integer.parseInt(at[0]), z = Integer.parseInt(at[1]);
            boolean forced = !mark.getValue().getAsJsonObject().getAsJsonArray("claims").isEmpty();
            JsonArray now = claims(world, x, z);
            if (!now.isEmpty() && !forced) continue;
            for (JsonElement claim : now) {
                String id = claim.getAsJsonObject().get("id").getAsString();
                if (!claimIds.contains(id)) claimIds.add(id);
            }
            chunks.add(new int[]{x, z});
        }
        if (chunks.isEmpty()) throw new IllegalStateException(t("msg.regen.none"));
        schedule(sender, new Plan(world, chunks, claimIds, System.currentTimeMillis()), 0);
        sender.sendMessage(t("msg.regen.applying", world, chunks.size(), all.getAsJsonObject(world).size() - chunks.size()));
        if (!level.getPlayers().isEmpty()) sender.sendMessage(t("msg.regen.waiting", world));
    }

    record ProposalInfo(String id, String by, String world, int chunks, int claimed, String area) {}

    List<ProposalInfo> proposals() throws Exception {
        List<ProposalInfo> list = new ArrayList<>();
        if (!state.has("proposals")) return list;
        for (var entry : state.getAsJsonObject("proposals").entrySet()) {
            JsonObject proposal = entry.getValue().getAsJsonObject();
            String world = proposal.get("world").getAsString();
            int withClaims = 0, minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (JsonElement chunk : proposal.getAsJsonArray("chunks")) {
                String[] at = chunk.getAsString().split(",");
                int x = Integer.parseInt(at[0]), z = Integer.parseInt(at[1]);
                minX = Math.min(minX, x << 4); maxX = Math.max(maxX, (x << 4) + 15);
                minZ = Math.min(minZ, z << 4); maxZ = Math.max(maxZ, (z << 4) + 15);
                if (claimed(world, x, z)) withClaims++;
            }
            list.add(new ProposalInfo(entry.getKey(), proposal.get("by").getAsString(), world, proposal.getAsJsonArray("chunks").size(),
                    withClaims, "X " + minX + "~" + maxX + "、Z " + minZ + "~" + maxZ));
        }
        return list;
    }

    /** Backup ids with the world each one belongs to, newest first. */
    java.util.Map<String, String> backups() {
        java.util.Map<String, String> found = new java.util.LinkedHashMap<>();
        var root = plugin.getDataFolder().toPath().resolve("regen");
        if (!java.nio.file.Files.isDirectory(root)) return found;
        try (var folders = java.nio.file.Files.list(root)) {
            for (var folder : folders.sorted(java.util.Comparator.reverseOrder()).toList()) {
                if (found.size() >= 10) break;
                try (var in = new java.io.DataInputStream(java.nio.file.Files.newInputStream(folder.resolve("chunks.bin")))) {
                    found.put(folder.getFileName().toString(), in.readUTF());
                } catch (java.io.IOException unreadable) {
                    plugin.getLogger().warning(t("log.regen.badBackup", folder.getFileName().toString()));
                }
            }
        } catch (java.io.IOException failure) {
            plugin.getLogger().error(t("log.regen.failed"), failure);
        }
        return found;
    }

    void stop() {
        if (job != null) job.finish("msg.regen.cancelled");
        flush();
    }

    /** /world restore <備份編號> */
    void restore(CommandSender sender, String[] args) throws Exception {
        if (args.length == 1) {
            var found = backups();
            if (found.isEmpty()) sender.sendMessage(t("msg.regen.noBackups"));
            found.forEach((id, world) -> sender.sendMessage(t("msg.regen.backup", id, world)));
            return;
        }
        if (args.length != 2 || !args[1].matches("[0-9-]+")) throw new IllegalArgumentException(t("err.usage.restore"));
        if (job != null || restoring != null) throw new IllegalStateException(t("err.regen.running"));
        var folder = plugin.getDataFolder().toPath().resolve("regen").resolve(args[1]);
        if (!java.nio.file.Files.isDirectory(folder)) throw new IllegalArgumentException(t("err.regen.noBackup", args[1]));
        var in = new java.io.DataInputStream(new java.io.BufferedInputStream(java.nio.file.Files.newInputStream(folder.resolve("chunks.bin"))));
        String world = in.readUTF();
        Level level = empty(world);
        ChunkRecords stored = ChunkRecords.open(level);
        var claimsFile = folder.resolve("claims.json");
        var handle = new cn.nukkit.scheduler.TaskHandler[1];
        int[] count = {0}, ticks = {0};
        restoring = world;
        handle[0] = plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, () -> {
            try {
                empty(world);
                if (ticks[0]++ % 20 == 0) bar(t("ui.regen.barRestore", world, count[0]));
                int x;
                try {
                    x = in.readInt();
                } catch (java.io.EOFException end) {
                    handle[0].cancel();
                    restoring = null;
                    bar(t("ui.regen.barRestore", world, count[0]));
                    in.close();
                    sender.sendMessage(t("msg.regen.restored", count[0]));
                    if (java.nio.file.Files.exists(claimsFile)) {
                        int claims = await(Links.call(land(), "restoreClaims", new Class[]{String.class}, java.nio.file.Files.readString(claimsFile)));
                        sender.sendMessage(t("msg.regen.claimsRestored", claims));
                    }
                    return;
                }
                int z = in.readInt(), size = in.readInt();
                List<byte[][]> records = new ArrayList<>(size);
                for (int r = 0; r < size; r++) {
                    byte[] key = in.readNBytes(in.readInt());
                    byte[] value = in.readNBytes(in.readInt());
                    records.add(new byte[][]{key, value});
                }
                unload(level, x, z);
                stored.replace(x, z, records);
                plugin.forgetTile(world, x, z);
                count[0]++;
            } catch (Exception failure) {
                handle[0].cancel();
                restoring = null;
                plugin.getLogger().error(t("log.regen.failed"), failure);
                sender.sendMessage(t("err.show", failure.getMessage()));
            }
        }, 1);
    }

    // ---- proposals from the web page: they change nothing until an admin approves them ----

    /** Chunks that a claim reaches into, as "x,z", among the given ones; used by the web map. */
    boolean claimed(String world, int x, int z) throws Exception {
        return !claims(world, x, z).isEmpty();
    }

    java.util.Set<String> marked(String world) {
        JsonObject all = state.getAsJsonObject("marks");
        return all.has(world) ? new java.util.HashSet<>(all.getAsJsonObject(world).keySet()) : java.util.Set.of();
    }

    void propose(String world, String by, List<String> chunks) throws Exception {
        if (!state.has("proposals")) state.add("proposals", new JsonObject());
        JsonObject proposals = state.getAsJsonObject("proposals");
        if (proposals.size() >= 50) throw new IllegalStateException("too many proposals");
        int id = 1;
        while (proposals.has(String.valueOf(id))) id++;
        JsonObject proposal = new JsonObject();
        proposal.addProperty("world", world);
        proposal.addProperty("by", by);
        JsonArray list = new JsonArray();
        chunks.forEach(list::add);
        proposal.add("chunks", list);
        proposals.add(String.valueOf(id), proposal);
        save();
        plugin.getLogger().info(t("log.regen.proposal", by, world, chunks.size(), id));
        for (Player player : plugin.getServer().getOnlinePlayers().values())
            if (player.hasPermission("tokaWorlds.admin")) player.sendMessage(t("msg.regen.proposed", by, world, chunks.size(), id));
    }

    /** /world proposals｜approve <編號> [--force]｜reject <編號>. Approving deletes the whole batch once the world is empty. */
    void review(CommandSender sender, String action, String[] args) throws Exception {
        JsonObject proposals = state.has("proposals") ? state.getAsJsonObject("proposals") : new JsonObject();
        if (action.equals("proposals")) {
            if (proposals.size() == 0) sender.sendMessage(t("msg.regen.noProposals"));
            for (ProposalInfo p : proposals()) sender.sendMessage(t("msg.regen.proposal", p.id(), p.by(), p.world(), p.chunks(), p.claimed(), p.area()));
            return;
        }
        // The number may be left out when there is only one proposal.
        if (proposals.size() == 1 && (args.length < 2 || args[1].startsWith("--"))) {
            List<String> full = new ArrayList<>(List.of(args));
            full.add(1, proposals.keySet().iterator().next());
            args = full.toArray(new String[0]);
        }
        if (args.length < 2 || !proposals.has(args[1])) throw new IllegalArgumentException(t("err.usage.approve"));
        JsonObject proposal = proposals.getAsJsonObject(args[1]);
        if (action.equals("reject")) {
            proposals.remove(args[1]);
            save();
            sender.sendMessage(t("msg.regen.rejected", args[1]));
            return;
        }
        boolean force = args.length > 2 && args[2].equalsIgnoreCase("--force");
        if (job != null || restoring != null) throw new IllegalStateException(t("err.regen.running"));
        String world = proposal.get("world").getAsString();
        Level level = loaded(world);
        ChunkRecords.open(level);
        List<int[]> chunks = new ArrayList<>();
        List<String> claimIds = new ArrayList<>(), names = new ArrayList<>();
        JsonObject taken = new JsonObject();
        int refused = 0;
        for (JsonElement chunk : proposal.getAsJsonArray("chunks")) {
            String[] at = chunk.getAsString().split(",");
            int x = Integer.parseInt(at[0]), z = Integer.parseInt(at[1]);
            JsonArray found = claims(world, x, z);
            if (!found.isEmpty() && !force) { refused++; continue; }
            for (JsonElement claim : found) {
                String id = claim.getAsJsonObject().get("id").getAsString();
                if (claimIds.contains(id)) continue;
                claimIds.add(id);
                names.add(claim.getAsJsonObject().get("name").getAsString());
            }
            JsonObject entry = new JsonObject();
            entry.add("claims", found);
            taken.add(chunk.getAsString(), entry);
            chunks.add(new int[]{x, z});
        }
        if (chunks.isEmpty()) throw new IllegalStateException(t("err.regen.allClaimed", refused));
        int limit = plugin.getConfig().getInt("regen.max-chunks", 64);
        if (chunks.size() > limit) throw new IllegalStateException(t("err.regen.tooMany", chunks.size(), limit));
        JsonObject all = state.getAsJsonObject("marks");
        if (!all.has(world)) all.add(world, new JsonObject());
        for (var mark : taken.entrySet()) all.getAsJsonObject(world).add(mark.getKey(), mark.getValue());
        proposals.remove(args[1]);
        save();
        schedule(sender, new Plan(world, chunks, claimIds, System.currentTimeMillis()), 0);
        sender.sendMessage(t("msg.regen.approved", chunks.size(), refused, world));
        if (!claimIds.isEmpty()) sender.sendMessage(t("msg.regen.forced", String.join(", ", names)));
        if (!level.getPlayers().isEmpty()) sender.sendMessage(t("msg.regen.waiting", world));
    }
}
