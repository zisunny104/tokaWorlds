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
import java.util.Base64;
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
 * A small web page where an admin picks chunks on a top-down map. It can only hand in proposals; nothing in the map changes
 * until somebody approves them on the server. A link is made in game, carries a random key in its fragment, covers one area of
 * one world and expires. The web threads never touch the world: the map is drawn by the server thread a few chunks per tick,
 * and proposals are queued back to it.
 */
final class WebMap implements Listener {
    private static final int MAX_SESSIONS = 8, MAX_RADIUS = 32, MAX_PROPOSAL = 2000, MAX_BODY = 40_000;
    private static final long LIFETIME = 30 * 60_000L;

    private static final class Session {
        final String world, owner;
        final int minX, minZ, size;
        final long expires = System.currentTimeMillis() + LIFETIME;
        final Map<String, String> chunks = new ConcurrentHashMap<>();
        final Set<String> claims = ConcurrentHashMap.newKeySet();
        final Set<String> marks = ConcurrentHashMap.newKeySet();
        volatile int done;
        int proposals;
        volatile boolean refresh, drawing;
        long refreshed;

        Session(String world, String owner, int minX, int minZ, int size) {
            this.world = world;
            this.owner = owner;
            this.minX = minX;
            this.minZ = minZ;
            this.size = size;
        }
    }

    private record Proposal(String world, String by, List<String> chunks) {}

    private final Main plugin;
    private final Regen regen;
    private final Messages messages;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Proposal> inbox = new ConcurrentLinkedQueue<>();
    private final Map<Long, byte[]> colors = new java.util.HashMap<>();
    private final SecureRandom random = new SecureRandom();
    private HttpServer server;
    private ExecutorService workers;
    private String page;
    private boolean https;
    private TileCache cache;
    /** Idle filling: the world being filled and how far its spiral around the spawn has come. */
    private int fillWorld, fillStep;

    WebMap(Main plugin, Regen regen, Messages messages) {
        this.plugin = plugin;
        this.regen = regen;
        this.messages = messages;
    }

    private String t(String key, Object... args) { return messages.text(key, args); }

    static final List<String> PAGE_TEXTS = List.of("title", "loading", "tools", "move", "add", "remove", "clear", "refresh", "zoomOut", "zoomIn", "fold", "unfold", "picked", "cursor", "chunk", "legend", "legendPick", "legendClaim", "legendMark", "send", "expired", "refused", "drawing", "size", "redrawing", "tooSoon", "sent");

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
            cache = new TileCache(plugin.getDataFolder().toPath().resolve("map-cache"));
            server.start();
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::fill, Math.max(1, config.getInt("web.cache.fill-ticks", 4)));
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::flush, 1200);
            plugin.getServer().getScheduler().scheduleRepeatingTask(plugin, this::drain, 20);
            plugin.getLogger().info(t("log.web.started", address.getPort()));
            prepareFont();
        } catch (Exception failure) {
            plugin.getLogger().error(t("log.web.failed"), failure);
            stop();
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
        } catch (IOException failure) {
            plugin.getLogger().warning(t("log.web.cacheFailed", failure.getMessage()));
        }
    }

    /** The tile of a chunk is out of date; it is drawn again the next time it is needed. */
    void forget(String world, int x, int z) {
        if (cache == null) return;
        try {
            cache.remove(world, x, z);
        } catch (IOException failure) {
            plugin.getLogger().warning(t("log.web.cacheFailed", failure.getMessage()));
        }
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
            drawn = pixels(level, chunk);
            cache.put(world, x, z, drawn);
        }
        if (!loaded && chunk != null) level.unloadChunk(x, z, true, false);
        return drawn;
    }

    /**
     * While nobody is online, fills the cache of every loaded world a little at a time, in a growing square around each spawn.
     * It stops as soon as a player joins and carries on from the same place later.
     */
    private void fill() {
        var config = plugin.getConfig();
        if (!config.getBoolean("web.cache.fill", true) || !plugin.getServer().getOnlinePlayers().isEmpty() || plugin.getServer().getTicksPerSecond() < 18) return;
        List<Level> levels = new ArrayList<>(plugin.getServer().getLevels().values());
        if (fillWorld >= levels.size()) return;
        Level level = levels.get(fillWorld);
        int radius = Math.max(0, config.getInt("web.cache.radius-chunks", 128));
        var spawn = level.getSpawnLocation();
        // Already cached positions cost almost nothing, so several are skipped in one go.
        for (int skip = 0; skip < 64; skip++) {
            if (fillStep >= (radius * 2 + 1) * (radius * 2 + 1)) {
                fillStep = 0;
                fillWorld++;
                flush();
                return;
            }
            int[] at = spiral(fillStep++);
            int x = (spawn.getFloorX() >> 4) + at[0], z = (spawn.getFloorZ() >> 4) + at[1];
            try {
                if (cache.get(level.getFolderName(), x, z) != null) continue;
                tile(level, x, z, false);
            } catch (Exception failure) {
                plugin.getLogger().warning(t("log.web.drawFailed", x + "," + z, failure.getMessage()));
            }
            return;
        }
    }

    /** The n-th position of a square spiral starting at 0,0. */
    static int[] spiral(int n) {
        if (n == 0) return new int[]{0, 0};
        int ring = (int) Math.ceil((Math.sqrt(n + 1) - 1) / 2), side = ring * 2;
        int offset = n - (side - 1) * (side - 1), part = offset / side, along = offset % side;
        return switch (part) {
            case 0 -> new int[]{ring, -ring + 1 + along};
            case 1 -> new int[]{ring - 1 - along, ring};
            case 2 -> new int[]{-ring, ring - 1 - along};
            default -> new int[]{-ring + 1 + along, -ring};
        };
    }

    private void drain() {
        sessions.values().removeIf(session -> System.currentTimeMillis() > session.expires);
        for (Session session : sessions.values()) {
            if (!session.refresh || session.drawing) continue;
            session.refresh = false;
            Level level = plugin.getServer().getLevelByName(session.world);
            if (level != null) draw(level, session, true);
        }
        Proposal next = inbox.poll();
        if (next == null) return;
        try {
            regen.propose(next.world(), next.by(), next.chunks());
        } catch (Exception failure) {
            plugin.getLogger().warning(t("log.web.proposalFailed", failure.getMessage()));
        }
    }

    /** /world web [世界] [半徑]：以所在位置（主控台為出生點）為中心畫地圖並給出連結 */
    void open(CommandSender sender, String[] args) {
        if (server == null) throw new IllegalStateException(t("err.web.disabled"));
        Level level = args.length > 1 ? plugin.getServer().getLevelByName(args[1]) : sender instanceof Player player ? player.getLevel() : null;
        if (level == null) throw new IllegalArgumentException(t("err.usage.web"));
        int radius = args.length > 2 ? Integer.parseInt(args[2]) : 8;
        if (radius < 1 || radius > MAX_RADIUS) throw new IllegalArgumentException(t("err.regen.radius", MAX_RADIUS));
        if (sessions.size() >= MAX_SESSIONS) throw new IllegalStateException(t("err.web.full"));
        var center = sender instanceof Player player && player.getLevel() == level ? player : level.getSpawnLocation();
        int cx = center.getFloorX() >> 4, cz = center.getFloorZ() >> 4;
        Session session = new Session(level.getFolderName(), sender.getName(), cx - radius, cz - radius, radius * 2 + 1);
        session.marks.addAll(regen.marked(session.world));
        byte[] key = new byte[24];
        random.nextBytes(key);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(key);
        sessions.put(token, session);
        draw(level, session, false);
        String base = plugin.getConfig().getString("web.public-url", "");
        if (base.isBlank()) base = (https ? "https" : "http") + "://" + host() + ":" + server.getAddress().getPort();
        sender.sendMessage(t("msg.web.link", base.replaceAll("/+$", "") + "/#" + token, LIFETIME / 60_000));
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
                    if (tile != null) {
                        session.chunks.put(x + "," + z, Base64.getEncoder().encodeToString(tile));
                        if (regen.claimed(session.world, x, z)) session.claims.add(x + "," + z);
                    }
                } catch (Exception failure) {
                    plugin.getLogger().warning(t("log.web.drawFailed", x + "," + z, failure.getMessage()));
                }
                session.done++;
            }
            if (session.done >= total || !sessions.containsValue(session) || !plugin.getServer().getLevels().containsValue(level)) {
                session.drawing = false;
                handle[0].cancel();
            }
        }, 1);
    }

    /**
     * 16×16 RGB seen from above, coloured like the in-game map: the highest block that has a map colour, lighter where the
     * ground rises towards the south and darker where it falls (the first row of a chunk has no neighbour and stays level).
     */
    private byte[] pixels(Level level, BaseFullChunk chunk) {
        byte[] rgb = new byte[16 * 16 * 3];
        int bottom = level.getMinBlockY();
        int[] north = new int[16];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int y = chunk.getHighestBlockAt(x, z);
            byte[] color = null;
            // Air, glass and other blocks without a map colour show what is under them.
            for (; y >= bottom; y--) {
                int id = chunk.getBlockId(x, y, z);
                if (id == 0) continue;
                int meta = chunk.getBlockData(x, y, z);
                color = colors.computeIfAbsent((long) id << 32 | meta, k -> color(id, meta));
                if (color.length > 0) break;
            }
            if (color == null || color.length == 0) color = new byte[3];
            int shade = z == 0 || y == north[x] ? 220 : y > north[x] ? 255 : 180;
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
                send(exchange, 200, "text/html; charset=utf-8", localised(page, messages));
                return;
            }
            // The font holds nothing about the world, and a style sheet cannot send the key.
            if (method.equals("GET") && path.equals("/font.woff2") && Files.exists(fontFile())) {
                headers.set("Cache-Control", "public, max-age=604800");
                send(exchange, 200, "font/woff2", Files.readAllBytes(fontFile()));
                return;
            }
            String key = exchange.getRequestHeaders().getFirst("X-Key");
            Session session = key == null ? null : sessions.get(key);
            if (session == null || System.currentTimeMillis() > session.expires) {
                send(exchange, 403, "text/plain", new byte[0]);
                return;
            }
            if (method.equals("GET") && path.equals("/api/map")) {
                JsonObject map = new JsonObject();
                map.addProperty("world", session.world);
                map.addProperty("minX", session.minX);
                map.addProperty("minZ", session.minZ);
                map.addProperty("size", session.size);
                map.addProperty("done", session.done);
                if (session.done >= session.size * session.size) {
                    JsonObject chunks = new JsonObject();
                    session.chunks.forEach(chunks::addProperty);
                    map.add("chunks", chunks);
                    map.add("claims", array(session.claims));
                    map.add("marks", array(session.marks));
                }
                send(exchange, 200, "application/json", map.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (method.equals("POST") && path.equals("/api/refresh")) {
                synchronized (session) {
                    if (session.drawing || System.currentTimeMillis() - session.refreshed < 30_000L) {
                        send(exchange, 429, "text/plain", new byte[0]);
                        return;
                    }
                    session.refreshed = System.currentTimeMillis();
                    // Reported as unfinished at once, so the page waits for the new picture.
                    session.done = 0;
                    session.refresh = true;
                }
                send(exchange, 200, "text/plain", new byte[0]);
                return;
            }
            if (method.equals("POST") && path.equals("/api/propose")) {
                byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
                List<String> chunks = body.length > MAX_BODY ? null : parse(session, new String(body, StandardCharsets.US_ASCII));
                synchronized (session) {
                    if (chunks == null || session.proposals >= 5) {
                        send(exchange, 400, "text/plain", new byte[0]);
                        return;
                    }
                    session.proposals++;
                }
                inbox.add(new Proposal(session.world, session.owner, chunks));
                send(exchange, 200, "text/plain", new byte[0]);
                return;
            }
            send(exchange, 404, "text/plain", new byte[0]);
        }
    }

    /** "x,z;x,z" limited to drawn chunks of this session; null when anything else is in it. */
    private static List<String> parse(Session session, String body) {
        List<String> chunks = new ArrayList<>();
        for (String part : body.split(";")) {
            if (!session.chunks.containsKey(part) || chunks.size() >= MAX_PROPOSAL) return null;
            if (!chunks.contains(part)) chunks.add(part);
        }
        return chunks.isEmpty() ? null : chunks;
    }

    private static JsonArray array(Set<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) exchange.getResponseBody().write(body);
    }
}
