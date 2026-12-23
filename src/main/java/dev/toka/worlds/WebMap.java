package dev.toka.worlds;

import cn.nukkit.Player;
import cn.nukkit.block.Block;
import cn.nukkit.command.CommandSender;
import cn.nukkit.event.EventHandler;
import cn.nukkit.event.EventPriority;
import cn.nukkit.event.Listener;
import cn.nukkit.event.block.BlockBreakEvent;
import cn.nukkit.event.block.BlockPlaceEvent;
import cn.nukkit.event.entity.EntityExplodeEvent;
import cn.nukkit.level.Level;
import cn.nukkit.level.format.generic.BaseFullChunk;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import dev.toka.i18n.Messages;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * A top-down map on a web page. With web.public anybody may look at what has been drawn; picking chunks needs a code an
 * admin makes in game, which lasts a while, is for one world, and can only hand in proposals: nothing in the map changes
 * until somebody approves them on the server. The web threads never touch the world: the map is drawn by the server thread
 * a few chunks per tick into the tile files the web threads serve, and proposals are queued back to it.
 */
final class WebMap implements Listener {
    private static final int MAX_SESSIONS = 8, MAX_RADIUS = 32, MAX_PROPOSAL = 2000, MAX_BODY = 40_000;
    private static final int DEFAULT_MINUTES = 30, MAX_MINUTES = 1440;

    private static final class Session {
        final String world, owner;
        final int minX, minZ, size;
        final String code;
        /** A standing code for the whole map: no radius, no world of its own, no counters. */
        final boolean admin;
        /** Whether the player who opened the page may edit roads from it. */
        final boolean edit;
        final long expires;
        final Set<String> claims = ConcurrentHashMap.newKeySet();
        final Set<String> marks = ConcurrentHashMap.newKeySet();
        volatile int done;
        int proposals, marked, edited;
        volatile boolean refresh, drawing;
        long refreshed;

        Session(String code, String world, String owner, int minX, int minZ, int size, boolean edit, long lifetime, boolean admin) {
            this.code = code;
            this.admin = admin;
            this.expires = System.currentTimeMillis() + lifetime;
            this.edit = edit;
            this.world = world;
            this.owner = owner;
            this.minX = minX;
            this.minZ = minZ;
            this.size = size;
        }
    }


    /** A road change made on the web: edit or add (the ends of its centre line, and for an add the class) or remove. */
    record RoadEdit(String by, String op, String id, int x1, int z1, int x2, int z2, String kind) {
        /** The road command of tokaTerrain that does it. */
        String command() {
            String ends = id + " " + x1 + " " + z1 + " " + x2 + " " + z2;
            return switch (op) {
                case "remove" -> "tokaterrain road remove " + id;
                case "add" -> "tokaterrain road add " + ends + " " + kind;
                default -> "tokaterrain road edit " + ends;
            };
        }
    }

    private final Main plugin;
    private final Regen regen;
    private final Messages messages;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private record MainTask(java.util.function.Supplier<String> job, java.util.concurrent.CompletableFuture<String> done) {}
    /** Work for the server thread whose outcome the page waits for: null is done, anything else is the reason it was not. */
    /** When an administrator code last asked for a redraw, by owner: one in 30 seconds. */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> adminRefreshed = new java.util.concurrent.ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<MainTask> mainTasks = new ConcurrentLinkedQueue<>();
    private final Map<Long, byte[]> colors = new java.util.HashMap<>();
    private final SecureRandom random = new SecureRandom();
    private HttpServer server;
    private ExecutorService workers;
    private String page;
    private boolean https;
    private TileCache cache;
    /**
     * Filling: the worlds still to go in this round, the one being drawn and the chunks it has left. A round covers every
     * chunk every loaded world has on disk; the next one starts later and picks up whatever is new.
     */
    private final java.util.ArrayDeque<String> fillWorlds = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<int[]> fillChunks = new java.util.ArrayDeque<>();
    private String filling;
    private volatile List<int[]> scanned;
    private Thread scanner;
    private volatile boolean stopped;
    private long nextRound;
    private int fillTurn;
    private static final long ROUND_REST = 3_600_000L;
    /** With players online only every this many turns draw. */
    private static final int BUSY_TURNS = 5;
    /** Chunks changed since they were drawn, as world, x, z. */
    private volatile DirtyQueue stale = new DirtyQueue(200_000);
    private Path dirtyFile;
    /** The worlds and the chunk of their spawn, noted by the server thread for the web threads. */
    private volatile Map<String, int[]> worlds = Map.of();
    private final MapLayers layers = new MapLayers();
    private final TileLod lods = new TileLod();
    private volatile Points points;
    /** Road edits made on the web, waiting for the server thread. */
    private record PendingRoad(RoadEdit edit, java.util.concurrent.CompletableFuture<RoadSave.Result> result) {}
    private final ConcurrentLinkedQueue<PendingRoad> roadEdits = new ConcurrentLinkedQueue<>();
    /** Wrong codes in the running minute, against guessing. */
    private int wrong;
    private long wrongMinute;
    private static final String CODE_LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final int CODE_LENGTH = 8, WRONG_LIMIT = 30;

    WebMap(Main plugin, Regen regen, Messages messages) {
        this.plugin = plugin;
        this.regen = regen;
        this.messages = messages;
    }

    private String t(String key, Object... args) { return messages.text(key, args); }

    static final List<String> PAGE_TEXTS = List.of("title", "loading", "tools", "move", "add", "remove", "clear", "refresh", "zoomOut", "zoomIn", "fold", "unfold", "picked", "cursor", "chunk", "legend", "legendPick", "legendClaim", "legendMark", "layers", "players", "heights", "connected", "retrying", "offline", "searchLayers", "anyLayer", "enabledLayers", "disabledLayers", "showAll", "hideAll", "resetLayers", "layerLabels", "chunkGrid", "opacity", "noLayers", "draftReady", "draftReview", "draftDrop", "draftApply", "draftConflict", "draftCopy", "draftFailed", "groupTerrain", "groupRoad", "groupRail", "groupAdmin", "groupOther", "contourThin", "contourNum", "contourRamp", "leaveAsk", "leaveSave", "leaveDrop", "leaveKeep", "regions", "facilities", "claims", "under", "edit", "point", "pointRough", "pointSent", "road", "roadAdd", "roadGeneral", "roadArterial", "roadSnap", "roadWhole", "roadApply", "roadUndo", "roadCancel", "roadDelete", "roadSent", "roadApplied", "roadSaved", "roadNotSaved", "roadFailed", "roadConfirm", "roadLength", "roadStart", "roadEnd", "roadPick", "roadSide", "roadAlong", "roadBox", "roadMerge", "roadOk", "roadBoxHint", "range", "rangeHint", "rangeClear", "rangeAdd", "rangeAll", "rangeAction", "rangeOverlap", "rangeMax", "rangeDel", "rangeAddHint", "copyAll", "pickFirst", "actNone", "actFlat", "actSea", "actLevel", "actKeep", "actTodo", "actY", "actYRange", "forget", "stored", "help", "helpGlobal", "helpTools", "helpRange", "helpRoad", "rangeWorld", "rangeBlocks", "rangeChunks", "rangeSize", "copy", "copied", "roadNothing", "roadTooMany", "roadPlanBox", "roadPlanMerge", "roadWorking", "send", "expired", "refused", "refreshView", "refreshViewTip", "refreshQueued", "refreshDone", "redrawing", "tooSoon", "sent", "world", "code", "enter", "readonly", "badCode", "selecting", "nothing", "size", "boxes", "close", "owner");

    /** The page in the current language; its texts are the web.* keys and are put in at every request, so a reload shows. */
    static byte[] localised(String page, Messages messages) {
        JsonObject texts = new JsonObject();
        for (String key : PAGE_TEXTS) {
            String full = "web." + key;
            texts.addProperty(key, messages.text(full));
        }
        // Gson writes < and > as escapes, so a text cannot end the script element.
        return page.replace("/*LANG*/", messages.language().replaceAll("[^A-Za-z0-9-]", "-"))
                .replace("/*TEXT*/{}", new com.google.gson.Gson().toJson(texts)).getBytes(StandardCharsets.UTF_8);
    }

    /** Does nothing unless the configuration turns the web page on. */
    void start() {
        var config = plugin.getConfig();
        if (!config.getBoolean("web.enabled", false)) return;
        try (InputStream html = getClass().getResourceAsStream("/web/map.html")) {
            page = new String(html.readAllBytes(), StandardCharsets.UTF_8);
            // Slow or stuck clients are dropped instead of holding a worker.
            System.setProperty("sun.net.httpserver.maxReqTime", "15");
            System.setProperty("sun.net.httpserver.maxRspTime", "60");
            InetSocketAddress address = new InetSocketAddress(config.getString("web.bind", "0.0.0.0"), config.getInt("web.port", 8805));
            String keystore = config.getString("web.keystore", "");
            if (keystore.isBlank()) {
                server = HttpServer.create(address, 16);
                plugin.getLogger().warning(t("log.web.plain"));
            } else {
                char[] password = config.getString("web.keystore-password", "").toCharArray();
                KeyStore keys = KeyStore.getInstance("PKCS12");
                try (InputStream in = Files.newInputStream(Path.of(keystore))) { keys.load(in, password); }
                KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                factory.init(keys, password);
                SSLContext tls = SSLContext.getInstance("TLS");
                tls.init(factory.getKeyManagers(), null, null);
                HttpsServer secure = HttpsServer.create(address, 16);
                secure.setHttpsConfigurator(new HttpsConfigurator(tls));
                server = secure;
                https = true;
            }
            workers = Executors.newFixedThreadPool(2, r -> { Thread thread = new Thread(r, "tokaWorlds-web"); thread.setDaemon(true); return thread; });
            server.setExecutor(workers);
            server.createContext("/", this::handle);
            points = new Points(plugin.getDataFolder().toPath().resolve("points.json"));
            cache = new TileCache(TileCache.folder(plugin.getDataFolder().toPath()));
            stale = new DirtyQueue(config.getInt("web.cache.dirty.max-queue", 200_000));
            dirtyFile = plugin.getDataFolder().toPath().resolve("dirty-chunks.txt");
            stale.load(dirtyFile);
            server.start();
            stopped = false;
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::fill, Math.max(1, config.getInt("web.cache.fill-ticks", 4)));
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::flush, 1200);
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::drain, 20);
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::redrawStale, Math.max(1, config.getInt("web.cache.dirty.interval-ticks", 10)));
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::redrawQueued, 10);
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::gatherLayers, 600);
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::gatherPlayers, Math.max(10, config.getInt("web.players.interval-ticks", 40)));
            // After the other plugins are up.
            plugin.getServer().getScheduler().scheduleDelayedTask(plugin, this::gatherLayers, 100);
            noteWorlds();
            plugin.getLogger().info(t("log.web.started", address.getPort()));
            prepareFont();
        } catch (Exception failure) {
            plugin.getLogger().error(t("log.web.failed"), failure);
            stop();
        }
    }

    /** Online players by world, as ready JSON for the web threads; spectators are left out. */
    private volatile Map<String, String> playerRows = Map.of();

    /** The height cache of tokaTerrain (soft dependency, by reflection): a region's file as it was last written, or null. */
    private byte[] heights(String world, int regionX, int regionZ) {
        if (!plugin.getConfig().getBoolean("web.heights.enabled", true)) return null;
        try {
            var terrain = plugin.getServer().getPluginManager().getPlugin("tokaTerrain");
            if (terrain == null || !terrain.isEnabled()) return null;
            return (byte[]) terrain.getClass().getMethod("heightRegion", String.class, int.class, int.class).invoke(terrain, world, regionX, regionZ);
        } catch (ReflectiveOperationException | RuntimeException missing) {
            return null;
        }
    }

    private boolean heightsAvailable() {
        if (!plugin.getConfig().getBoolean("web.heights.enabled", true)) return false;
        var terrain = plugin.getServer().getPluginManager().getPlugin("tokaTerrain");
        if (terrain == null || !terrain.isEnabled()) return false;
        try {
            terrain.getClass().getMethod("heightRegion", String.class, int.class, int.class);
            return true;
        } catch (NoSuchMethodException none) {
            return false;
        }
    }

    private boolean showPlayers() { return plugin.getConfig().getBoolean("web.players.enabled", true); }

    private void gatherPlayers() {
        if (!showPlayers()) {
            if (!playerRows.isEmpty()) playerRows = Map.of();
            return;
        }
        var byWorld = new java.util.HashMap<String, JsonArray>();
        for (Player player : plugin.getServer().getOnlinePlayers().values()) {
            if (!player.isOnline() || player.isSpectator() || player.getLevel() == null) continue;
            JsonObject row = new JsonObject();
            row.addProperty("name", player.getName());
            row.addProperty("x", player.getFloorX());
            row.addProperty("z", player.getFloorZ());
            byWorld.computeIfAbsent(player.getLevel().getFolderName(), k -> new JsonArray()).add(row);
        }
        var built = new java.util.HashMap<String, String>();
        byWorld.forEach((name, rows) -> built.put(name, rows.toString()));
        playerRows = built;
    }

    private void gatherLayers() {
        try {
            layers.update(layerRows("tokaRegions"), layerRows("tokaLand"),
                    Overlays.read(plugin.getDataFolder().toPath().resolve("overlays"),
                            (file, reason) -> plugin.getLogger().warning(t("log.web.layersFailed", file + ": " + reason))));
        } catch (RuntimeException failure) {
            plugin.getLogger().warning(t("log.web.layersFailed", String.valueOf(failure.getMessage())));
        }
    }

    /** What a plugin has to show on the map; nothing when it is missing or older. */
    private String layerRows(String name) {
        var other = plugin.getServer().getPluginManager().getPlugin(name);
        if (other == null || !other.isEnabled()) return "[]";
        try {
            return (String) other.getClass().getMethod("mapLayerJson").invoke(null);
        } catch (NoSuchMethodException older) {
            return "[]";
        } catch (ReflectiveOperationException failure) {
            Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
            plugin.getLogger().warning(t("log.web.layersFailed", name + ": " + cause.getMessage()));
            return "[]";
        }
    }

    private Path fontFile() { return plugin.getDataFolder().toPath().resolve("web").resolve("font.woff2"); }

    /** Gets the font once, off the server thread; a failure only means the page uses system fonts. */
    private void prepareFont() {
        var config = plugin.getConfig();
        String url = config.getString("web.font.url", ""), sha256 = config.getString("web.font.sha256", "");
        Path target = fontFile();
        if (url.isBlank() || sha256.isBlank() || Files.exists(target)) return;
        String entry = config.getString("web.font.entry", "zh_hant.otf.woff2");
        Thread thread = new Thread(() -> {
            try {
                WebFont.fetch(url, sha256, entry, target);
                plugin.getLogger().info(t("log.web.fontReady"));
            } catch (Exception failure) {
                plugin.getLogger().warning(t("log.web.fontFailed", failure.getMessage()));
            }
        }, "tokaWorlds-font");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        stopped = true;
        // The scan reads the database of a world, which is closed after the plugins.
        if (scanner != null) try {
            scanner.join(5000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (server != null) server.stop(0);
        if (workers != null) workers.shutdownNow();
        server = null;
        sessions.clear();
        flush();
    }

    private void flush() {
        if (cache == null) return;
        try {
            cache.flush();
            if (dirtyFile != null) stale.save(dirtyFile);
        } catch (IOException failure) {
            plugin.getLogger().warning(t("log.web.cacheFailed", failure.getMessage()));
        }
    }

    /** The tile of a chunk is out of date; it is drawn again the next time it is needed. */
    void forget(String world, int x, int z) {
        if (cache != null && plugin.getConfig().getBoolean("web.cache.dirty.enabled", true)) stale.add(folder(world), x, z);
    }

    /** Other plugins may pass the level's name; the cache and the queue use its folder name. */
    private String folder(String world) {
        Level level = plugin.getServer().getLevelByName(world);
        return level == null ? world : level.getFolderName();
    }

    /** The chunks in the rectangle changed (chunk coordinates, corners in any order); they are drawn again soon. */
    void forgetArea(String world, int x1, int z1, int x2, int z2) {
        if (cache != null && plugin.getConfig().getBoolean("web.cache.dirty.enabled", true)) stale.addArea(folder(world), x1, z1, x2, z2);
    }

    /**
     * Draws a few of the changed chunks again, oldest first, at a rate set in web.cache.dirty. The old tile is only ever
     * replaced: a chunk with no terrain (or a world that is not loaded) keeps what it had.
     */
    private void redrawStale() {
        if (!plugin.getConfig().getBoolean("web.cache.dirty.enabled", true)) return;
        if (stale.takeOverflow()) plugin.getLogger().warning(t("log.web.dirtyFull"));
        if (stale.size() == 0 || plugin.getServer().getTicksPerSecond() < 18) return;
        int per = Math.max(1, plugin.getConfig().getInt("web.cache.dirty.per-run", 4));
        if (!plugin.getServer().getOnlinePlayers().isEmpty()) per = Math.max(1, per / 2);
        for (String[] at : stale.poll(per)) {
            Level level = plugin.getServer().getLevelByName(at[0]);
            if (level == null) continue;
            try {
                tile(level, Integer.parseInt(at[1]), Integer.parseInt(at[2]), true);
            } catch (Exception failure) {
                plugin.getLogger().warning(t("log.web.drawFailed", at[1] + "," + at[2], failure.getMessage()));
            }
        }
    }

    private boolean ownUnload;

    /** A chunk unloaded with changes. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void unloading(cn.nukkit.event.level.ChunkUnloadEvent event) {
        if (ownUnload) return;
        var chunk = event.getChunk();
        if (chunk instanceof BaseFullChunk full && full.hasChanged() && chunk.getProvider() != null && chunk.getProvider().getLevel() != null)
            forget(chunk.getProvider().getLevel().getFolderName(), chunk.getX(), chunk.getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void burnt(cn.nukkit.event.block.BlockBurnEvent event) { changed(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void spread(cn.nukkit.event.block.BlockSpreadEvent event) { changed(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void formed(cn.nukkit.event.block.BlockFormEvent event) { changed(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void faded(cn.nukkit.event.block.BlockFadeEvent event) { changed(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void grown(cn.nukkit.event.block.BlockGrowEvent event) { changed(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void decayed(cn.nukkit.event.block.LeavesDecayEvent event) { changed(event.getBlock()); }

    /** A redraw to do: the chunks of one world, nearest first. Old tiles stay until a changed one replaces them. */
    private record RedrawJob(String world, java.util.ArrayDeque<int[]> chunks) {}

    private final java.util.ArrayDeque<RedrawJob> redraws = new java.util.ArrayDeque<>();
    private final ConcurrentLinkedQueue<RedrawJob> scannedRedraws = new ConcurrentLinkedQueue<>();
    private int redrawTurn;

    /**
     * Asks for the tiles of a world (no radius) or of the square of chunks around the sender to be drawn again, a few chunks
     * at a time. The cache is never emptied: a chunk with no terrain keeps its old tile, and a tile is replaced only when
     * the new picture differs.
     */
    void redraw(CommandSender sender, String[] args) throws Exception {
        if (cache == null) throw new IllegalStateException(t("err.web.disabled"));
        if (args.length > 1 && args[1].equalsIgnoreCase("area")) {
            // /world redraw area <world> <x1> <z1> <x2> <z2>, block coordinates: queued like any changed chunk.
            Level target = args.length == 7 ? plugin.getServer().getLevelByName(args[2]) : null;
            if (target == null) throw new IllegalArgumentException(t("err.usage.redrawArea"));
            int x1 = Integer.parseInt(args[3]) >> 4, z1 = Integer.parseInt(args[4]) >> 4, x2 = Integer.parseInt(args[5]) >> 4, z2 = Integer.parseInt(args[6]) >> 4;
            long count = ((long) Math.abs(x2 - x1) + 1) * (Math.abs(z2 - z1) + 1);
            int taken = stale.addArea(target.getFolderName(), x1, z1, x2, z2);
            sender.sendMessage(t("msg.web.redrawRect", target.getFolderName(), taken, count));
            plugin.getLogger().info(t("log.web.redrawRect", target.getFolderName(), sender.getName(), taken));
            return;
        }
        Level level = args.length > 1 ? plugin.getServer().getLevelByName(args[1]) : sender instanceof Player player ? player.getLevel() : null;
        if (level == null) throw new IllegalArgumentException(t("err.usage.redraw"));
        int radius = args.length > 2 ? Integer.parseInt(args[2]) : 0;
        if (radius < 0 || radius > 512) throw new IllegalArgumentException(t("err.usage.redraw"));
        String world = level.getFolderName();
        var center = sender instanceof Player player && player.getLevel() == level ? player : level.getSpawnLocation();
        int cx = center.getFloorX() >> 4, cz = center.getFloorZ() >> 4;
        if (radius > 0) {
            var chunks = new ArrayList<int[]>();
            for (int x = cx - radius; x <= cx + radius; x++) for (int z = cz - radius; z <= cz + radius; z++) chunks.add(new int[]{x, z});
            ChunkIndex.order(chunks, cx, cz);
            redraws.add(new RedrawJob(world, new java.util.ArrayDeque<>(chunks)));
            sender.sendMessage(t("msg.web.redrawArea", world, chunks.size(), radius));
        } else {
            ChunkIndex.Source source = ChunkIndex.of(level);
            var spawn = level.getSpawnLocation();
            int sx = spawn.getFloorX() >> 4, sz = spawn.getFloorZ() >> 4;
            Thread scan = new Thread(() -> {
                try {
                    List<int[]> chunks = source.chunks(() -> !stopped);
                    ChunkIndex.order(chunks, sx, sz);
                    scannedRedraws.add(new RedrawJob(world, new java.util.ArrayDeque<>(chunks)));
                } catch (Exception failure) {
                    plugin.getLogger().warning(t("log.web.drawFailed", world, failure.getMessage()));
                }
            }, "tokaWorlds-redraw-scan");
            scan.setDaemon(true);
            scan.start();
            sender.sendMessage(t("msg.web.redrawWorld", world));
        }
        plugin.getLogger().info(t("log.web.redraw", world, sender.getName(), radius));
    }

    /** Works through the queued redraws at a gentle rate; nothing is dropped from the cache. */
    private void redrawQueued() {
        RedrawJob found;
        while ((found = scannedRedraws.poll()) != null) redraws.add(found);
        if (redraws.isEmpty() || plugin.getServer().getTicksPerSecond() < 18) return;
        if (!plugin.getServer().getOnlinePlayers().isEmpty() && ++redrawTurn % BUSY_TURNS != 0) return;
        RedrawJob job = redraws.peek();
        Level level = plugin.getServer().getLevelByName(job.world());
        int draws = Math.max(1, plugin.getConfig().getInt("web.chunks-per-tick", 2));
        for (int n = 0; n < draws && level != null; n++) {
            int[] at = job.chunks().poll();
            if (at == null) break;
            try {
                tile(level, at[0], at[1], true);
            } catch (Exception failure) {
                plugin.getLogger().warning(t("log.web.drawFailed", at[0] + "," + at[1], failure.getMessage()));
            }
        }
        if (level == null || job.chunks().isEmpty()) {
            redraws.poll();
            flush();
            plugin.getLogger().info(t("log.web.redrawDone", job.world()));
        }
    }

    /** New terrain is drawn without waiting for the next round. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void populated(cn.nukkit.event.level.ChunkPopulateEvent event) {
        forget(event.getLevel().getFolderName(), event.getChunk().getX(), event.getChunk().getZ());
    }

    private void changed(cn.nukkit.block.Block block) {
        if (block.getLevel() != null) forget(block.getLevel().getFolderName(), block.getFloorX() >> 4, block.getFloorZ() >> 4);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void placed(BlockPlaceEvent event) { changed(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void broken(BlockBreakEvent event) { changed(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void exploded(EntityExplodeEvent event) { event.getBlockList().forEach(this::changed); }

    /** The tile from the cache, or drawn and remembered; null where there is no terrain. A chunk loaded for this is unloaded again without saving. */
    private byte[] tile(Level level, int x, int z, boolean redraw) throws IOException {
        String world = level.getFolderName();
        if (!redraw) {
            byte[] kept = cache.get(world, x, z);
            if (kept != null) return kept;
        }
        boolean loaded = level.getChunkIfLoaded(x, z) != null;
        BaseFullChunk chunk = level.getChunk(x, z, false);
        byte[] drawn = null;
        if (chunk != null && chunk.isGenerated()) {
            drawn = pixels(level, chunk, edge(level, x, z - 1));
            // A redraw writes only what changed.
            byte[] old = redraw ? cache.get(world, x, z) : null;
            if (old == null || !java.util.Arrays.equals(old, drawn)) cache.put(world, x, z, drawn);
        }
        if (!loaded && chunk != null) unload(level, x, z);
        return drawn;
    }

    /** Our own unload is not a change by anyone: without this flag every drawn chunk would queue itself again. */
    private void unload(Level level, int x, int z) {
        ownUnload = true;
        try {
            level.unloadChunk(x, z, true, false);
        } finally {
            ownUnload = false;
        }
    }

    /** The surface heights of the southmost row of a chunk, for the shading of the chunk south of it; null without terrain. */
    private int[] edge(Level level, int x, int z) {
        boolean loaded = level.getChunkIfLoaded(x, z) != null;
        BaseFullChunk chunk = level.getChunk(x, z, false);
        int[] row = null;
        if (chunk != null && chunk.isGenerated()) {
            row = new int[16];
            for (int i = 0; i < 16; i++) row[i] = surface(level, chunk, i, 15);
        }
        if (!loaded && chunk != null) unload(level, x, z);
        return row;
    }

    /**
     * Draws everything the loaded worlds have, a chunk at a time: spawn first, outwards. It goes on while players are
     * online, only slower, and rests while the server is behind.
     */
    private void fill() {
        if (!plugin.getConfig().getBoolean("web.cache.fill", true) || plugin.getServer().getTicksPerSecond() < 18) return;
        if (++fillTurn < (plugin.getServer().getOnlinePlayers().isEmpty() ? 1 : BUSY_TURNS)) return;
        fillTurn = 0;
        if (filling == null) {
            nextWorld();
            return;
        }
        Level level = plugin.getServer().getLevelByName(filling);
        if (level == null) {
            filling = null;
            fillChunks.clear();
            return;
        }
        if (scanner != null) {
            if (scanner.isAlive()) return;
            scanner = null;
            if (scanned != null) fillChunks.addAll(scanned);
            scanned = null;
        }
        // Already cached chunks cost almost nothing, so several are skipped in one go.
        for (int skip = 0; skip < 64; skip++) {
            int[] at = fillChunks.poll();
            if (at == null) {
                filling = null;
                flush();
                return;
            }
            try {
                if (cache.get(filling, at[0], at[1]) != null) continue;
                tile(level, at[0], at[1], false);
            } catch (Exception failure) {
                plugin.getLogger().warning(t("log.web.drawFailed", at[0] + "," + at[1], failure.getMessage()));
            }
            return;
        }
    }

    /** Takes the next world of the round and lists its chunks off the server thread. */
    private void nextWorld() {
        if (fillWorlds.isEmpty()) {
            if (System.currentTimeMillis() < nextRound) return;
            nextRound = System.currentTimeMillis() + ROUND_REST;
            // The world people join comes first; the rest can take their time.
            Level main = plugin.getServer().getDefaultLevel();
            if (main != null) fillWorlds.add(main.getFolderName());
            plugin.getServer().getLevels().values().forEach(level -> {
                if (level != main) fillWorlds.add(level.getFolderName());
            });
        }
        String name = fillWorlds.poll();
        Level level = name == null ? null : plugin.getServer().getLevelByName(name);
        if (level == null) return;
        try {
            ChunkIndex.Source source = ChunkIndex.of(level);
            var spawn = level.getSpawnLocation();
            int x = spawn.getFloorX() >> 4, z = spawn.getFloorZ() >> 4;
            filling = name;
            scanner = new Thread(() -> {
                try {
                    List<int[]> chunks = source.chunks(() -> !stopped);
                    ChunkIndex.order(chunks, x, z);
                    scanned = chunks;
                } catch (Exception failure) {
                    plugin.getLogger().warning(t("log.web.drawFailed", name, failure.getMessage()));
                }
            }, "tokaWorlds-scan");
            scanner.setDaemon(true);
            scanner.start();
        } catch (Exception failure) {
            plugin.getLogger().warning(t("log.web.drawFailed", name, failure.getMessage()));
        }
    }

    private void noteWorlds() {
        var found = new java.util.TreeMap<String, int[]>();
        for (Level level : plugin.getServer().getLevels().values()) {
            var spawn = level.getSpawnLocation();
            found.put(level.getFolderName(), new int[]{spawn.getFloorX() >> 4, spawn.getFloorZ() >> 4});
        }
        worlds = found;
    }

    private void drain() {
        noteWorlds();
        sessions.values().removeIf(session -> System.currentTimeMillis() > session.expires);
        for (Session session : sessions.values()) {
            if (!session.refresh || session.drawing) continue;
            session.refresh = false;
            Level level = plugin.getServer().getLevelByName(session.world);
            if (level != null) draw(level, session, true);
        }
        for (MainTask task; (task = mainTasks.poll()) != null; ) {
            String outcome;
            try {
                outcome = task.job().get();
            } catch (RuntimeException failure) {
                outcome = String.valueOf(failure.getMessage());
            }
            task.done().complete(outcome);
        }
        for (PendingRoad pending; (pending = roadEdits.poll()) != null; ) {
            // Planning is saved whoever is online: the code was checked when the request came, and no block changes here.
            var edit = pending.edit();
            var result = saveRoad(edit);
            pending.result().complete(result);
            plugin.getLogger().info(t("log.web.road", edit.by(), edit.command(), result.ok() ? "ok" : "FAILED: " + result.reason()));
            // The map shows the new road list at once, not on the next regular gathering.
            if (result.ok()) plugin.getServer().getScheduler().scheduleDelayedTask(plugin, this::gatherLayers, 5);
        }
    }

    /** Has the server thread do a job and waits for its outcome (null when it went through); a job that is not reached in time is reported as such. */
    private String onMain(java.util.function.Supplier<String> job) {
        var task = new MainTask(job, new java.util.concurrent.CompletableFuture<>());
        mainTasks.add(task);
        try {
            return task.done().get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException | InterruptedException | java.util.concurrent.ExecutionException late) {
            return t("err.web.noAnswer");
        }
    }

    /** The answer a page reads: whether it was saved, and when not why. */
    private static void answer(HttpExchange exchange, String reason) throws IOException { answer(exchange, reason, 0); }

    private static void answer(HttpExchange exchange, String reason, int count) throws IOException {
        JsonObject answer = new JsonObject();
        answer.addProperty("count", count);
        answer.addProperty("ok", reason == null);
        answer.addProperty("reason", reason == null ? "" : reason);
        send(exchange, 200, "application/json", answer.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** The plan file of tokaTerrain, or null when that plugin is not there. */
    private Path roadPlan() {
        var terrain = plugin.getServer().getPluginManager().getPlugin("tokaTerrain");
        if (terrain == null || !terrain.isEnabled()) return null;
        return terrain.getDataFolder().toPath().resolve(terrain.getConfig().getString("roads.plan", "roads-full.csv"));
    }

    /** Runs the road command as the console, listening to what it says, and reads the plan back. */
    private RoadSave.Result saveRoad(RoadEdit edit) {
        Path plan = roadPlan();
        if (plan == null) return RoadSave.Result.failed("tokaTerrain is not running");
        var said = new StringBuilder();
        var console = plugin.getServer().getConsoleSender();
        var listener = (CommandSender) java.lang.reflect.Proxy.newProxyInstance(CommandSender.class.getClassLoader(), new Class<?>[]{CommandSender.class}, (proxy, method, args) -> {
            if (method.getName().equals("sendMessage") && args != null && args.length == 1) {
                String line = args[0] instanceof cn.nukkit.lang.TextContainer container ? container.getText() : String.valueOf(args[0]);
                said.append(line.replaceAll("\u00a7.", "")).append(' ');
                return null;
            }
            try { return method.invoke(console, args); } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
        });
        return RoadSave.apply(edit, plan, command -> {
            plugin.getServer().dispatchCommand(listener, command);
            return said.toString();
        });
    }

    /** The owner name of a standing code's session: "web:" and the last four characters of the code. */
    static final String STANDING = "web:", ARTERIAL = "\u5e79\u9053";

    /** /world web [世界] [半徑]：以所在位置（主控台為出生點）為中心畫地圖並給出連結 */
    /** /world web check: what the web map stands on, one line each, so a fault is found without reading the log. */
    private void check(CommandSender sender) {
        java.util.function.BiConsumer<String, String> line = (label, value) -> sender.sendMessage(t("msg.web.checkLine", t(label), value));
        line.accept("msg.web.check.server", server == null ? t("msg.web.check.stopped") : String.valueOf(server.getAddress().getPort()) + (https ? " https" : " http") + (plugin.getConfig().getBoolean("web.public", false) ? " " + t("msg.web.check.public") : ""));
        line.accept("msg.web.check.sessions", sessions.size() + "/" + MAX_SESSIONS);
        try {
            line.accept("msg.web.check.codes", String.valueOf(tokens().list().size()));
        } catch (RuntimeException broken) {
            line.accept("msg.web.check.codes", broken.getMessage());
        }
        Path plan = roadPlan();
        if (plan == null) line.accept("msg.web.check.plan", t("msg.web.check.noTerrain"));
        else {
            String state;
            try {
                long rows = Files.readAllLines(plan, StandardCharsets.UTF_8).stream().filter(l -> !l.isBlank() && !l.startsWith("#")).count();
                state = plan.getFileName() + ": " + rows + (Files.isWritable(plan) ? "" : " " + t("msg.web.check.readonly"));
            } catch (IOException | RuntimeException unreadable) {
                state = plan.getFileName() + ": " + unreadable.getMessage();
            }
            line.accept("msg.web.check.plan", state);
        }
        line.accept("msg.web.check.queue", mainTasks.size() + " / " + roadEdits.size());
        line.accept("msg.web.check.cache", lods.size() + " lod, " + sessions.values().stream().filter(x -> x.drawing).count() + " " + t("msg.web.check.drawing"));
    }

    /** /world web token create|show|revoke: standing codes for the whole map, for the console and tokaWorlds.edit only. */
    private void token(CommandSender sender, String[] args) throws IOException {
        if (sender instanceof Player && !sender.hasPermission("tokaWorlds.edit")) throw new IllegalStateException(t("err.web.tokenPermission"));
        String action = args.length > 2 ? args[2].toLowerCase(java.util.Locale.ROOT) : "";
        switch (action) {
            case "create" -> {
                String code = tokens().create(sender.getName());
                sender.sendMessage(t("msg.web.tokenNew", code));
                plugin.getLogger().info(t("log.web.tokenNew", sender.getName(), code.substring(code.length() - 4)));
            }
            case "show" -> {
                var all = tokens().list();
                if (all.isEmpty()) sender.sendMessage(t("msg.web.tokenNone"));
                var format = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm");
                for (var e : all) sender.sendMessage(t("msg.web.tokenRow", e.tail(), format.format(new java.util.Date(e.created())), e.by()));
            }
            case "revoke" -> {
                if (args.length < 4) throw new IllegalArgumentException(t("err.usage.webToken"));
                int gone = tokens().revoke(args[3]);
                if (gone == 0) throw new IllegalArgumentException(t("err.web.tokenNone", args[3]));
                sender.sendMessage(t("msg.web.tokenRevoked", args[3], gone));
                plugin.getLogger().info(t("log.web.tokenRevoked", sender.getName(), args[3], gone));
            }
            default -> throw new IllegalArgumentException(t("err.usage.webToken"));
        }
    }

    void open(CommandSender sender, String[] args) {
        if (args.length > 1 && args[1].equalsIgnoreCase("check")) {
            if (sender instanceof Player && !sender.hasPermission("tokaWorlds.edit")) throw new IllegalStateException(t("err.web.tokenPermission"));
            check(sender);
            return;
        }
        if (args.length > 1 && args[1].equalsIgnoreCase("token")) {
            try {
                token(sender, args);
            } catch (IOException broken) {
                throw new IllegalStateException(t("err.web.tokenFile", broken.getMessage()));
            }
            return;
        }
        if (server == null) throw new IllegalStateException(t("err.web.disabled"));
        Level level = args.length > 1 ? plugin.getServer().getLevelByName(args[1]) : sender instanceof Player player ? player.getLevel() : null;
        if (level == null) throw new IllegalArgumentException(t("err.usage.web"));
        int radius = args.length > 2 ? Integer.parseInt(args[2]) : 8;
        if (radius < 1 || radius > MAX_RADIUS) throw new IllegalArgumentException(t("err.regen.radius", MAX_RADIUS));
        if (sessions.size() >= MAX_SESSIONS) throw new IllegalStateException(t("err.web.full"));
        var center = sender instanceof Player player && player.getLevel() == level ? player : level.getSpawnLocation();
        int cx = center.getFloorX() >> 4, cz = center.getFloorZ() >> 4;
        var letters = new StringBuilder();
        for (int i = 0; i < CODE_LENGTH; i++) letters.append(CODE_LETTERS.charAt(random.nextInt(CODE_LETTERS.length())));
        String token = letters.toString();
        // Codes live in memory only: a restart ends every session, and at most MAX_SESSIONS are open at once.
        long minutes = Math.max(1, Math.min(MAX_MINUTES, plugin.getConfig().getInt("web.session-minutes", DEFAULT_MINUTES)));
        Session session = new Session(token, level.getFolderName(), sender.getName(), cx - radius, cz - radius, radius * 2 + 1,
                sender.hasPermission("tokaWorlds.edit"), minutes * 60_000L, false);
        session.marks.addAll(regen.marked(session.world));
        sessions.put(token, session);
        draw(level, session, false);
        String base = plugin.getConfig().getString("web.public-url", "");
        if (base.isBlank()) base = (https ? "https" : "http") + "://" + host() + ":" + server.getAddress().getPort();
        sender.sendMessage(t("msg.web.link", base.replaceAll("/+$", "") + "/#" + token, minutes, token));
    }

    /** web.bind or server-ip when one is set, otherwise an address of this machine; nothing outside is asked. */
    private String host() {
        for (String set : new String[]{plugin.getConfig().getString("web.bind", ""), plugin.getServer().getIp()})
            if (set != null && !set.isBlank() && !set.equals("0.0.0.0") && !set.equals("::")) return set;
        List<InetAddress> found = new ArrayList<>();
        try {
            for (NetworkInterface card : Collections.list(NetworkInterface.getNetworkInterfaces()))
                if (card.isUp() && !card.isLoopback() && !card.isVirtual()) found.addAll(Collections.list(card.getInetAddresses()));
        } catch (SocketException unreadable) {
            // the placeholder below is used
        }
        String best = best(found);
        return best != null ? best : t("msg.web.address");
    }

    /** A public IPv4 address before a private one; null when there is neither. */
    static String best(List<InetAddress> addresses) {
        String local = null;
        for (InetAddress address : addresses) {
            if (!(address instanceof Inet4Address) || address.isLoopbackAddress() || address.isLinkLocalAddress()) continue;
            if (!address.isSiteLocalAddress()) return address.getHostAddress();
            if (local == null) local = address.getHostAddress();
        }
        return local;
    }

    /** Cached tiles are taken at once (many per tick); only the missing or refreshed ones are drawn, a few per tick. */
    private void draw(Level level, Session session, boolean redraw) {
        var handle = new cn.nukkit.scheduler.TaskHandler[1];
        int total = session.size * session.size;
        session.done = 0;
        session.drawing = true;
        handle[0] = plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, () -> {
            int draws = Math.max(1, plugin.getConfig().getInt("web.chunks-per-tick", 2));
            for (int taken = 0; draws > 0 && taken < 256 && session.done < total; taken++) {
                int x = session.minX + session.done % session.size, z = session.minZ + session.done / session.size;
                try {
                    byte[] tile = redraw ? null : cache.get(session.world, x, z);
                    if (tile == null) {
                        tile = tile(level, x, z, true);
                        draws--;
                    }
                    if (tile != null && regen.claimed(session.world, x, z)) session.claims.add(x + "," + z);
                } catch (Exception failure) {
                    plugin.getLogger().warning(t("log.web.drawFailed", x + "," + z, failure.getMessage()));
                }
                session.done++;
            }
            if (session.done >= total || !sessions.containsValue(session) || !plugin.getServer().getLevels().containsValue(level)) {
                session.drawing = false;
                flush();
                handle[0].cancel();
            }
        }, 1);
    }

    /**
     * 16×16 RGB seen from above, coloured like the in-game map: the highest block that has a map colour, lighter where the
     * ground rises towards the south and darker where it falls. The first row is compared with {@code above}, the last row of
     * the chunk to the north, and stays level only where that chunk has no terrain.
     */
    private byte[] pixels(Level level, BaseFullChunk chunk, int[] above) {
        byte[] rgb = new byte[16 * 16 * 3];
        int bottom = level.getMinBlockY();
        int[] north = above == null ? new int[16] : above;
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int y = surface(level, chunk, x, z);
            byte[] color = y < bottom ? new byte[3] : colorAt(chunk, x, y, z);
            int shade = (z == 0 && above == null) || y == north[x] ? 220 : y > north[x] ? 255 : 180;
            if (y >= bottom && water(chunk.getBlockId(x, y, z))) {
                // Water is shaded by depth, with the checker dither of the in-game map between the steps.
                int depth = 1;
                while (depth < 12 && y - depth >= bottom && water(chunk.getBlockId(x, y - depth, z))) depth++;
                double step = depth * 0.1 + ((x + z) & 1) * 0.2;
                shade = step < 0.5 ? 255 : step > 0.9 ? 180 : 220;
            }
            north[x] = y;
            for (int c = 0; c < 3; c++) rgb[(z * 16 + x) * 3 + c] = (byte) ((color[c] & 0xff) * shade / 255);
        }
        return rgb;
    }

    /** The highest block with a map colour, or one under the bottom of the world when there is none. */
    private int surface(Level level, BaseFullChunk chunk, int x, int z) {
        int bottom = level.getMinBlockY();
        // Not the cached height: bulk writes leave it stale, and the map would show what lies under the new surface.
        int y = chunk.getHighestBlockAt(x, z, false);
        // Seen from above, a world with a roof (bedrock on top, as in the nether) is all roof: look under it.
        if (y > bottom && chunk.getBlockId(x, y, z) == Block.BEDROCK) {
            int under = y;
            while (under > bottom && chunk.getBlockId(x, under, z) != 0) under--;
            if (under > bottom) y = under;
        }
        // Air, glass and other blocks without a map colour show what is under them.
        for (; y >= bottom; y--) if (chunk.getBlockId(x, y, z) != 0 && colorAt(chunk, x, y, z).length > 0) return y;
        return bottom - 1;
    }

    private byte[] colorAt(BaseFullChunk chunk, int x, int y, int z) {
        int id = chunk.getBlockId(x, y, z), meta = chunk.getBlockData(x, y, z);
        return colors.computeIfAbsent((long) id << 32 | meta, k -> color(id, meta));
    }

    private static boolean water(int id) {
        return id == cn.nukkit.block.BlockID.WATER || id == cn.nukkit.block.BlockID.STILL_WATER;
    }

    /** RGB, or empty for a block that has no map colour. */
    private static byte[] color(int id, int meta) {
        try {
            var color = Block.get(id, meta).getColor();
            if (color.getAlpha() == 0) return new byte[0];
            return new byte[]{(byte) color.getRed(), (byte) color.getGreen(), (byte) color.getBlue()};
        } catch (RuntimeException unknown) {
            return new byte[]{90, 90, 90};
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("X-Frame-Options", "DENY");
            headers.set("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; font-src 'self'");
            String path = exchange.getRequestURI().getPath(), method = exchange.getRequestMethod();
            if (method.equals("GET") && path.equals("/")) {
                sendPacked(exchange, "text/html; charset=utf-8", localised(page, messages));
                return;
            }
            // The font holds nothing about the world, and a style sheet cannot send the key.
            if (method.equals("GET") && path.equals("/font.woff2") && Files.exists(fontFile())) {
                headers.set("Cache-Control", "public, max-age=604800");
                send(exchange, 200, "font/woff2", Files.readAllBytes(fontFile()));
                return;
            }
            // The code travels in a header, never in the address.
            String key = exchange.getRequestHeaders().getFirst("X-Key"), ip = ip(exchange);
            Session session = null;
            if (key != null && !key.isEmpty()) {
                if (guessing() || tooManyFrom(ip)) {
                    send(exchange, 429, "text/plain", new byte[0]);
                    return;
                }
                session = sessions.get(key.toUpperCase(java.util.Locale.ROOT));
                if (session != null && System.currentTimeMillis() > session.expires) session = null;
                if (session == null) {
                    var standing = tokens().find(key);
                    if (standing != null) {
                        session = standing(standing, exchange);
                        if (!method.equals("GET") || path.equals("/api/info")) plugin.getLogger().info(t("log.web.admin", standing.tail(), ip, method + " " + path));
                    }
                }
                if (session == null) {
                    missed();
                    missedFrom(ip);
                    plugin.getLogger().warning(t("log.web.adminFail", ip, path));
                    send(exchange, 403, "text/plain", new byte[0]);
                    return;
                }
            }
            boolean open = plugin.getConfig().getBoolean("web.public", false);
            if (session == null && !open) {
                send(exchange, 403, "text/plain", new byte[0]);
                return;
            }
            // Without being public a code shows its own world only.
            if (method.equals("GET") && path.equals("/api/info")) {
                JsonObject info = new JsonObject(), list = new JsonObject();
                Session own = session;
                worlds.forEach((name, spawn) -> {
                    if (open || own.admin || name.equals(own.world)) list.add(name, pair(spawn[0], spawn[1]));
                });
                info.add("worlds", list);
                info.addProperty("players", showPlayers());
                info.addProperty("heights", heightsAvailable());
                info.addProperty("queued", stale.size());
                if (session != null) {
                    info.addProperty("world", session.world);
                    int[] spawn = worlds.get(session.world);
                    info.add("center", session.admin && spawn != null ? pair(spawn[0], spawn[1]) : pair(session.minX + session.size / 2, session.minZ + session.size / 2));
                    info.addProperty("drawing", session.drawing);
                    info.addProperty("edit", session.edit);
                    info.addProperty("admin", session.admin);
                    info.add("claims", array(session.claims));
                    info.add("marks", array(session.admin ? regen.marked(session.world) : session.marks));
                }
                send(exchange, 200, "application/json", info.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (method.equals("GET") && path.equals("/api/region")) {
                var query = query(exchange.getRequestURI().getQuery());
                String world = query.get("world");
                int[] at = chunk(query.get("x") + "," + query.get("z"));
                if (world == null || at == null || !worlds.containsKey(world) || !open && !session.admin && !world.equals(session.world)) {
                    send(exchange, 400, "text/plain", new byte[0]);
                    return;
                }
                int lod = TileLod.level(query.get("lod"));
                if (lod < 0) {
                    send(exchange, 400, "text/plain", new byte[0]);
                    return;
                }
                String stamp = cache.stamp(world, at[0], at[1]);
                if (stamp == null) {
                    send(exchange, 204, "text/plain", new byte[0]);
                    return;
                }
                if (lod > 0) {
                    if (notModified(exchange, stamp + "-l" + lod)) return;
                    byte[] small = lods.get(cache, world, at[0], at[1], lod, stamp);
                    if (small == null) {
                        send(exchange, 204, "text/plain", new byte[0]);
                        return;
                    }
                    headers.set("Content-Encoding", "gzip");
                    send(exchange, 200, "application/octet-stream", small);
                    return;
                }
                if (notModified(exchange, stamp)) return;
                byte[] file = cache.stored(world, at[0], at[1]);
                if (file == null) {
                    send(exchange, 204, "text/plain", new byte[0]);
                    return;
                }
                headers.set("Content-Encoding", "gzip");
                send(exchange, 200, "application/octet-stream", file);
                return;
            }
            // Many regions in one answer, so a map zoomed far out asks a few times instead of a few hundred.
            if (method.equals("GET") && path.equals("/api/regions")) {
                var query = query(exchange.getRequestURI().getQuery());
                String world = query.get("world");
                int lod = TileLod.level(query.get("lod"));
                int[][] places = RegionBatch.places(query.get("r"));
                if (world == null || places == null || lod < 0 || !worlds.containsKey(world) || !open && !session.admin && !world.equals(session.world)) {
                    send(exchange, 400, "text/plain", new byte[0]);
                    return;
                }
                String[] stamps = new String[places.length];
                StringBuilder version = new StringBuilder();
                for (int i = 0; i < places.length; i++) {
                    stamps[i] = cache.stamp(world, places[i][0], places[i][1]);
                    version.append(stamps[i]).append(';');
                }
                if (notModified(exchange, Integer.toHexString(version.toString().hashCode()) + "-b" + lod + "-" + places.length)) return;
                var entries = new ArrayList<RegionBatch.Entry>();
                for (int i = 0; i < places.length; i++) {
                    byte[] body = stamps[i] == null ? null : lod > 0 ? lods.get(cache, world, places[i][0], places[i][1], lod, stamps[i]) : cache.stored(world, places[i][0], places[i][1]);
                    entries.add(new RegionBatch.Entry(places[i][0], places[i][1], stamps[i], body));
                }
                // Every body is gzip already; the whole is sent as it is and the page unpacks each one.
                send(exchange, 200, "application/octet-stream", RegionBatch.frame(entries));
                return;
            }
            // Only the versions: a page that holds pictures asks whether they changed, and fetches only those that did.
            if (method.equals("GET") && path.equals("/api/stamps")) {
                var query = query(exchange.getRequestURI().getQuery());
                String world = query.get("world");
                int[][] places = RegionBatch.places(query.get("r"));
                if (world == null || places == null || !worlds.containsKey(world) || !open && !session.admin && !world.equals(session.world)) {
                    send(exchange, 400, "text/plain", new byte[0]);
                    return;
                }
                JsonObject found = new JsonObject();
                for (int[] at : places) {
                    String stamp = cache.stamp(world, at[0], at[1]);
                    found.addProperty(at[0] + "," + at[1], stamp == null ? "" : stamp);
                }
                headers.set("Cache-Control", "no-store");
                send(exchange, 200, "application/json", found.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (method.equals("GET") && path.equals("/api/layers")) {
                String world = query(exchange.getRequestURI().getQuery()).get("world");
                if (world == null || !worlds.containsKey(world) || !open && !session.admin && !world.equals(session.world)) {
                    send(exchange, 400, "text/plain", new byte[0]);
                    return;
                }
                byte[] json = layers.json(world).getBytes(StandardCharsets.UTF_8);
                if (notModified(exchange, Integer.toHexString(java.util.Arrays.hashCode(json)) + "-" + json.length)) return;
                sendPacked(exchange, "application/json", json);
                return;
            }
            if (method.equals("GET") && path.equals("/api/heights")) {
                var query = query(exchange.getRequestURI().getQuery());
                String world = query.get("world");
                int[] at = chunk(query.get("x") + "," + query.get("z"));
                if (world == null || at == null || !worlds.containsKey(world) || !open && !session.admin && !world.equals(session.world)) {
                    send(exchange, 400, "text/plain", new byte[0]);
                    return;
                }
                byte[] file = heights(world, at[0], at[1]);
                if (file == null) {
                    send(exchange, 204, "text/plain", new byte[0]);
                    return;
                }
                if (notModified(exchange, Integer.toHexString(java.util.Arrays.hashCode(file)) + "-" + file.length)) return;
                headers.set("Content-Encoding", "gzip");
                send(exchange, 200, "application/octet-stream", file);
                return;
            }
            if (method.equals("GET") && path.equals("/api/players")) {
                String world = query(exchange.getRequestURI().getQuery()).get("world");
                if (world == null || !worlds.containsKey(world) || !open && !session.admin && !world.equals(session.world)) {
                    send(exchange, 400, "text/plain", new byte[0]);
                    return;
                }
                send(exchange, 200, "application/json", playerRows.getOrDefault(world, "[]").getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (session == null) {
                send(exchange, 403, "text/plain", new byte[0]);
                return;
            }
            if (method.equals("POST") && path.equals("/api/refresh")) {
                if (session.admin) {
                    // An administrator draws again what the page shows, through the same queue as /world redraw area.
                    RefreshArea shown = RefreshArea.parse(new String(exchange.getRequestBody().readNBytes(64), StandardCharsets.US_ASCII));
                    if (shown == null || cache == null) {
                        send(exchange, 400, "text/plain", new byte[0]);
                        return;
                    }
                    long now = System.currentTimeMillis();
                    Long last = adminRefreshed.get(session.owner);
                    if (last != null && now - last < 30_000L) {
                        send(exchange, 429, "text/plain", new byte[0]);
                        return;
                    }
                    if (shown.tooLarge()) {
                        answer(exchange, t("err.web.refreshTooBig", RefreshArea.MAX_CHUNKS), 0);
                        return;
                    }
                    adminRefreshed.put(session.owner, now);
                    String world = session.world, by = session.owner;
                    int[] taken = new int[1];
                    String failed = onMain(() -> {
                        taken[0] = stale.addArea(world, shown.x1() >> 4, shown.z1() >> 4, shown.x2() >> 4, shown.z2() >> 4);
                        return null;
                    });
                    if (failed == null) plugin.getLogger().info(t("log.web.refreshArea", by, world, shown.x1() + "," + shown.z1() + "," + shown.x2() + "," + shown.z2(), ip, taken[0]));
                    answer(exchange, failed, taken[0]);
                    return;
                }
                synchronized (session) {
                    if (session.drawing || System.currentTimeMillis() - session.refreshed < 30_000L) {
                        send(exchange, 429, "text/plain", new byte[0]);
                        return;
                    }
                    session.refreshed = System.currentTimeMillis();
                    // Reported as unfinished at once, so the page waits for the new picture.
                    session.drawing = true;
                    session.refresh = true;
                }
                plugin.getLogger().info(t("log.web.refresh", session.owner, session.world, ip));
                send(exchange, 200, "text/plain", new byte[0]);
                return;
            }
            if (method.equals("GET") && path.equals("/api/points")) {
                var found = new JsonArray();
                for (var point : points.in(session.world)) {
                    JsonObject row = new JsonObject();
                    row.addProperty("id", point.id());
                    row.addProperty("x", point.x());
                    row.addProperty("z", point.z());
                    row.addProperty("exact", point.exact());
                    row.addProperty("note", point.note());
                    found.add(row);
                }
                send(exchange, 200, "application/json", found.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (method.equals("POST") && path.equals("/api/point")) {
                int[] at = block(new String(exchange.getRequestBody().readNBytes(32), StandardCharsets.US_ASCII));
                synchronized (session) {
                    if (at == null || !session.admin && session.marked >= 50) {
                        send(exchange, 400, "text/plain", new byte[0]);
                        return;
                    }
                    session.marked++;
                }
                String world = session.world, by = session.owner;
                answer(exchange, onMain(() -> {
                    try {
                        var added = points.add(world, at[0], null, at[1], false, by, "");
                        if (added == null) return t("err.web.notSaved");
                        var maker = plugin.getServer().getPlayerExact(by);
                        if (maker != null) maker.sendMessage(t("msg.point.web", added.id(), added.x(), added.z()));
                        plugin.getLogger().info(t("log.web.point", by, world, at[0] + "," + at[1], added.id()));
                        return null;
                    } catch (Exception failure) {
                        plugin.getLogger().warning(t("log.web.pointFailed", String.valueOf(failure.getMessage())));
                        return String.valueOf(failure.getMessage());
                    }
                }));
                return;
            }
            if (method.equals("POST") && path.equals("/api/road")) {
                RoadEdit wanted = session.edit ? road(session.owner, new String(exchange.getRequestBody().readNBytes(96), StandardCharsets.US_ASCII)) : null;
                synchronized (session) {
                    if (wanted == null || !session.admin && session.edited >= 1000) {
                        send(exchange, session.edit ? 400 : 403, "text/plain", new byte[0]);
                        return;
                    }
                    session.edited++;
                }
                var pending = new PendingRoad(wanted, new java.util.concurrent.CompletableFuture<>());
                roadEdits.add(pending);
                // The answer says whether the plan was really saved and read back; the page shows it.
                RoadSave.Result result;
                try {
                    result = pending.result().get(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException | InterruptedException | java.util.concurrent.ExecutionException late) {
                    // Not reached yet: take it back so it cannot be saved later behind a "failed" page.
                    result = roadEdits.remove(pending) ? RoadSave.Result.failed("no answer from the server in time, nothing was saved")
                            : RoadSave.Result.failed("sent, but the answer did not come in time: reload the page to see the plan");
                }
                JsonObject answer = new JsonObject();
                answer.addProperty("ok", result.ok());
                answer.addProperty("reason", result.reason());
                send(exchange, 200, "application/json", answer.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (method.equals("POST") && path.equals("/api/propose")) {
                byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
                List<String> chunks = body.length > MAX_BODY ? null : parse(session.world, new String(body, StandardCharsets.US_ASCII));
                synchronized (session) {
                    if (chunks == null || !session.admin && session.proposals >= 5) {
                        send(exchange, 400, "text/plain", new byte[0]);
                        return;
                    }
                    session.proposals++;
                }
                String world = session.world, by = session.owner;
                answer(exchange, onMain(() -> {
                    try {
                        regen.propose(world, by, chunks);
                        plugin.getLogger().info(t("log.web.proposal", by, world, chunks.size()));
                        return null;
                    } catch (Exception failure) {
                        plugin.getLogger().warning(t("log.web.proposalFailed", failure.getMessage()));
                        return String.valueOf(failure.getMessage());
                    }
                }));
                return;
            }
            send(exchange, 404, "text/plain", new byte[0]);
        }
    }

    /** The standing code in this request: a session of its own for the world the page is showing. */
    private Session standing(AdminTokens.Entry entry, HttpExchange exchange) {
        String asked = exchange.getRequestHeaders().getFirst("X-World");
        var names = worlds.keySet();
        String world = asked != null && names.contains(asked) ? asked : names.stream().sorted().findFirst().orElse("");
        return new Session("", world, STANDING + entry.tail(), 0, 0, 0, true, Long.MAX_VALUE / 2, true);
    }

    private AdminTokens tokens;

    private synchronized AdminTokens tokens() {
        if (tokens == null) {
            try {
                tokens = new AdminTokens(plugin.getDataFolder().toPath().resolve("admin-tokens.json"));
            } catch (IOException | RuntimeException broken) {
                throw new IllegalStateException(t("err.web.tokenFile", broken.getMessage()));
            }
        }
        return tokens;
    }

    /** The address of the visitor: the header named in web.proxy-header (behind a proxy) or the connection itself. */
    private String ip(HttpExchange exchange) {
        String header = plugin.getConfig().getString("web.proxy-header", "");
        String value = header.isBlank() ? null : exchange.getRequestHeaders().getFirst(header);
        if (value != null && !value.isBlank()) return value.split(",")[0].trim();
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    /** Wrong codes per address in the running minute. */
    private final Map<String, int[]> wrongFrom = new ConcurrentHashMap<>();

    private boolean tooManyFrom(String ip) {
        int[] seen = wrongFrom.get(ip);
        return seen != null && seen[0] == System.currentTimeMillis() / 60_000 && seen[1] >= Math.max(1, plugin.getConfig().getInt("web.wrong-per-minute", 10));
    }

    private void missedFrom(String ip) {
        long minute = System.currentTimeMillis() / 60_000;
        if (wrongFrom.size() > 5000) wrongFrom.clear();
        wrongFrom.compute(ip, (k, seen) -> seen == null || seen[0] != minute ? new int[]{(int) minute, 1} : new int[]{seen[0], seen[1] + 1});
    }

    private synchronized boolean guessing() {
        if (System.currentTimeMillis() / 60_000 != wrongMinute) {
            wrongMinute = System.currentTimeMillis() / 60_000;
            wrong = 0;
        }
        return wrong >= WRONG_LIMIT;
    }

    private synchronized void missed() {
        wrong++;
    }

    private static JsonArray pair(int a, int b) {
        JsonArray array = new JsonArray();
        array.add(a);
        array.add(b);
        return array;
    }

    private static Map<String, String> query(String text) {
        var found = new java.util.HashMap<String, String>();
        if (text != null) for (String part : text.split("&")) {
            int at = part.indexOf('=');
            if (at > 0) found.put(part.substring(0, at), part.substring(at + 1));
        }
        return found;
    }

    /**
     * "edit,id,x1,z1,x2,z2", "add,id,x1,z1,x2,z2,g|a" (g a general road, a an arterial) or "remove,id":
     * the ends are those of the centre line, which must run along x or along z. Null when it is anything else.
     */
    static RoadEdit road(String by, String text) {
        String id = "[A-Za-z0-9-]{1,24}", n = "-?[0-9]{1,6}";
        if (text.matches("remove," + id)) return new RoadEdit(by, "remove", text.substring(7), 0, 0, 0, 0, "");
        boolean add = text.matches("add," + id + "(," + n + "){4},[ga]");
        if (!add && !text.matches("edit," + id + "(," + n + "){4}")) return null;
        String[] part = text.split(",");
        int x1 = Integer.parseInt(part[2]), z1 = Integer.parseInt(part[3]), x2 = Integer.parseInt(part[4]), z2 = Integer.parseInt(part[5]);
        if ((x1 == x2) == (z1 == z2)) return null;
        // The class words of tokaTerrain's road command: the arterial and the general road.
        return new RoadEdit(by, part[0], part[1], x1, z1, x2, z2, add ? (part[6].equals("a") ? ARTERIAL : "\u4e00\u822c") : "");
    }

    /** "x,z" of a block within reason, or null. */
    static int[] block(String text) {
        if (!text.matches("-?\\d{1,8},-?\\d{1,8}")) return null;
        int comma = text.indexOf(',');
        return new int[]{Integer.parseInt(text.substring(0, comma)), Integer.parseInt(text.substring(comma + 1))};
    }

    /** /world point list|add [說明]|tp|set|note|remove：規劃用的編號定位點 */
    void point(CommandSender sender, String[] args) throws Exception {
        if (points == null) throw new IllegalStateException(t("err.web.disabled"));
        String action = args.length > 1 ? args[1].toLowerCase(java.util.Locale.ROOT) : "list";
        if (action.equals("list")) {
            if (points.all().isEmpty()) sender.sendMessage(t("msg.point.none"));
            for (var p : points.all()) sender.sendMessage(t("msg.point.line", p.id(), p.world(), p.x(), p.y() == null ? "-" : p.y(), p.z(),
                    t(p.exact() ? "msg.point.exact" : "msg.point.rough"), p.note()));
            return;
        }
        if (action.equals("add")) {
            Player player = player(sender);
            var added = points.add(player.getLevel().getFolderName(), player.getFloorX(), player.getFloorY(), player.getFloorZ(), true,
                    player.getName(), words(args, 2));
            if (added == null) throw new IllegalStateException(t("err.point.full"));
            sender.sendMessage(t("msg.point.saved", added.id(), added.x(), added.y(), added.z()));
            return;
        }
        if (args.length < 3) throw new IllegalArgumentException(t("err.usage.point"));
        var p = points.get(Integer.parseInt(args[2]));
        if (p == null) throw new IllegalArgumentException(t("err.point.unknown", args[2]));
        switch (action) {
            case "teleport", "tp" -> teleport(player(sender), p);
            case "set" -> {
                Player player = player(sender);
                var moved = new Points.Point(p.id(), player.getLevel().getFolderName(), player.getFloorX(), player.getFloorY(),
                        player.getFloorZ(), true, player.getName(), p.note());
                points.put(moved);
                sender.sendMessage(t("msg.point.saved", moved.id(), moved.x(), moved.y(), moved.z()));
            }
            case "note" -> {
                points.put(new Points.Point(p.id(), p.world(), p.x(), p.y(), p.z(), p.exact(), p.by(), words(args, 3)));
                sender.sendMessage(t("msg.point.noted", p.id()));
            }
            case "remove" -> {
                points.remove(p.id());
                sender.sendMessage(t("msg.point.removed", p.id()));
            }
            default -> throw new IllegalArgumentException(t("err.usage.point"));
        }
    }

    private Player player(CommandSender sender) {
        if (sender instanceof Player player) return player;
        throw new IllegalStateException(t("err.point.playerOnly"));
    }

    private static String words(String[] args, int from) {
        String text = args.length > from ? String.join(" ", java.util.Arrays.copyOfRange(args, from, args.length)) : "";
        return text.length() > 40 ? text.substring(0, 40) : text;
    }

    /** To the point itself, or for a rough one to the top of the ground there (below a roof such as the nether's). */
    private void teleport(Player player, Points.Point p) {
        Level level = plugin.getServer().getLevelByName(p.world());
        if (level == null) throw new IllegalStateException(t("err.point.world", p.world()));
        double y;
        if (p.y() != null) y = p.y();
        else {
            BaseFullChunk chunk = level.getChunk(p.x() >> 4, p.z() >> 4, false);
            if (chunk == null || !chunk.isGenerated()) throw new IllegalStateException(t("err.point.terrain"));
            int top = chunk.getHighestBlockAt(p.x() & 15, p.z() & 15), bottom = level.getMinBlockY();
            if (chunk.getBlockId(p.x() & 15, top, p.z() & 15) == Block.BEDROCK) {
                while (top > bottom && chunk.getBlockId(p.x() & 15, top, p.z() & 15) != 0) top--;
                while (top > bottom && chunk.getBlockId(p.x() & 15, top, p.z() & 15) == 0) top--;
            }
            y = top + 1;
        }
        player.teleport(new cn.nukkit.level.Location(p.x() + 0.5, y, p.z() + 0.5, player.yaw, player.pitch, level));
        player.sendMessage(t("msg.point.arrived", p.id()));
    }

    /** "x,z" as two numbers within reason, or null. */
    static int[] chunk(String text) {
        if (!text.matches("-?\\d{1,7},-?\\d{1,7}")) return null;
        int comma = text.indexOf(',');
        return new int[]{Integer.parseInt(text.substring(0, comma)), Integer.parseInt(text.substring(comma + 1))};
    }

    /** "x,z;x,z" limited to drawn chunks of the world; null when anything else is in it. */
    private List<String> parse(String world, String body) throws IOException {
        List<String> chunks = new ArrayList<>();
        var regions = new java.util.HashMap<String, Set<Integer>>();
        for (String part : body.split(";")) {
            int[] at = chunk(part);
            if (at == null || chunks.size() >= MAX_PROPOSAL) return null;
            String region = (at[0] >> 5) + "." + (at[1] >> 5);
            Set<Integer> drawn = regions.get(region);
            if (drawn == null) regions.put(region, drawn = cache.drawn(world, at[0] >> 5, at[1] >> 5));
            if (!drawn.contains(TileCache.index(at[0], at[1]))) return null;
            if (!chunks.contains(part)) chunks.add(part);
        }
        return chunks.isEmpty() ? null : chunks;
    }

    private static JsonArray array(Set<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    /** Answers 304 when the browser already holds this version; otherwise marks the answer to be revalidated, not stored blindly. */
    private static boolean notModified(HttpExchange exchange, String stamp) throws IOException {
        String tag = "\"" + stamp + "\"";
        var headers = exchange.getResponseHeaders();
        headers.set("Cache-Control", "no-cache");
        headers.set("ETag", tag);
        if (!tag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) return false;
        exchange.sendResponseHeaders(304, -1);
        return true;
    }

    /** Text bodies are gzipped when the browser accepts it. */
    private static void sendPacked(HttpExchange exchange, String type, byte[] body) throws IOException {
        String accept = exchange.getRequestHeaders().getFirst("Accept-Encoding");
        if (accept != null && accept.contains("gzip") && body.length > 512) {
            var out = new java.io.ByteArrayOutputStream(body.length / 3);
            try (var gzip = new java.util.zip.GZIPOutputStream(out)) { gzip.write(body); }
            body = out.toByteArray();
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            exchange.getResponseHeaders().set("Vary", "Accept-Encoding");
        }
        send(exchange, 200, type, body);
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) exchange.getResponseBody().write(body);
    }
}
