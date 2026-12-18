package dev.fugu.blocks.harness.p3probe;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.plugin.FuguBlocksConfig;
import dev.fugu.blocks.plugin.FuguBlocksRuntime;
import dev.fugu.blocks.sync.ChunkKey;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shared live-context, DB, reflection, JSON, shared-state and after-image
 * helpers for the B-233b P3 E2E probe. Production classes are imported
 * directly (the probe depends on FuguCore and FuguBlocks); only
 * package-private seams are reached by reflection. No secret or token value
 * is ever placed in a returned map by this class.
 */
final class P3Support {

    private P3Support() {}

    static final String PROP_PROBE_DIR = "fugu.p3.probe.dir";
    static final String PROP_RUN_ID = "fugu.p3.run.id";
    static final String PROP_RUN_EXECUTION_ID = "fugu.p3.run.execution.id";
    static final String PROP_PLAYER_UUID = "fugu.p3.player.uuid";
    static final String SHARED_STATE_FILE = "p3-state.json";
    static final String PROBE_STATE_FILE = "p3-probe-state.json";
    static final String ADMIN_UUID = "223e4567-e89b-42d3-a456-4266141740ad";
    private static final Object STATE_LOCK = new Object();

    // --------------------------------------------------------------- checks

    static final class Checks {
        static final class Check {
            final String id;
            final boolean passed;
            final Map<String, Object> observed;

            Check(String id, boolean passed, Map<String, Object> observed) {
                this.id = id;
                this.passed = passed;
                this.observed = observed == null ? Map.of() : observed;
            }

            Map<String, Object> toMap() {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("id", id);
                map.put("passed", Boolean.valueOf(passed));
                map.put("observed", observed);
                return map;
            }
        }

        final List<Check> items = new ArrayList<>();

        void add(String id, boolean passed, Map<String, Object> observed) {
            items.add(new Check(id, passed, observed));
        }

        void failWithException(String id, String stage, Throwable ex) {
            add(id, false, obs("stage", stage, "exception", err(ex)));
        }

        boolean allPassed() {
            for (Check check : items) {
                if (!check.passed) {
                    return false;
                }
            }
            return !items.isEmpty();
        }
    }

    static Map<String, Object> obs(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("obs() requires key/value pairs");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    static String err(Throwable ex) {
        if (ex == null) {
            return "null";
        }
        Throwable root = ex;
        if (ex instanceof InvocationTargetException ite && ite.getTargetException() != null) {
            root = ite.getTargetException();
        }
        String message = root.getMessage();
        String text = root.getClass().getName() + (message == null ? "" : ": " + message);
        text = text.replace('\n', ' ').replace('\r', ' ');
        return text.length() > 600 ? text.substring(0, 600) : text;
    }

    static long nowSec() {
        return System.currentTimeMillis() / 1000L;
    }

    static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    // ----------------------------------------------------------------- JSON

    static final class Json {
        private Json() {}

        static String encode(Object value) {
            StringBuilder sb = new StringBuilder();
            write(sb, value);
            return sb.toString();
        }

        private static void write(StringBuilder sb, Object value) {
            if (value == null) {
                sb.append("null");
                return;
            }
            if (value instanceof String s) {
                writeString(sb, s);
                return;
            }
            if (value instanceof Boolean b) {
                sb.append(b.booleanValue() ? "true" : "false");
                return;
            }
            if (value instanceof Integer || value instanceof Long
                    || value instanceof Short || value instanceof Byte) {
                sb.append(((Number) value).longValue());
                return;
            }
            if (value instanceof Double d) {
                if (!Double.isFinite(d.doubleValue())) {
                    throw new IllegalArgumentException("non-finite probe JSON number");
                }
                sb.append(d.toString());
                return;
            }
            if (value instanceof Float f) {
                if (!Float.isFinite(f.floatValue())) {
                    throw new IllegalArgumentException("non-finite probe JSON number");
                }
                sb.append(f.toString());
                return;
            }
            if (value instanceof Enum<?> e) {
                writeString(sb, e.name());
                return;
            }
            if (value instanceof Path p) {
                writeString(sb, p.toString());
                return;
            }
            if (value instanceof Map<?, ?> map) {
                TreeMap<String, Object> sorted = new TreeMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    sorted.put(String.valueOf(entry.getKey()), entry.getValue());
                }
                sb.append('{');
                boolean first = true;
                for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    writeString(sb, entry.getKey());
                    sb.append(':');
                    write(sb, entry.getValue());
                }
                sb.append('}');
                return;
            }
            if (value instanceof Collection<?> collection) {
                sb.append('[');
                boolean first = true;
                for (Object item : collection) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    write(sb, item);
                }
                sb.append(']');
                return;
            }
            throw new IllegalArgumentException(
                    "unsupported probe JSON type: " + value.getClass().getName());
        }

        private static void writeString(StringBuilder sb, String value) {
            sb.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
            sb.append('"');
        }
    }

    /** Minimal strict-enough JSON parser for state/run-manifest files. */
    static final class JsonParser {
        private final String text;
        private int pos;

        private JsonParser(String text) {
            this.text = text;
        }

        static Object parse(String text) {
            JsonParser parser = new JsonParser(text);
            Object value = parser.parseValue();
            parser.skipWs();
            if (parser.pos != parser.text.length()) {
                throw new IllegalArgumentException("trailing JSON content at " + parser.pos);
            }
            return value;
        }

        private void skipWs() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    return;
                }
            }
        }

        private Object parseValue() {
            skipWs();
            if (pos >= text.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = text.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> {
                    expectLiteral("true");
                    yield Boolean.TRUE;
                }
                case 'f' -> {
                    expectLiteral("false");
                    yield Boolean.FALSE;
                }
                case 'n' -> {
                    expectLiteral("null");
                    yield null;
                }
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++;
            skipWs();
            if (pos < text.length() && text.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                if (pos >= text.length() || text.charAt(pos) != ':') {
                    throw new IllegalArgumentException("expected ':' in JSON object");
                }
                pos++;
                map.put(key, parseValue());
                skipWs();
                if (pos >= text.length()) {
                    throw new IllegalArgumentException("unterminated JSON object");
                }
                char c = text.charAt(pos++);
                if (c == '}') {
                    return map;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected ',' or '}' in JSON object");
                }
            }
        }

        private List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            pos++;
            skipWs();
            if (pos < text.length() && text.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (pos >= text.length()) {
                    throw new IllegalArgumentException("unterminated JSON array");
                }
                char c = text.charAt(pos++);
                if (c == ']') {
                    return list;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected ',' or ']' in JSON array");
                }
            }
        }

        private String parseString() {
            if (pos >= text.length() || text.charAt(pos) != '"') {
                throw new IllegalArgumentException("expected JSON string at " + pos);
            }
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= text.length()) {
                        break;
                    }
                    char esc = text.charAt(pos++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > text.length()) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("bad JSON escape: " + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Object parseNumber() {
            int start = pos;
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            if (start == pos) {
                throw new IllegalArgumentException("invalid JSON value at " + pos);
            }
            String raw = text.substring(start, pos);
            try {
                return Long.valueOf(Long.parseLong(raw));
            } catch (NumberFormatException ex) {
                return Double.valueOf(Double.parseDouble(raw));
            }
        }

        private void expectLiteral(String literal) {
            if (!text.startsWith(literal, pos)) {
                throw new IllegalArgumentException("invalid JSON literal at " + pos);
            }
            pos += literal.length();
        }
    }

    static void writeJsonAtomic(Path target, Object value) throws IOException {
        Path dir = target.toAbsolutePath().normalize().getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        byte[] bytes = Json.encode(value).getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.createTempFile(dir, "p3-", ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    // ----------------------------------------------------------- live context

    record WorldInfo(String uuid, String key, Path folder) {}

    static final String FALLBACK_WORLD_UUID = "223e4567-e89b-42d3-a456-426614174099";
    static final String FALLBACK_WORLD_KEY = "minecraft:overworld";

    static final class Live {
        final JavaPlugin probe;
        final FuguBlocksRuntime runtime;
        final BlocksDatabase database;
        final DbStudioActionPort studioPort;
        final DbStudioActionPort.WalAnchorPublisher anchorPublisher;
        final FuguBlocksConfig config;
        final RuntimeExecutionGate gate;
        final ExternalWalStore walStore;
        final ChunkSyncManager chunkSyncManager;
        final ImmutableCustomBlockService customBlockService;
        final BlockTextureTokenService.TokenEligibilityPort tokenEligibilityPort;
        private volatile WorldInfo worldInfo;
        volatile CurrencyService currencyService;
        volatile ControlContext controlContext;
        volatile String currencyIdResolved;

        Live(JavaPlugin probe, FuguBlocksRuntime runtime,
                BlocksDatabase database, DbStudioActionPort studioPort,
                DbStudioActionPort.WalAnchorPublisher anchorPublisher, FuguBlocksConfig config) {
            this.probe = probe;
            this.runtime = runtime;
            this.database = database;
            this.studioPort = studioPort;
            this.anchorPublisher = anchorPublisher;
            this.config = config;
            this.gate = runtime.executionGate();
            this.walStore = anchorPublisher.walStore();
            this.chunkSyncManager = runtime.ports().chunkSyncManager();
            this.customBlockService = runtime.customBlockService();
            this.tokenEligibilityPort = runtime.ports().tokenEligibilityPort();
        }

        WorldInfo world() {
            WorldInfo info = worldInfo;
            if (info != null) {
                return info;
            }
            try {
                info = callMain(probe, () -> {
                    if (Bukkit.getWorlds().isEmpty()) {
                        return new WorldInfo(FALLBACK_WORLD_UUID, FALLBACK_WORLD_KEY, null);
                    }
                    World world = Bukkit.getWorlds().get(0);
                    return new WorldInfo(world.getUID().toString().toLowerCase(Locale.ROOT),
                            world.getKey().toString(), world.getWorldFolder().toPath());
                });
            } catch (Exception ex) {
                info = new WorldInfo(FALLBACK_WORLD_UUID, FALLBACK_WORLD_KEY, null);
            }
            worldInfo = info;
            return info;
        }
    }

    static Live loadLive(JavaPlugin probe) throws Exception {
        Plugin blocksPlugin = callMain(probe,
                () -> Bukkit.getPluginManager().getPlugin("FuguBlocks"));
        if (blocksPlugin == null) {
            throw new IllegalStateException("FuguBlocks plugin not found (depend load failed)");
        }
        Object bp = blocksPlugin;
        FuguBlocksRuntime runtime = requireField(bp, "runtime", FuguBlocksRuntime.class);
        BlocksDatabase database = requireField(bp, "database", BlocksDatabase.class);
        DbStudioActionPort studioPort = requireField(bp, "studioPort", DbStudioActionPort.class);
        DbStudioActionPort.WalAnchorPublisher anchorPublisher = requireField(bp,
                "anchorPublisher", DbStudioActionPort.WalAnchorPublisher.class);
        Method flatten = bp.getClass().getDeclaredMethod("flattenConfig");
        flatten.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> flat = (Map<String, String>) flatten.invoke(bp);
        FuguBlocksConfig config = FuguBlocksConfig.load(flat);
        return new Live(probe, runtime, database, studioPort, anchorPublisher, config);
    }

    private static <T> T requireField(Object target, String name, Class<T> type) throws Exception {
        Object value = getField(target, name);
        if (value == null) {
            throw new IllegalStateException("FuguBlocks field null: " + name);
        }
        if (!type.isInstance(value)) {
            throw new IllegalStateException("FuguBlocks field " + name + " has unexpected type "
                    + value.getClass().getName());
        }
        return type.cast(value);
    }

    static Object getField(Object target, String name) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ex) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException("field " + name + " not found on "
                + target.getClass().getName());
    }

    static <T> T callMain(JavaPlugin plugin, Supplier<T> supplier) {
        boolean primary;
        try {
            primary = Bukkit.isPrimaryThread();
        } catch (Throwable ex) {
            primary = true;
        }
        if (primary) {
            return supplier.get();
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    value.set(supplier.get());
                } catch (Throwable ex) {
                    failure.set(ex);
                } finally {
                    done.countDown();
                }
            });
        } catch (RuntimeException ex) {
            throw new IllegalStateException("main-thread marshal rejected", ex);
        }
        boolean completed;
        try {
            completed = done.await(20L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("main-thread segment interrupted", ex);
        }
        if (!completed) {
            throw new IllegalStateException("main-thread segment timed out");
        }
        Throwable error = failure.get();
        if (error instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (error != null) {
            throw new IllegalStateException("main-thread segment failed", error);
        }
        return value.get();
    }

    static <T> T loadService(JavaPlugin plugin, Class<T> type) {
        return callMain(plugin, () -> Bukkit.getServicesManager().load(type));
    }

    static String offlineUuid(String playerName) {
        try {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            byte[] bytes = md5.digest(("OfflinePlayer:" + playerName)
                    .getBytes(StandardCharsets.UTF_8));
            bytes[6] = (byte) ((bytes[6] & 0x0f) | 0x30);
            bytes[8] = (byte) ((bytes[8] & 0x3f) | 0x80);
            long most = 0L;
            long least = 0L;
            for (int i = 0; i < 8; i++) {
                most = (most << 8) | (bytes[i] & 0xffL);
            }
            for (int i = 8; i < 16; i++) {
                least = (least << 8) | (bytes[i] & 0xffL);
            }
            return new UUID(most, least).toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("MD5 unavailable", ex);
        }
    }

    static String fugubotUuid() {
        String value = trimToNull(System.getProperty(PROP_PLAYER_UUID));
        if (value != null) {
            return value.toLowerCase(Locale.ROOT);
        }
        return offlineUuid("fugubot1");
    }

    static Path probeDir() {
        String value = System.getProperty(PROP_PROBE_DIR);
        if (value == null || value.isBlank()) {
            return null;
        }
        return Path.of(value).toAbsolutePath().normalize();
    }

    static Path workDir() {
        Path dir = probeDir();
        return dir == null ? null : dir.getParent();
    }

    static Player findBotPlayerMain(Live ctx) {
        String uuidText = fugubotUuid();
        Player player = null;
        try {
            player = Bukkit.getPlayer(UUID.fromString(uuidText));
        } catch (RuntimeException ignored) {
            // Fall through to the exact-name lookup below.
        }
        if (player == null) {
            player = Bukkit.getPlayerExact("fugubot1");
        }
        return player;
    }

    // -------------------------------------------------------------------- DB

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }

    static long qLong(Live ctx, String sql, Object... params) throws SQLException {
        synchronized (ctx.database) {
            try (PreparedStatement ps = ctx.database.connection().prepareStatement(sql)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        }
    }

    static String qString(Live ctx, String sql, Object... params) throws SQLException {
        Object value = qObject(ctx, sql, params);
        return value == null ? null : String.valueOf(value);
    }

    static Long qLongObj(Live ctx, String sql, Object... params) throws SQLException {
        Object value = qObject(ctx, sql, params);
        return value == null ? null : Long.valueOf(((Number) value).longValue());
    }

    static Object qObject(Live ctx, String sql, Object... params) throws SQLException {
        synchronized (ctx.database) {
            try (PreparedStatement ps = ctx.database.connection().prepareStatement(sql)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getObject(1) : null;
                }
            }
        }
    }

    static List<Map<String, Object>> qRows(Live ctx, String sql, Object... params)
            throws SQLException {
        synchronized (ctx.database) {
            try (PreparedStatement ps = ctx.database.connection().prepareStatement(sql)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    int columns = rs.getMetaData().getColumnCount();
                    List<Map<String, Object>> rows = new ArrayList<>();
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int i = 1; i <= columns; i++) {
                            String name = rs.getMetaData().getColumnLabel(i).toLowerCase(Locale.ROOT);
                            Object value = rs.getObject(i);
                            if (value instanceof Number number && !(value instanceof Double)
                                    && !(value instanceof Float)) {
                                value = Long.valueOf(number.longValue());
                            }
                            row.put(name, value);
                        }
                        rows.add(row);
                    }
                    return rows;
                }
            }
        }
    }

    static Map<String, Object> qRow(Live ctx, String sql, Object... params) throws SQLException {
        List<Map<String, Object>> rows = qRows(ctx, sql, params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    static String sha256File(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
        byte[] buffer = new byte[8192];
        try (InputStream in = Files.newInputStream(file, StandardOpenOption.READ)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // ------------------------------------------------------------- WAL facts

    static List<Long> snapshotSeqs(Live ctx) throws IOException {
        Path dir = ctx.walStore.snapshotDir();
        List<Long> seqs = new ArrayList<>();
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "anchor-*.json")) {
            for (Path file : stream) {
                String name = file.getFileName().toString();
                try {
                    long seq = Long.parseLong(name.substring("anchor-".length(),
                            name.length() - ".json".length()));
                    seqs.add(Long.valueOf(seq));
                } catch (NumberFormatException ignored) {
                    // Non-seq snapshot file names are ignored by the store too.
                }
            }
        }
        seqs.sort(null);
        return List.copyOf(seqs);
    }

    static long publisherLastSeq(DbStudioActionPort.WalAnchorPublisher publisher) {
        try {
            Object value = getField(publisher, "lastSeq");
            return value instanceof Number n ? n.longValue() : -1L;
        } catch (Exception ex) {
            return -1L;
        }
    }

    static Map<String, Object> walFacts(Live ctx) {
        Map<String, Object> facts = new LinkedHashMap<>();
        try {
            facts.put("walLines", Long.valueOf(ctx.walStore.readWalEntriesStrict().size()));
        } catch (Exception ex) {
            facts.put("walLines", Long.valueOf(-1L));
            facts.put("walLinesError", err(ex));
        }
        try {
            facts.put("walSha256", Files.isRegularFile(ctx.walStore.walPath())
                    ? sha256File(ctx.walStore.walPath()) : null);
        } catch (Exception ex) {
            facts.put("walSha256", null);
            facts.put("walShaError", err(ex));
        }
        try {
            facts.put("mirrorSha256", Files.isRegularFile(ctx.walStore.mirrorPath())
                    ? sha256File(ctx.walStore.mirrorPath()) : null);
        } catch (Exception ex) {
            facts.put("mirrorSha256", null);
            facts.put("mirrorShaError", err(ex));
        }
        try {
            facts.put("walLastSeq", Long.valueOf(ctx.walStore.lastSeq()));
        } catch (Exception ex) {
            facts.put("walLastSeq", Long.valueOf(-1L));
            facts.put("walLastSeqError", err(ex));
        }
        try {
            List<Object> seqs = new ArrayList<>();
            for (Long seq : snapshotSeqs(ctx)) {
                seqs.add(seq);
            }
            facts.put("snapshotSeqs", seqs);
        } catch (Exception ex) {
            facts.put("snapshotSeqsError", err(ex));
        }
        facts.put("publisherLastSeq", Long.valueOf(publisherLastSeq(ctx.anchorPublisher)));
        return facts;
    }

    static boolean walFactsValid(Map<String, Object> facts) {
        if (facts == null) {
            return false;
        }
        for (String key : facts.keySet()) {
            if (key != null && key.endsWith("Error")) {
                return false;
            }
        }
        return facts.get("walLines") instanceof Number lines && lines.longValue() >= 0L
                && facts.get("walLastSeq") instanceof Number seq && seq.longValue() >= 0L
                && facts.get("publisherLastSeq") instanceof Number pub && pub.longValue() >= 0L
                && facts.get("walSha256") instanceof String walSha && !walSha.isBlank()
                && facts.get("mirrorSha256") instanceof String mirrorSha && !mirrorSha.isBlank()
                && facts.get("snapshotSeqs") instanceof List<?>;
    }

    /**
     * A {@link #dbScalars} snapshot is only usable for equality/advance
     * comparisons when every scalar was actually read: read failures leave
     * sentinel values (-1), missing keys, a null WAL SHA or an
     * {@code *Error} entry, and two failed reads must never compare equal.
     * {@code checkpointMaxSeq} may legitimately be null only when the
     * checkpoint table is empty ({@code checkpointCount == 0}).
     */
    static boolean dbScalarsValid(Map<String, Object> scalars) {
        if (scalars == null) {
            return false;
        }
        for (String key : scalars.keySet()) {
            if (key != null && key.endsWith("Error")) {
                return false;
            }
        }
        String[] required = {
                "blockDefs", "placedBlocks", "intents", "pistonIntents",
                "cellReservations", "checkpointCount", "walLines", "walLastSeq",
                "publisherLastSeq"};
        for (String key : required) {
            if (!(scalars.get(key) instanceof Number n) || n.longValue() < 0L) {
                return false;
            }
        }
        if (!scalars.containsKey("checkpointMaxSeq")) {
            return false;
        }
        Object maxSeq = scalars.get("checkpointMaxSeq");
        if (maxSeq == null) {
            if (num(scalars, "checkpointCount", -1L) != 0L) {
                return false;
            }
        } else if (!(maxSeq instanceof Number n) || n.longValue() < 0L) {
            return false;
        }
        return scalars.get("walSha256") instanceof String walSha && !walSha.isBlank();
    }

    static long num(Map<String, Object> map, String key, long fallback) {
        Object value = map == null ? null : map.get(key);
        return value instanceof Number n ? n.longValue() : fallback;
    }

    // ---------------------------------------------------------- shared state

    /**
     * Every location the shared state is mirrored to: the probe directory
     * (canonical per the P3 integration note) plus the WorkDir root, where
     * the wire client's shared {@code p3-state.json} also lives. Loads
     * overlay all locations so keys written by either side survive.
     */
    static List<Path> stateFiles(Path probeDir) {
        List<Path> files = new ArrayList<>();
        if (probeDir == null) {
            return files;
        }
        Path parent = probeDir.getParent();
        if (parent != null) {
            files.add(parent.resolve(SHARED_STATE_FILE));
        }
        files.add(probeDir.resolve(PROBE_STATE_FILE));
        files.add(probeDir.resolve(SHARED_STATE_FILE));
        return files;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> loadSharedState(Path probeDir) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (probeDir == null) {
            return merged;
        }
        for (Path file : stateFiles(probeDir)) {
            try {
                if (Files.isRegularFile(file)) {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    if (text.isBlank()) {
                        continue;
                    }
                    Object parsed = JsonParser.parse(text);
                    if (parsed instanceof Map<?, ?>) {
                        merged.putAll(new LinkedHashMap<>((Map<String, Object>) parsed));
                    }
                }
            } catch (Exception ignored) {
                // Unreadable state file: keep keys from the other locations.
            }
        }
        return merged;
    }

    private static void writeAllStateFiles(Path probeDir, Map<String, Object> merged)
            throws IOException {
        if (probeDir == null) {
            return;
        }
        Files.createDirectories(probeDir);
        for (Path file : stateFiles(probeDir)) {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            writeJsonAtomic(file, merged);
        }
    }

    /** Merges updates into every shared state file atomically (existing keys preserved). */
    static Map<String, Object> mergeSharedState(Path probeDir, Map<String, Object> updates)
            throws IOException {
        synchronized (STATE_LOCK) {
            Map<String, Object> merged = loadSharedState(probeDir);
            if (updates != null) {
                for (Map.Entry<String, Object> entry : updates.entrySet()) {
                    if (entry.getValue() != null) {
                        merged.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            writeAllStateFiles(probeDir, merged);
            return merged;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mergePlacementState(Path probeDir, String name,
            Map<String, Object> placement) throws IOException {
        synchronized (STATE_LOCK) {
            Map<String, Object> merged = loadSharedState(probeDir);
            Object existing = merged.get("placements");
            Map<String, Object> placements = existing instanceof Map<?, ?>
                    ? new LinkedHashMap<>((Map<String, Object>) existing)
                    : new LinkedHashMap<>();
            placements.put(name, new LinkedHashMap<>(placement));
            merged.put("placements", placements);
            writeAllStateFiles(probeDir, merged);
            return merged;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> placementsFromState(Map<String, Object> state) {
        Object existing = state == null ? null : state.get("placements");
        if (existing instanceof Map<?, ?>) {
            return new LinkedHashMap<>((Map<String, Object>) existing);
        }
        return Map.of();
    }

    static String stateString(Map<String, Object> state, String key) {
        Object value = state == null ? null : state.get(key);
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    static Long stateLong(Map<String, Object> state, String key) {
        Object value = state == null ? null : state.get(key);
        return value instanceof Number n ? Long.valueOf(n.longValue()) : null;
    }

    record DefFacts(String def1Id, String def2Id, String sha1, String sha2,
            Long def1Revision, Long def2Revision) {}

    static Map<String, Object> defRow(Live ctx, String defId) throws SQLException {
        if (defId == null) {
            return null;
        }
        return qRow(ctx,
                "SELECT block_def_id, creator_uuid, display_name, resolution_edge, texture_sha256,"
                        + " host_material_key, base_craft_material_key, physics_json, visibility,"
                        + " lifecycle_state, deleted_actor_kind, deleted_boundary_id,"
                        + " public_price_minor, has_script, revision, content_rev,"
                        + " created_epoch_sec, updated_epoch_sec FROM block_defs WHERE block_def_id = ?",
                defId);
    }

    /**
     * Resolves def1/def2: state-recorded ids win when they exist in the DB,
     * otherwise the first two {@code block_defs} rows in insertion order.
     */
    static DefFacts resolveDefFacts(Live ctx, Map<String, Object> state) throws SQLException {
        String stateDef1 = stateString(state, "def1Id");
        String stateDef2 = stateString(state, "def2Id");
        Map<String, Object> row1 = defRow(ctx, stateDef1);
        Map<String, Object> row2 = defRow(ctx, stateDef2);
        if (row1 == null || row2 == null) {
            List<Map<String, Object>> rows = qRows(ctx,
                    "SELECT block_def_id FROM block_defs ORDER BY created_epoch_sec ASC, rowid ASC LIMIT 2");
            if (row1 == null && !rows.isEmpty()) {
                row1 = defRow(ctx, String.valueOf(rows.get(0).get("block_def_id")));
            }
            if (row2 == null && rows.size() > 1) {
                row2 = defRow(ctx, String.valueOf(rows.get(1).get("block_def_id")));
            }
        }
        return new DefFacts(
                row1 == null ? null : String.valueOf(row1.get("block_def_id")),
                row2 == null ? null : String.valueOf(row2.get("block_def_id")),
                row1 == null ? null : asString(row1.get("texture_sha256")),
                row2 == null ? null : asString(row2.get("texture_sha256")),
                row1 == null ? null : asLong(row1.get("revision")),
                row2 == null ? null : asLong(row2.get("revision")));
    }

    static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static Long asLong(Object value) {
        return value instanceof Number n ? Long.valueOf(n.longValue()) : null;
    }

    /** Merges def ids/shas/revisions from the DB into the shared state files. */
    static DefFacts mergeDbDefsIntoState(Live ctx) throws Exception {
        Path dir = probeDir();
        Map<String, Object> state = loadSharedState(dir);
        DefFacts facts = resolveDefFacts(ctx, state);
        Map<String, Object> updates = new LinkedHashMap<>();
        if (facts.def1Id() != null) {
            updates.put("def1Id", facts.def1Id());
        }
        if (facts.def2Id() != null) {
            updates.put("def2Id", facts.def2Id());
        }
        if (facts.sha1() != null) {
            updates.put("sha1", facts.sha1());
        }
        if (facts.sha2() != null) {
            updates.put("sha2", facts.sha2());
        }
        if (facts.def1Revision() != null) {
            updates.put("def1Revision", facts.def1Revision());
        }
        if (facts.def2Revision() != null) {
            updates.put("def2Revision", facts.def2Revision());
        }
        if (!updates.isEmpty()) {
            mergeSharedState(dir, updates);
        }
        return facts;
    }

    // ------------------------------------------------------------- core facts

    static Path coreConfigPath() {
        Path work = workDir();
        return work == null ? null : work.resolve("plugins").resolve("FuguCore").resolve("config.yml");
    }

    static Map<String, Object> readCoreConfig() {
        Map<String, Object> result = new LinkedHashMap<>();
        Path path = coreConfigPath();
        result.put("coreConfigPath", path == null ? null : path.toString());
        Boolean urpEnabled = null;
        String currencyId = null;
        try {
            if (path != null && Files.isRegularFile(path)) {
                List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
                String section = null;
                int sectionIndent = -1;
                for (String raw : lines) {
                    String line = raw.replaceAll("\\s+#.*$", "");
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                        continue;
                    }
                    int indent = line.length() - line.stripLeading().length();
                    int colon = trimmed.indexOf(':');
                    if (colon < 0) {
                        continue;
                    }
                    String key = trimmed.substring(0, colon).trim();
                    String value = trimmed.substring(colon + 1).trim();
                    if (value.isEmpty()) {
                        section = key;
                        sectionIndent = indent;
                        continue;
                    }
                    if (indent <= sectionIndent) {
                        section = null;
                        sectionIndent = -1;
                    }
                    if (sectionIndent >= 0 && indent > sectionIndent) {
                        if ("unified-resource-pack".equals(section) && "enabled".equals(key)) {
                            urpEnabled = Boolean.valueOf("true".equalsIgnoreCase(value));
                        }
                    } else if ("currency-id".equals(key)) {
                        currencyId = value.replace("\"", "").replace("'", "");
                    }
                }
            }
        } catch (Exception ex) {
            result.put("coreConfigError", err(ex));
        }
        result.put("unifiedResourcePackEnabled", urpEnabled);
        result.put("currencyId", currencyId);
        return result;
    }

    static ControlContext controlContext(Live ctx) {
        ControlContext cached = ctx.controlContext;
        if (cached != null) {
            return cached;
        }
        ControlContext resolved = null;
        try {
            Plugin corePlugin = callMain(ctx.probe,
                    () -> Bukkit.getPluginManager().getPlugin("FuguCore"));
            if (corePlugin != null) {
                try {
                    Method method = corePlugin.getClass().getMethod("controlContext");
                    Object value = method.invoke(corePlugin);
                    if (value instanceof ControlContext context) {
                        resolved = context;
                    }
                } catch (ReflectiveOperationException ignored) {
                    // Fall back to the ControlPlaneService status below.
                }
            }
        } catch (Exception ignored) {
            // Fall back to the ControlPlaneService status below.
        }
        if (resolved == null) {
            try {
                var control = loadService(ctx.probe, dev.fugu.api.control.ControlPlaneService.class);
                if (control != null && control.status() != null) {
                    resolved = control.status().adoptedContext().orElse(null);
                }
            } catch (Exception ignored) {
                // Leave unresolved; callers record the failure explicitly.
            }
        }
        ctx.controlContext = resolved;
        return resolved;
    }

    static CurrencyService currencyService(Live ctx) {
        CurrencyService cached = ctx.currencyService;
        if (cached == null) {
            cached = loadService(ctx.probe, CurrencyService.class);
            ctx.currencyService = cached;
        }
        return cached;
    }

    static String currencyId(Live ctx) {
        String cached = ctx.currencyIdResolved;
        if (cached != null) {
            return cached;
        }
        String resolved = asString(readCoreConfig().get("currencyId"));
        if (resolved == null || resolved.isBlank()) {
            resolved = "fugu_coin";
        }
        ctx.currencyIdResolved = resolved;
        return resolved;
    }

    static Path coreDbPath(Live ctx) {
        if (ctx.config.coreDbPath().isPresent()) {
            return ctx.config.coreDbPath().get();
        }
        Path work = workDir();
        return work == null ? null
                : work.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db");
    }

    /** Core balance (API) + Core operations counts (read-only JDBC). Never throws. */
    static Map<String, Object> coreFacts(Live ctx) {
        Map<String, Object> facts = new LinkedHashMap<>();
        String bot = fugubotUuid();
        try {
            CurrencyService currency = currencyService(ctx);
            ControlContext context = controlContext(ctx);
            String currencyId = currencyId(ctx);
            facts.put("currencyId", currencyId);
            if (currency == null) {
                facts.put("balanceError", "CurrencyService not registered");
            } else if (context == null) {
                facts.put("balanceError", "control context unavailable");
            } else {
                var result = currency.getBalance(new CurrencyService.BalanceRequest(
                        new PlayerId(bot), new CurrencyId(currencyId), context));
                facts.put("balanceErrorCode", result == null ? null : String.valueOf(result.errorCode()));
                facts.put("balanceMinor", result != null && result.balance().isPresent()
                        ? Long.valueOf(result.balance().get().amountMinor()) : null);
            }
        } catch (Exception ex) {
            facts.put("balanceError", err(ex));
        }
        try {
            Path dbPath = coreDbPath(ctx);
            facts.put("coreDbPath", dbPath == null ? null : dbPath.toString());
            if (dbPath != null && Files.isRegularFile(dbPath)) {
                try {
                    Class.forName("org.sqlite.JDBC");
                } catch (ClassNotFoundException ignored) {
                    // DriverManager service loading may still find it.
                }
                String url = "jdbc:sqlite:file:" + dbPath.toAbsolutePath().normalize()
                        .toString().replace('\\', '/') + "?mode=ro";
                Properties props = new Properties();
                props.setProperty("busy_timeout", "5000");
                try (Connection conn = DriverManager.getConnection(url, props)) {
                    facts.put("coreOperationsCount", Long.valueOf(countTable(conn,
                            "SELECT COUNT(*) FROM operations")));
                    facts.put("coreOperationsFuguBlocksCount", Long.valueOf(countTable(conn,
                            "SELECT COUNT(*) FROM operations WHERE idempotency_key LIKE 'fugu-blocks:%'")));
                    facts.put("corePostingsCount", Long.valueOf(countTable(conn,
                            "SELECT COUNT(*) FROM postings")));
                }
            }
        } catch (Exception ex) {
            facts.put("coreDbError", err(ex));
        }
        return facts;
    }

    private static long countTable(Connection conn, String sql) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    static CurrencyService.PostingResult postSeedReward(Live ctx, String idempotencyKey,
            long amountMinor) {
        CurrencyService currency = currencyService(ctx);
        ControlContext context = controlContext(ctx);
        if (currency == null || context == null) {
            throw new IllegalStateException("CurrencyService/controlContext unavailable for seed");
        }
        return currency.postSourceReward(new CurrencyService.PostingRequest(
                new IdempotencyKey(idempotencyKey),
                new PlayerId(fugubotUuid()),
                new AccountId("system:source"),
                Money.ofMinor(new CurrencyId(currencyId(ctx)), amountMinor),
                context,
                "p3-seed"));
    }

    // ------------------------------------------------------------- run manifest

    static Map<String, Object> readRunInitManifest(Live ctx) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Path> candidates = new ArrayList<>();
        ctx.config.runInitManifestPath().ifPresent(candidates::add);
        Path work = workDir();
        if (work != null) {
            candidates.add(work.resolve("run-init-manifest.json"));
            candidates.add(work.resolve("controller").resolve("run-init-manifest.json"));
        }
        for (Path candidate : candidates) {
            result.put("manifestCandidate", candidate == null ? null : candidate.toString());
            try {
                if (candidate != null && Files.isRegularFile(candidate)) {
                    Object parsed = JsonParser.parse(
                            Files.readString(candidate, StandardCharsets.UTF_8));
                    if (parsed instanceof Map<?, ?> map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> manifest = (Map<String, Object>) map;
                        result.put("manifest", manifest);
                        result.put("manifestPath", candidate.toString());
                        return result;
                    }
                }
            } catch (Exception ex) {
                result.put("manifestError", err(ex));
            }
        }
        return result;
    }

    // -------------------------------------------------------------- afterImage

    static ChunkKey sharedChunk00Key(Live ctx) {
        return new ChunkKey(ctx.world().key(), 0, 0);
    }

    static long sharedChunkVersion(Live ctx) {
        try {
            return ctx.chunkSyncManager.sharedChunk(sharedChunk00Key(ctx))
                    .map(ChunkSyncManager.SharedChunk::contentVersion).orElse(-1L);
        } catch (Exception ex) {
            return -1L;
        }
    }

    /** Compact scalar snapshot used for before/after unchanged comparisons. */
    static Map<String, Object> dbScalars(Live ctx) {
        Map<String, Object> scalars = new LinkedHashMap<>();
        try {
            scalars.put("blockDefs", Long.valueOf(qLong(ctx, "SELECT COUNT(*) FROM block_defs")));
            scalars.put("placedBlocks", Long.valueOf(qLong(ctx, "SELECT COUNT(*) FROM placed_blocks")));
            scalars.put("intents", Long.valueOf(qLong(ctx, "SELECT COUNT(*) FROM placed_block_intents")));
            scalars.put("pistonIntents", Long.valueOf(qLong(ctx,
                    "SELECT COUNT(*) FROM placed_block_intents WHERE op_kind = 'PISTON_MOVE'")));
            scalars.put("cellReservations", Long.valueOf(qLong(ctx,
                    "SELECT COUNT(*) FROM cell_reservations")));
            scalars.put("checkpointMaxSeq", qLongObj(ctx,
                    "SELECT MAX(anchor_seq) FROM integrity_checkpoints"));
            scalars.put("checkpointCount", Long.valueOf(qLong(ctx,
                    "SELECT COUNT(*) FROM integrity_checkpoints")));
        } catch (Exception ex) {
            scalars.put("dbScalarsError", err(ex));
        }
        Map<String, Object> wal = walFacts(ctx);
        scalars.put("walLines", wal.get("walLines"));
        scalars.put("walLastSeq", wal.get("walLastSeq"));
        scalars.put("walSha256", wal.get("walSha256"));
        scalars.put("publisherLastSeq", wal.get("publisherLastSeq"));
        return scalars;
    }

    static Map<String, Object> checkpointPair(Live ctx, String boundaryId) throws SQLException {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("boundaryId", boundaryId);
        info.put("pre", Boolean.valueOf(false));
        info.put("intermediate", Boolean.valueOf(false));
        info.put("committed", Boolean.valueOf(false));
        info.put("committedOutcome", null);
        info.put("localCommitted", Boolean.valueOf(false));
        if (boundaryId == null) {
            return info;
        }
        for (Map<String, Object> row : qRows(ctx,
                "SELECT boundary_phase, boundary_outcome, boundary_step_seq FROM integrity_checkpoints"
                        + " WHERE boundary_id = ? ORDER BY anchor_seq", boundaryId)) {
            String phase = asString(row.get("boundary_phase"));
            if ("PRE_BOUNDARY".equals(phase)) {
                info.put("pre", Boolean.TRUE);
            } else if ("INTERMEDIATE_UPDATE".equals(phase)) {
                info.put("intermediate", Boolean.TRUE);
            } else if ("COMMITTED_BOUNDARY".equals(phase)) {
                info.put("committed", Boolean.TRUE);
                info.put("committedOutcome", asString(row.get("boundary_outcome")));
            } else if ("LOCAL_COMMIT".equals(phase)) {
                info.put("localCommitted", Boolean.TRUE);
                info.put("committedOutcome", asString(row.get("boundary_outcome")));
            }
        }
        return info;
    }

    static String fenceState(Live ctx, String fenceId) throws SQLException {
        return qString(ctx, "SELECT fence_state FROM operation_fences WHERE fence_id = ?", fenceId);
    }

    /** Latest intent (by rowid) touching a cell for one op kind, or a null-safe empty map. */
    static Map<String, Object> intentForCell(Live ctx, String worldUuid, int x, int y, int z,
            String opKind) throws SQLException {
        return qRow(ctx,
                "SELECT i.intent_id, i.boundary_id, i.op_kind, i.intent_state, i.piston_exec_gen,"
                        + " i.actor_uuid FROM placed_block_intents i JOIN intent_cells c"
                        + " ON c.intent_id = i.intent_id WHERE c.world_uuid = ? AND c.x = ? AND c.y = ?"
                        + " AND c.z = ? AND i.op_kind = ? ORDER BY i.rowid DESC LIMIT 1",
                worldUuid, Long.valueOf(x), Long.valueOf(y), Long.valueOf(z), opKind);
    }

    static Map<String, Object> placedRowAt(Live ctx, String worldUuid, int x, int y, int z)
            throws SQLException {
        return qRow(ctx,
                "SELECT placement_id, placement_gen, block_def_id, def_revision, cell_state,"
                        + " host_material_key, expected_block_data, placer_uuid FROM placed_blocks"
                        + " WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?",
                worldUuid, Long.valueOf(x), Long.valueOf(y), Long.valueOf(z));
    }

    static List<Map<String, Object>> placedRowsForDef(Live ctx, String defId) throws SQLException {
        return qRows(ctx,
                "SELECT placement_id, placement_gen, block_def_id, x, y, z, cell_state,"
                        + " def_revision FROM placed_blocks WHERE block_def_id = ? ORDER BY x, y, z",
                defId);
    }

    static List<Map<String, Object>> gatewayPngs(Path root, String subDir) {
        List<Map<String, Object>> files = new ArrayList<>();
        if (root == null) {
            return files;
        }
        Path dir = root.resolve(subDir);
        List<Path> found = new ArrayList<>();
        try {
            if (Files.isDirectory(dir)) {
                try (var stream = Files.walk(dir)) {
                    stream.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)
                                    .endsWith(".png"))
                            .forEach(found::add);
                }
            }
        } catch (Exception ex) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("scanError", err(ex));
            files.add(error);
            return files;
        }
        found.sort(Comparator.comparing(p -> p.toString()));
        for (Path file : found) {
            Map<String, Object> entry = new LinkedHashMap<>();
            Path relative = root.relativize(file);
            entry.put("relativePath", relative.toString().replace('\\', '/'));
            try {
                entry.put("bytes", Long.valueOf(Files.size(file)));
                entry.put("sha256", sha256File(file));
            } catch (Exception ex) {
                entry.put("sha256Error", err(ex));
            }
            files.add(entry);
        }
        return files;
    }

    /**
     * Rich after-image snapshot for every command result. Sections that fail
     * to read are recorded as {@code <section>Error} instead of hiding the
     * rest of the snapshot. {@code extraWorldCells} maps a display name to
     * {@code int[]{x,y,z}}; state-recorded placement cells are added too.
     */
    static Map<String, Object> afterImage(Live ctx, String label,
            Map<String, int[]> extraWorldCells) {
        Map<String, Object> image = new LinkedHashMap<>();
        image.put("label", label);
        image.put("capturedAtEpochSec", Long.valueOf(nowSec()));
        try {
            image.put("coreCopyRefresherInstalled",
                    Boolean.valueOf(P3CoreCopyRefresher.isInstalled()));
            image.put("coreCopyRefreshCount",
                    Integer.valueOf(P3CoreCopyRefresher.refreshSuccessCount()));
            image.put("coreCopyRefreshFailures",
                    Integer.valueOf(P3CoreCopyRefresher.refreshFailureCount()));
            image.put("coreCopyRefreshLastError", P3CoreCopyRefresher.lastRefreshError());
            image.put("coreCopyRefreshLastSha256",
                    P3CoreCopyRefresher.lastRefreshCopySha256());
        } catch (Throwable ex) {
            image.put("coreCopyRefresherError", err(ex));
        }
        try {
            image.put("gateState", String.valueOf(ctx.runtime.gateState()));
            image.put("runtimeState", String.valueOf(ctx.runtime.state()));
            image.put("runtimeRunning", Boolean.valueOf(ctx.runtime.isRunning()));
            image.put("haltReason", ctx.runtime.haltReason());
            var classification = ctx.runtime.lastClassification();
            image.put("classificationPrimaryHaltCode", classification == null ? null
                    : classification.primaryHaltCode().haltCode());
            image.put("classificationNormalStart", Boolean.valueOf(
                    classification != null && classification.isNormalStart()));
            image.put("classificationAction", classification == null ? null
                    : String.valueOf(classification.action()));
        } catch (Exception ex) {
            image.put("runtimeError", err(ex));
        }
        try {
            image.put("configProfileId", ctx.config.configProfileId());
            image.put("runExecutionId", ctx.config.runExecutionId());
            image.put("deploymentId", ctx.config.deploymentId());
            image.put("controlEpoch", Long.valueOf(ctx.config.controlEpoch()));
            image.put("sealedRestoreSetId", ctx.config.sealedRestoreSetId().orElse(null));
            image.put("advertiseChunkSplit", Boolean.valueOf(ctx.config.advertiseChunkSplit()));
            image.put("gatewayBlocksRoot", ctx.config.gatewayBlocksRoot().toString());
        } catch (Exception ex) {
            image.put("configError", err(ex));
        }

        section(image, "blockDefs", () -> qRows(ctx,
                "SELECT block_def_id, creator_uuid, display_name, resolution_edge, texture_sha256,"
                        + " host_material_key, base_craft_material_key, physics_json, visibility,"
                        + " lifecycle_state, deleted_actor_kind, deleted_boundary_id,"
                        + " public_price_minor, has_script, revision, content_rev, created_epoch_sec,"
                        + " updated_epoch_sec FROM block_defs ORDER BY created_epoch_sec ASC, rowid ASC"));
        section(image, "blockQuotes", () -> qRows(ctx,
                "SELECT quote_id, buyer_uuid, order_kind, target_block_def_id, base_material_key,"
                        + " base_material_count, terms_fingerprint, expires_epoch_sec,"
                        + " consumed_order_id, created_epoch_sec FROM block_quotes"
                        + " ORDER BY created_epoch_sec ASC, rowid ASC"));
        section(image, "blockOrders", () -> qRows(ctx,
                "SELECT order_id, order_kind, order_status, buyer_uuid, seller_uuid, block_def_id,"
                        + " draft_id, quote_id, currency_id, reason_code, amount_minor, quantity,"
                        + " base_material_key, base_material_count, terms_fingerprint,"
                        + " core_operation_id, created_epoch_sec, updated_epoch_sec FROM block_orders"
                        + " ORDER BY created_epoch_sec ASC, rowid ASC"));
        section(image, "blockOrderEventsCount", () -> Long.valueOf(qLong(ctx,
                "SELECT COUNT(*) FROM block_order_events")));
        section(image, "placedBlocks", () -> qRows(ctx,
                "SELECT placement_id, placement_gen, block_def_id, def_revision, world_uuid, world_key,"
                        + " chunk_x, chunk_z, x, y, z, host_material_key, expected_block_data,"
                        + " state_index, placer_uuid, cell_state, placed_epoch_sec FROM placed_blocks"
                        + " ORDER BY world_uuid, x, y, z"));
        section(image, "placedBlockIntents", () -> qRows(ctx,
                "SELECT intent_id, boundary_id, op_kind, intent_state, piston_exec_gen, actor_uuid,"
                        + " world_uuid, chunk_x, chunk_z, created_epoch_sec FROM placed_block_intents"
                        + " ORDER BY rowid ASC"));
        section(image, "cellReservations", () -> qRows(ctx,
                "SELECT world_uuid, x, y, z, intent_id FROM cell_reservations ORDER BY intent_id"));
        section(image, "operationFences", () -> qRows(ctx,
                "SELECT fence_id, resource_key, owner_kind, owner_id, fence_kind, bound_boundary_id,"
                        + " fence_state, step_gen FROM operation_fences ORDER BY fence_id"));
        section(image, "assetAttempts", () -> qRows(ctx,
                "SELECT attempt_id, order_id, action, phase, actor_uuid, created_epoch_sec"
                        + " FROM asset_attempts ORDER BY created_epoch_sec ASC, rowid ASC"));
        section(image, "playerAssetGenerations", () -> qRows(ctx,
                "SELECT actor_uuid, next_alloc_gen, min_committed_gen, last_op_kind,"
                        + " last_committed_ref_id FROM player_asset_generations ORDER BY actor_uuid"));
        section(image, "playerAssetGenReservationsByState", () -> qRows(ctx,
                "SELECT reservation_state, COUNT(*) AS n FROM player_asset_gen_reservations"
                        + " GROUP BY reservation_state ORDER BY reservation_state"));
        section(image, "worldTextureAssets", () -> qRows(ctx,
                "SELECT sha256, bytes, asset_status, ever_put_submitted, observed_storage_gen,"
                        + " ref_count FROM world_texture_assets ORDER BY sha256"));
        section(image, "worldAssetUses", () -> qRows(ctx,
                "SELECT order_id, sha256, phase FROM world_asset_uses ORDER BY order_id"));
        section(image, "activeRedstonePulsesCount", () -> Long.valueOf(qLong(ctx,
                "SELECT COUNT(*) FROM active_redstone_pulses")));
        section(image, "dropLedgerByStatus", () -> qRows(ctx,
                "SELECT status, COUNT(*) AS n FROM drop_ledger GROUP BY status ORDER BY status"));
        section(image, "breakScriptAuditByStatus", () -> qRows(ctx,
                "SELECT fire_status, COUNT(*) AS n FROM break_script_audit GROUP BY fire_status"
                        + " ORDER BY fire_status"));
        section(image, "chunkSyncMeta00", () -> qRow(ctx,
                "SELECT world_uuid, world_key, chunk_x, chunk_z, chunk_gen, mirror_gen,"
                        + " content_version FROM chunk_sync_meta WHERE world_uuid = ?"
                        + " AND chunk_x = 0 AND chunk_z = 0", ctx.world().uuid()));

        // Checkpoints (top-level convenience keys plus the last row detail).
        try {
            Long maxSeq = qLongObj(ctx, "SELECT MAX(anchor_seq) FROM integrity_checkpoints");
            image.put("checkpointMaxSeq", maxSeq);
            image.put("checkpointCount", Long.valueOf(qLong(ctx,
                    "SELECT COUNT(*) FROM integrity_checkpoints")));
            Map<String, Object> last = maxSeq == null ? null : qRow(ctx,
                    "SELECT anchor_seq, boundary_id, boundary_step_seq, boundary_phase,"
                            + " boundary_outcome, boundary_domain, boundary_ref_id, restore_set_id"
                            + " FROM integrity_checkpoints WHERE anchor_seq = ?", maxSeq);
            image.put("checkpointLast", last);
        } catch (Exception ex) {
            image.put("checkpointError", err(ex));
        }

        // WAL facts.
        Map<String, Object> wal = walFacts(ctx);
        image.put("externalWal", wal);
        image.put("walLines", wal.get("walLines"));
        image.put("walLastSeq", wal.get("walLastSeq"));
        image.put("walSha256", wal.get("walSha256"));
        image.put("mirrorSha256", wal.get("mirrorSha256"));

        // CustomBlockService snapshot.
        try {
            var snapshot = ctx.customBlockService.currentSnapshot();
            Map<String, Object> service = new LinkedHashMap<>();
            service.put("initialized", Boolean.valueOf(snapshot.initialized()));
            service.put("anchorSeq", Long.valueOf(snapshot.anchorSeq()));
            service.put("definitionCount", Long.valueOf(snapshot.definitionsById().size()));
            List<Object> cells = new ArrayList<>();
            for (var entry : snapshot.placedByCell().values()) {
                Map<String, Object> cellInfo = new LinkedHashMap<>();
                cellInfo.put("worldUuid", entry.snapshot().worldUuid());
                cellInfo.put("x", Long.valueOf(entry.snapshot().x()));
                cellInfo.put("y", Long.valueOf(entry.snapshot().y()));
                cellInfo.put("z", Long.valueOf(entry.snapshot().z()));
                cellInfo.put("blockDefId", entry.snapshot().blockDefId());
                cellInfo.put("placementId", entry.placementId());
                cellInfo.put("placementGen", Long.valueOf(entry.placementGen()));
                cellInfo.put("cellState", entry.cellState());
                cells.add(cellInfo);
            }
            service.put("placedCells", cells);
            service.put("placedCellCount", Long.valueOf(cells.size()));
            image.put("customBlockService", service);
            image.put("snapshotAnchorSeq", Long.valueOf(snapshot.anchorSeq()));
            image.put("snapshotDefinitionCount", Long.valueOf(snapshot.definitionsById().size()));
            image.put("snapshotPlacedCellCount", Long.valueOf(snapshot.placedByCell().size()));
        } catch (Exception ex) {
            image.put("customBlockServiceError", err(ex));
        }

        // Shared chunk (worldKey, 0, 0).
        try {
            ChunkKey key = sharedChunk00Key(ctx);
            var shared = ctx.chunkSyncManager.sharedChunk(key);
            if (shared.isEmpty()) {
                Map<String, Object> absent = new LinkedHashMap<>();
                absent.put("present", Boolean.FALSE);
                absent.put("coordKey", key.coordKey());
                image.put("sharedChunk00", absent);
                image.put("sharedChunk00ContentVersion", Long.valueOf(-1L));
            } else {
                var chunk = shared.get();
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("present", Boolean.TRUE);
                info.put("coordKey", key.coordKey());
                info.put("chunkGen", Long.valueOf(chunk.chunkGen()));
                info.put("contentVersion", Long.valueOf(chunk.contentVersion()));
                info.put("mirrorGen", Long.valueOf(chunk.mirrorGen()));
                List<Object> blocks = new ArrayList<>();
                for (var block : chunk.blocks()) {
                    Map<String, Object> b = new LinkedHashMap<>();
                    b.put("x", Long.valueOf(block.x()));
                    b.put("y", Long.valueOf(block.y()));
                    b.put("z", Long.valueOf(block.z()));
                    b.put("blockDefId", block.blockDefId());
                    b.put("revision", Long.valueOf(block.revision()));
                    b.put("stateIndex", Long.valueOf(block.stateIndex()));
                    b.put("postedHostMaterialKey", block.hostMaterialKey());
                    blocks.add(b);
                }
                info.put("blocks", blocks);
                info.put("blockCount", Long.valueOf(blocks.size()));
                image.put("sharedChunk00", info);
                image.put("sharedChunk00ContentVersion", Long.valueOf(chunk.contentVersion()));
                image.put("sharedChunk00ChunkGen", Long.valueOf(chunk.chunkGen()));
            }
        } catch (Exception ex) {
            image.put("sharedChunk00Error", err(ex));
        }

        // Gateway PNG inventory.
        try {
            Path root = ctx.config.gatewayBlocksRoot();
            Map<String, Object> gateway = new LinkedHashMap<>();
            gateway.put("blocksRoot", root.toString());
            gateway.put("draftPngs", gatewayPngs(root, "draft"));
            gateway.put("worldPngs", gatewayPngs(root, "world"));
            image.put("gatewayBlocksRootFiles", gateway);
        } catch (Exception ex) {
            image.put("gatewayBlocksRootFilesError", err(ex));
        }

        // Core facts (balance + operations counts).
        Map<String, Object> core = coreFacts(ctx);
        image.put("core", core);
        image.put("coreBalanceMinor", core.get("balanceMinor"));
        image.put("coreOperationsCount", core.get("coreOperationsCount"));

        // Convenience counts.
        image.put("blockDefCount", Long.valueOf(asListSize(image.get("blockDefs"))));
        image.put("placedBlockCount", Long.valueOf(asListSize(image.get("placedBlocks"))));

        // Live world block types for inspected cells (main thread).
        Map<String, int[]> cells = new LinkedHashMap<>();
        if (extraWorldCells != null) {
            cells.putAll(extraWorldCells);
        }
        try {
            Map<String, Object> placements = placementsFromState(loadSharedState(probeDir()));
            for (Map.Entry<String, Object> entry : placements.entrySet()) {
                if (entry.getValue() instanceof Map<?, ?> placement) {
                    Object px = placement.get("x");
                    Object py = placement.get("y");
                    Object pz = placement.get("z");
                    if (px instanceof Number && py instanceof Number && pz instanceof Number) {
                        cells.putIfAbsent(entry.getKey(), new int[] {
                                ((Number) px).intValue(), ((Number) py).intValue(),
                                ((Number) pz).intValue()});
                    }
                }
            }
        } catch (Exception ignored) {
            // State placement cells are best-effort context only.
        }
        if (!cells.isEmpty()) {
            try {
                Map<String, Object> worldBlocks = callMain(ctx.probe, () -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    if (Bukkit.getWorlds().isEmpty()) {
                        return out;
                    }
                    World world = Bukkit.getWorlds().get(0);
                    for (Map.Entry<String, int[]> cell : cells.entrySet()) {
                        int[] coords = cell.getValue();
                        Map<String, Object> info = new LinkedHashMap<>();
                        info.put("x", Long.valueOf(coords[0]));
                        info.put("y", Long.valueOf(coords[1]));
                        info.put("z", Long.valueOf(coords[2]));
                        try {
                            info.put("type", world.getBlockAt(coords[0], coords[1], coords[2])
                                    .getType().name());
                        } catch (Exception ex) {
                            info.put("error", err(ex));
                        }
                        out.put(cell.getKey(), info);
                    }
                    return out;
                });
                image.put("worldBlocks", worldBlocks);
            } catch (Exception ex) {
                image.put("worldBlocksError", err(ex));
            }
        }
        return image;
    }

    private static int asListSize(Object value) {
        return value instanceof List<?> list ? list.size() : -1;
    }

    private interface SectionSupplier {
        Object get() throws Exception;
    }

    private static void section(Map<String, Object> image, String key, SectionSupplier supplier) {
        try {
            image.put(key, supplier.get());
        } catch (Exception ex) {
            image.put(key + "Error", err(ex));
        }
    }
}
