package dev.fugu.blocks.harness.p2probe;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.net.BlocksWireRouter;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.DeliveryGrantService;
import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.blocks.plugin.FuguBlocksConfig;
import dev.fugu.blocks.plugin.FuguBlocksRuntime;
import dev.fugu.blocks.plugin.PaperBlockEventAdapter;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.vm.BlockScriptVm;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.EventFlowTimingTuple;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.blocks.world.MonotonicOrder;
import dev.fugu.blocks.world.NoEventWithdrawalEvidence;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.PhysicalEvidence;
import dev.fugu.blocks.world.PlayerPhysicalEvidence;
import dev.fugu.blocks.world.PulsePhysicalEvidence;
import dev.fugu.blocks.world.RegionMcaProof;
import dev.fugu.blocks.world.TimingEvidence;
import dev.fugu.blocks.world.WorldCell;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.zip.GZIPOutputStream;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shared live-context, DB, reflection, evidence-fixture and JSON helpers for
 * the B-233b P2 probe cases. Everything here operates on the live
 * FuguBlocks plugin instance obtained through the Bukkit plugin manager;
 * production classes are imported directly (the probe depends on FuguCore and
 * FuguBlocks), and only package-private seams are reached by reflection.
 */
final class ProbeSupport {

    private ProbeSupport() {}

    static final String SHA_A = "a".repeat(64);
    static final String SHA_B = "b".repeat(64);
    static final String SHA_C = "c".repeat(64);
    static final String SHA_D = "d".repeat(64);
    static final String SHA_E = "e".repeat(64);
    static final String FALLBACK_WORLD_UUID = "223e4567-e89b-42d3-a456-426614174099";
    static final String FALLBACK_WORLD_KEY = "minecraft:overworld";

    // Dedicated probe actors (fresh lineage per case; cases run on clones).
    static String probeActor(int suffix) {
        return String.format(Locale.ROOT, "123e4567-e89b-42d3-a456-4266141740%02x", suffix);
    }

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
        // Unwrap one reflection layer so the recorded cause is the real failure.
        if (ex instanceof InvocationTargetException ite && ite.getTargetException() != null) {
            root = ite.getTargetException();
        }
        String message = root.getMessage();
        String text = root.getClass().getName() + (message == null ? "" : ": " + message);
        text = text.replace('\n', ' ').replace('\r', ' ');
        return text.length() > 600 ? text.substring(0, 600) : text;
    }

    static long nowMs() {
        return System.currentTimeMillis();
    }

    static long nowSec() {
        return System.currentTimeMillis() / 1000L;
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

    // ----------------------------------------------------------- live context

    record WorldInfo(String uuid, String key, Path folder) {}

    static final class Live {
        final JavaPlugin probe;
        final Object blocksPluginObj;
        final FuguBlocksRuntime runtime;
        final BlocksDatabase database;
        final DbStudioActionPort studioPort;
        final DbStudioActionPort.WalAnchorPublisher anchorPublisher;
        final PhysicalBlockAuthority physicalAuthority;
        final ConfirmedWorldInventory confirmedInventory;
        final BlocksWireRouter router;
        final PaperBlockEventAdapter eventAdapter;
        final BlockScriptVm blockScriptVm;
        final OnBreakScriptCoordinator breakCoordinator;
        final FuguBlocksConfig config;
        final RuntimeExecutionGate gate;
        final ExternalWalStore walStore;
        final ChunkSyncManager chunkSyncManager;
        final ImmutableCustomBlockService customBlockService;
        final DraftLifecycleService draftService;
        final DeliveryGrantService deliveryGrantService;
        private volatile WorldInfo worldInfo;

        Live(JavaPlugin probe, Object blocksPluginObj, FuguBlocksRuntime runtime,
                BlocksDatabase database, DbStudioActionPort studioPort,
                DbStudioActionPort.WalAnchorPublisher anchorPublisher,
                PhysicalBlockAuthority physicalAuthority,
                ConfirmedWorldInventory confirmedInventory, BlocksWireRouter router,
                PaperBlockEventAdapter eventAdapter, BlockScriptVm blockScriptVm,
                OnBreakScriptCoordinator breakCoordinator, FuguBlocksConfig config) {
            this.probe = probe;
            this.blocksPluginObj = blocksPluginObj;
            this.runtime = runtime;
            this.database = database;
            this.studioPort = studioPort;
            this.anchorPublisher = anchorPublisher;
            this.physicalAuthority = physicalAuthority;
            this.confirmedInventory = confirmedInventory;
            this.router = router;
            this.eventAdapter = eventAdapter;
            this.blockScriptVm = blockScriptVm;
            this.breakCoordinator = breakCoordinator;
            this.config = config;
            this.gate = runtime.executionGate();
            this.walStore = anchorPublisher.walStore();
            this.chunkSyncManager = runtime.ports().chunkSyncManager();
            this.customBlockService = runtime.customBlockService();
            Object draft = findFieldOfType(studioPort, DraftLifecycleService.class);
            this.draftService = draft instanceof DraftLifecycleService dls
                    ? dls : new DraftLifecycleService(runtime.ports().scriptPolicyPort());
            Object delivery = null;
            Object claimPort = findFieldOfType(studioPort, dev.fugu.blocks.plugin.PaperClaimPort.class);
            if (claimPort != null) {
                delivery = findFieldOfType(claimPort, DeliveryGrantService.class);
            }
            this.deliveryGrantService = delivery instanceof DeliveryGrantService dgs
                    ? dgs : new DeliveryGrantService(gate);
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

        String playerUuid(String playerName) {
            try {
                String uuid = callMain(probe, () -> {
                    Player player = Bukkit.getPlayerExact(playerName);
                    return player == null ? null : player.getUniqueId().toString();
                });
                if (uuid != null) {
                    return uuid;
                }
            } catch (Exception ignored) {
                // Fall through to the deterministic offline UUID below.
            }
            return offlineUuid(playerName);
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
        PhysicalBlockAuthority physicalAuthority = requireField(bp,
                "physicalAuthority", PhysicalBlockAuthority.class);
        ConfirmedWorldInventory confirmedInventory = requireField(bp,
                "confirmedInventory", ConfirmedWorldInventory.class);
        BlocksWireRouter router = requireField(bp, "router", BlocksWireRouter.class);
        PaperBlockEventAdapter eventAdapter = requireField(bp,
                "eventAdapter", PaperBlockEventAdapter.class);
        BlockScriptVm blockScriptVm = requireField(bp, "blockScriptVm", BlockScriptVm.class);
        OnBreakScriptCoordinator breakCoordinator = requireField(bp,
                "breakCoordinator", OnBreakScriptCoordinator.class);
        Method flatten = bp.getClass().getDeclaredMethod("flattenConfig");
        flatten.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> flat = (Map<String, String>) flatten.invoke(bp);
        FuguBlocksConfig config = FuguBlocksConfig.load(flat);
        return new Live(probe, bp, runtime, database, studioPort, anchorPublisher,
                physicalAuthority, confirmedInventory, router, eventAdapter, blockScriptVm,
                breakCoordinator, config);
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

    static Object findFieldOfType(Object target, Class<?> wantedType) {
        if (target == null) {
            return null;
        }
        Class<?> type = target.getClass();
        while (type != null) {
            for (Field field : type.getDeclaredFields()) {
                try {
                    field.setAccessible(true);
                    Object value = field.get(target);
                    if (value != null && wantedType.isInstance(value)) {
                        return value;
                    }
                } catch (RuntimeException | IllegalAccessException ignored) {
                    // Best-effort field scan (live-instance discovery only).
                }
            }
            type = type.getSuperclass();
        }
        return null;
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
            completed = done.await(15L, TimeUnit.SECONDS);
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

    static String offlineUuid(String playerName) {
        try {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            byte[] bytes = md5.digest(("OfflinePlayer:" + playerName)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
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

    // -------------------------------------------------------------------- DB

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
        synchronized (ctx.database) {
            try (PreparedStatement ps = ctx.database.connection().prepareStatement(sql)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        }
    }

    static Long qLongObj(Live ctx, String sql, Object... params) throws SQLException {
        synchronized (ctx.database) {
            try (PreparedStatement ps = ctx.database.connection().prepareStatement(sql)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    Object value = rs.getObject(1);
                    return value == null ? null : Long.valueOf(((Number) value).longValue());
                }
            }
        }
    }

    static void exec(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            ps.executeUpdate();
        }
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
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

    static String sha256Bytes(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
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

    /**
     * True only when a walFacts map was captured without any read error: used
     * by destructive-case unchanged assertions so a failed read on both sides
     * can never make "WAL unchanged" vacuously true.
     */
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

    static Map<String, Object> withWalFacts(Map<String, Object> base, Live ctx, String prefix) {
        Map<String, Object> merged = new LinkedHashMap<>(base);
        for (Map.Entry<String, Object> entry : walFacts(ctx).entrySet()) {
            merged.put(prefix + entry.getKey(), entry.getValue());
        }
        return merged;
    }

    // ------------------------------------------------------- evidence fixtures

    static EventFlowTimingTuple eventTiming() {
        return new EventFlowTimingTuple(10L, 11L, 1_000L, 12L, 1L, 1_100L, 1_200L,
                MonotonicOrder.of(12L, 1_200L, 1L));
    }

    static NoEventWithdrawalEvidence withdrawalTiming() {
        return new NoEventWithdrawalEvidence(9L, "admission-tok-1", true, true, true, true,
                SHA_B, MonotonicOrder.of(9L, 900L, 1L));
    }

    static PlayerPhysicalEvidence placeEvidence(WorldCell cell, String intentId, String actor,
            PhysicalEvidence.ProofContract contract, TimingEvidence timing, long mirrorGen) {
        RegionMcaProof proof = contract == PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE
                ? RegionMcaProof.successAfterImage(cell.chunkX(), cell.chunkZ(), mirrorGen,
                        intentId, "minecraft:stone", RegionMcaProof.ObservedProof.allMatchedForTest())
                : RegionMcaProof.noEffectUnmanaged(cell.chunkX(), cell.chunkZ(), "minecraft:air",
                        RegionMcaProof.ObservedProof.allMatchedForTest());
        return new PlayerPhysicalEvidence("PLACE", actor, 1L, 0, SHA_B, SHA_C,
                List.of(cell), timing, "dat-proof", List.of(proof), contract, timing.order());
    }

    static PlayerPhysicalEvidence breakEvidence(WorldCell cell, String intentId, String actor,
            long mirrorGen) {
        EventFlowTimingTuple timing = eventTiming();
        return new PlayerPhysicalEvidence("BREAK", actor, 1L, 1, null, null,
                List.of(cell), timing, null,
                List.of(RegionMcaProof.successAfterImage(cell.chunkX(), cell.chunkZ(), mirrorGen,
                        intentId, "minecraft:air",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, timing.order());
    }

    static PulsePhysicalEvidence pulseEvidence(PulsePhysicalEvidence.Phase phase, String pulseId,
            long gen, String placementId, String defId, WorldCell cell, boolean mca,
            long newMirror) {
        return new PulsePhysicalEvidence(phase, pulseId, gen, placementId, 1L, defId, cell,
                "minecraft:stone", "minecraft:redstone_block", "pre-proof", "post-proof",
                mca, newMirror, MonotonicOrder.of(50L, 5_000L, gen));
    }

    static byte[] pngBytes(int width, int height) {
        byte[] bytes = new byte[33];
        int[] magic = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < magic.length; i++) {
            bytes[i] = (byte) magic[i];
        }
        bytes[11] = 13;
        bytes[12] = 'I';
        bytes[13] = 'H';
        bytes[14] = 'D';
        bytes[15] = 'R';
        bytes[16] = (byte) (width >>> 24);
        bytes[17] = (byte) (width >>> 16);
        bytes[18] = (byte) (width >>> 8);
        bytes[19] = (byte) width;
        bytes[20] = (byte) (height >>> 24);
        bytes[21] = (byte) (height >>> 16);
        bytes[22] = (byte) (height >>> 8);
        bytes[23] = (byte) height;
        bytes[24] = 8;
        return bytes;
    }

    // ------------------------------------------------------------ DB fixtures

    /** Idempotent texture + block-def fixture (same column shape as the unit-test support). */
    static void ensureTextureAndDef(Live ctx, String defId, String creatorUuid) throws Exception {
        ctx.database.inImmediateTransactionVoid(conn -> {
            exec(conn, "INSERT OR IGNORE INTO world_texture_assets(sha256, bytes, asset_status,"
                    + " ever_put_submitted, observed_storage_gen, ref_count, created_epoch_sec)"
                    + " VALUES (?, 10, 'UPLOADED_REFERENCED', 1, 0, 1, 100)", SHA_A);
            exec(conn, "INSERT OR IGNORE INTO block_defs(block_def_id, creator_uuid, display_name,"
                    + " resolution_edge, texture_sha256, host_material_key, base_craft_material_key,"
                    + " physics_json, visibility, lifecycle_state, deleted_actor_kind,"
                    + " deleted_boundary_id, public_price_minor, has_script, revision, content_rev,"
                    + " created_epoch_sec, updated_epoch_sec)"
                    + " VALUES (?, ?, 'name', 16, ?, 'minecraft:stone', 'minecraft:stone', '{}',"
                    + " 'PRIVATE', 'ACTIVE', NULL, NULL, 0, 0, 0, 1, 100, 100)",
                    defId, creatorUuid, SHA_A);
            exec(conn, "UPDATE block_defs SET revision = 1 WHERE block_def_id = ? AND revision = 0",
                    defId);
        });
    }

    record PlacedRef(WorldCell cell, String placementId, long reservedGen) {}

    static PlacedRef placeCellFully(Live ctx, String actor, String defId, WorldCell cell,
            String intentId, String placementId, String worldKey, boolean releaseFence)
            throws Exception {
        long nowMs = nowMs();
        PhysicalBlockAuthority.PlaceRequest req = new PhysicalBlockAuthority.PlaceRequest(
                intentId, "phys:" + intentId, actor, "nonce-" + intentId, cell, worldKey, defId,
                "expected-v1", "{}", SHA_D, "fence-" + intentId, nowSec(), nowMs);
        PlayerLineageStore.ReservationRow reservation = ctx.physicalAuthority.beginPlace(req);
        ctx.physicalAuthority.markPlaceWorldObservedSubmitted(
                intentId, actor, reservation.reservedGen(), nowMs + 100L);
        PhysicalBlockAuthority.PlacedBlockData placed = new PhysicalBlockAuthority.PlacedBlockData(
                placementId, worldKey, defId, 1L, "minecraft:stone", "minecraft:stone", 0, actor);
        ctx.physicalAuthority.commitPlaceCommitted(intentId, placed,
                placeEvidence(cell, intentId, actor,
                        PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, eventTiming(), 7L),
                SHA_D, nowMs + 200L);
        if (releaseFence) {
            ctx.physicalAuthority.releaseFenceAfterAnchorProved("fence-" + intentId);
        }
        return new PlacedRef(cell, placementId, reservation.reservedGen());
    }

    // --------------------------------------------------------- .dat fixtures

    private interface NbtWriter {
        void write(DataOutputStream out) throws IOException;
    }

    static byte[] nbtBytes(NbtWriter writer) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            writer.write(new DataOutputStream(baos));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        return baos.toByteArray();
    }

    static byte[] nbtTagString(String name, String value) {
        return nbtBytes(out -> {
            out.writeByte(8);
            out.writeUTF(name);
            out.writeUTF(value);
        });
    }

    static byte[] nbtTagCompound(String name, byte[]... entries) {
        return nbtBytes(out -> {
            out.writeByte(10);
            out.writeUTF(name);
            for (byte[] entry : entries) {
                out.write(entry);
            }
            out.writeByte(0);
        });
    }

    static byte[] nbtRootCompound(byte[]... entries) {
        return nbtTagCompound("", entries);
    }

    static void writeGzippedDat(Path file, byte[] decompressedNbt) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        try (GZIPOutputStream gz = new GZIPOutputStream(Files.newOutputStream(file))) {
            gz.write(decompressedNbt);
        }
    }

    static byte[] datRoot(String ownerUuid, String customText) {
        byte[] uuidTag = nbtTagString("UUID", ownerUuid);
        if (customText == null) {
            return nbtRootCompound(uuidTag);
        }
        return nbtRootCompound(uuidTag, nbtTagString("CustomText", customText));
    }
}
