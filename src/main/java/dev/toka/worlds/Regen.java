package dev.toka.worlds;

import cn.nukkit.Player;
import cn.nukkit.command.CommandSender;
import cn.nukkit.event.EventHandler;
import cn.nukkit.event.EventPriority;
import cn.nukkit.event.Listener;
import cn.nukkit.event.level.LevelLoadEvent;
import cn.nukkit.event.player.PlayerMoveEvent;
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
 * World maintenance: while a world is under maintenance no new terrain is generated and players cannot walk into chunks that
 * have none, and chunks can be marked for regeneration. Marking changes nothing in the map; it only records the chunk, and
 * for a chunk that a claim reaches into it takes --force and remembers which claims would have to go with it.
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
        for (Level level : plugin.getServer().getLevels().values()) apply(level);
    }

    private String t(String key, Object... args) { return messages.text(key, args); }

    private void save() throws Exception { store.save(KEY, state); }

    private boolean maintained(String world) {
        for (JsonElement e : state.getAsJsonArray("maintenance")) if (e.getAsString().equals(world)) return true;
        return false;
    }

    /** The core switch is looked up by name so an older core only refuses maintenance instead of failing to load. */
    private static boolean freeze(Level level, boolean on) {
        try {
            Level.class.getMethod("setGenerationFrozen", boolean.class).invoke(level, on);
            return true;
        } catch (ReflectiveOperationException missing) {
            return false;
        }
    }

    private void apply(Level level) {
        if (maintained(level.getFolderName()) && !freeze(level, true)) plugin.getLogger().warning(t("err.regen.core"));
    }

    @EventHandler public void loaded(LevelLoadEvent event) { apply(event.getLevel()); }

    /** Only looks at the chunk when a player crosses into another one of a maintained world. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void move(PlayerMoveEvent event) {
        var to = event.getTo();
        var from = event.getFrom();
        int x = to.getFloorX() >> 4, z = to.getFloorZ() >> 4;
        if ((from.getFloorX() >> 4) == x && (from.getFloorZ() >> 4) == z) return;
        Level level = to.getLevel();
        if (level == null || !maintained(level.getFolderName())) return;
        var chunk = level.getChunk(x, z, false);
        if (chunk != null && chunk.isPopulated()) return;
        event.setCancelled();
        event.getPlayer().sendActionBar(t("msg.regen.edge"));
    }

    /** /world maintain [世界] [on|off]；沒有指定世界時用玩家所在的世界 */
    void maintain(CommandSender sender, String[] args) throws Exception {
        String last = args.length > 1 ? args[args.length - 1] : "";
        boolean toggle = last.equalsIgnoreCase("on") || last.equalsIgnoreCase("off");
        boolean on = !last.equalsIgnoreCase("off");
        int words = args.length - 1 - (toggle ? 1 : 0);
        if (words > 1 || words == 0 && !(sender instanceof Player)) throw new IllegalArgumentException(t("err.usage.maintain"));
        Level level = words == 1 ? plugin.getServer().getLevelByName(args[1]) : ((Player) sender).getLevel();
        if (level == null) throw new IllegalArgumentException(t("err.biome.notLoaded", args[1]));
        if (!freeze(level, on)) throw new IllegalStateException(t("err.regen.core"));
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
}
