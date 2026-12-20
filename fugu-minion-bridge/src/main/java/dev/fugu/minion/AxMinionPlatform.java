package dev.fugu.minion;

import com.artillexstudios.axminions.api.AxMinionsAPI;
import com.artillexstudios.axminions.api.minions.Minion;
import com.artillexstudios.axminions.api.minions.miniontype.MinionType;
import com.artillexstudios.axminions.api.minions.miniontype.MinionTypes;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.security.CodeSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.bukkit.Location;

/**
 * AxMinions 1.0.20 platform bridge (B-302 R4-A/R6-A/R9-A): pinned-JAR verification, reflective
 * {@code H2DataHandler.dataSource} JDBC access, {@code AxMinionsPlugin.Companion.getDataQueue()}
 * submission, the shared {@code applyGate} + monotonic {@code applyEpoch} stop barrier, placement
 * generations and the frozen money-schedule probe. Every reflection failure fails closed — callers
 * must treat an unavailable platform as feature OFF before any charge happens. {@code setLevel} /
 * {@code markDirty} / {@code saveMinion} are never called from here (the only write is the CAS
 * {@code UPDATE} inside the DataQueue task, followed by reflective {@code level} field alignment).
 */
final class AxMinionPlatform {

    /** SHA-256 of the pinned distribution {@code AxMinions-1.0.20-all.jar}. */
    static final String PINNED_JAR_SHA256 = "911a6ffce59d2d32ad07ad82114c841e52107bdebfc6aa76e4986576c0ac59e3";
    private static final String PLUGIN_CLASS = "com.artillexstudios.axminions.AxMinionsPlugin";
    private static final String PLUGIN_CLASS_RESOURCE = "com/artillexstudios/axminions/AxMinionsPlugin.class";
    private static final int JDBC_TIMEOUT_SECONDS = 10;

    record DbRow(int id, int level, long actions, String ownerId, String typeId, int locationId) {
        /**
         * Immutable-field snapshot digest for apply evidence: identity/location/owner/type/level only.
         * Mutable fields (actions) are excluded so later legitimate action growth cannot invalidate
         * an already-written receipt during recovery.
         */
        String snapshotSha() {
            return Hashes.sha256Hex(
                    "axrow-immutable|v1|" + id + "|" + level + "|" + ownerId + "|" + typeId + "|" + locationId);
        }
    }

    record LiveRef(String locKey, int locationId, java.util.UUID owner, String typeId, int level, long actions) {}

    interface DbPort {
        Optional<DbRow> selectByLocationId(int locationId) throws Exception;

        int casLevel(int id, int locationId, int fromLevel, int toLevel) throws Exception;
    }

    private final Logger logger;
    private final BooleanSupplier pluginEnabled;
    private final BooleanSupplier axEnabled;
    private final Map<String, Integer> knownLocationIds = new ConcurrentHashMap<>();
    private final Object knownLock = new Object();

    private volatile Boolean jarOk;
    private volatile Object cachedApi;
    private volatile Object cachedDataHandler;
    private volatile DataSource cachedDataSource;
    private volatile Method cachedSubmit;
    private volatile Consumer<Runnable> queueSubmitter;

    private final java.util.concurrent.locks.ReentrantLock applyGate = new java.util.concurrent.locks.ReentrantLock();
    private final AtomicLong applyEpoch = new AtomicLong();
    private final AtomicLong applyTaskSeq = new AtomicLong();
    private volatile boolean accepting = true;
    private volatile boolean gateClosed;

    private PlacementGenerations generations;

    AxMinionPlatform(Logger logger, BooleanSupplier pluginEnabled, BooleanSupplier axEnabled) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.pluginEnabled = pluginEnabled;
        this.axEnabled = axEnabled;
        this.queueSubmitter = this::submitToAxDataQueueReflective;
    }

    /** Test seam: replaces the reflective DataQueue submitter. */
    void setQueueSubmitterForTest(Consumer<Runnable> submitter) {
        this.queueSubmitter = Objects.requireNonNull(submitter, "submitter");
    }

    boolean pluginEnabledNow() {
        return pluginEnabled != null && pluginEnabled.getAsBoolean();
    }

    boolean axEnabledNow() {
        return axEnabled != null && axEnabled.getAsBoolean();
    }

    private volatile long lastProbeSuccessAtMs;

    /** Marks a successful off-main DB probe round (Ax generation availability for restore checks). */
    void noteProbeSuccess() {
        lastProbeSuccessAtMs = System.currentTimeMillis();
    }

    boolean probeAvailable() {
        long at = lastProbeSuccessAtMs;
        return at > 0L && System.currentTimeMillis() - at <= 15L * 60L * 1000L;
    }

    void setGenerations(PlacementGenerations generations) {
        this.generations = generations;
    }

    PlacementGenerations generations() {
        return generations;
    }

    // ---------------------------------------------------------------------------------------------
    // Pinned JAR verification (CodeSource file SHA + independent class-resource comparison)
    // ---------------------------------------------------------------------------------------------

    boolean jarOk() {
        Boolean cached = jarOk;
        if (cached != null) {
            return cached;
        }
        boolean ok = verifyPinnedJar();
        jarOk = ok;
        try {
            cachedApi = AxMinionsAPI.getINSTANCE();
        } catch (Throwable ignored) {
            cachedApi = null;
        }
        return ok;
    }

    boolean verifyPinnedJar() {
        try {
            ClassLoader loader = AxMinionPlatform.class.getClassLoader();
            Class<?> pluginClass = Class.forName(PLUGIN_CLASS, false, loader);
            CodeSource source = pluginClass.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return false;
            }
            File jarFile = new File(source.getLocation().toURI());
            if (!jarFile.isFile()) {
                return false;
            }
            String fileSha = sha256File(jarFile);
            if (!PINNED_JAR_SHA256.equals(fileSha)) {
                logger.warning("AxMinions loaded JAR SHA-256 mismatch (expected pinned 1.0.20); overhaul stays OFF");
                return false;
            }
            String jarEntrySha;
            try (JarFile jar = new JarFile(jarFile)) {
                JarEntry entry = jar.getJarEntry(PLUGIN_CLASS_RESOURCE);
                if (entry == null) {
                    return false;
                }
                try (InputStream in = jar.getInputStream(entry)) {
                    jarEntrySha = sha256Stream(in);
                }
            }
            String resourceSha;
            // Use the AxMinions plugin class's own defining loader, not FuguMinionBridge's:
            // Paper plugin class loaders delegate classes across plugin dependencies but not
            // arbitrary resource streams, so the bridge loader returns null even when the
            // dependency jar is intact (found in B-302 isolation verification). The class
            // resource is still compared independently against the CodeSource jar entry.
            try (InputStream in = pluginClass.getResourceAsStream("/" + PLUGIN_CLASS_RESOURCE)) {
                if (in == null) {
                    return false;
                }
                resourceSha = sha256Stream(in);
            }
            if (!jarEntrySha.equals(resourceSha)) {
                logger.warning("AxMinions loaded class resource differs from JAR entry; overhaul stays OFF");
                return false;
            }
            return true;
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "AxMinions pinned JAR verification failed; overhaul stays OFF", ex);
            return false;
        }
    }

    private static String sha256File(File file) throws Exception {
        try (InputStream in = Files.newInputStream(file.toPath())) {
            return sha256Stream(in);
        }
    }

    private static String sha256Stream(InputStream in) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) >= 0) {
            if (read > 0) {
                digest.update(buffer, 0, read);
            }
        }
        StringBuilder out = new StringBuilder(64);
        for (byte b : digest.digest()) {
            out.append(Character.forDigit((b >> 4) & 0xF, 16));
            out.append(Character.forDigit(b & 0xF, 16));
        }
        return out.toString();
    }

    // ---------------------------------------------------------------------------------------------
    // Economy provider identity
    // ---------------------------------------------------------------------------------------------

    boolean registerEconomy(Object integration) {
        try {
            AxMinionsAPI api = AxMinionsAPI.getINSTANCE();
            if (api == null || api.getIntegrations() == null || integration == null) {
                return false;
            }
            api.getIntegrations()
                    .register((com.artillexstudios.axminions.api.integrations.Integration) integration);
            return economyMatches(integration);
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "AxMinions economy provider registration failed", ex);
            return false;
        }
    }

    boolean economyMatches(Object registeredInstance) {
        try {
            AxMinionsAPI api = AxMinionsAPI.getINSTANCE();
            if (api == null || api.getIntegrations() == null || registeredInstance == null) {
                return false;
            }
            return api.getIntegrations().getEconomyIntegration() == registeredInstance;
        } catch (Throwable ex) {
            return false;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Money schedule probe (all non-seller types, Lv2..10 strict equality)
    // ---------------------------------------------------------------------------------------------

    boolean moneyScheduleOk() {
        try {
            Map<String, MinionType> types = MinionTypes.getMinionTypes();
            if (types == null || types.isEmpty()) {
                return false;
            }
            for (String expected : UpgradeMoney.EXPECTED_TYPE_IDS) {
                if (!types.containsKey(expected)) {
                    return false;
                }
            }
            for (Map.Entry<String, MinionType> entry : types.entrySet()) {
                String id = entry.getKey();
                MinionType type = entry.getValue();
                if (id == null || type == null || "seller".equalsIgnoreCase(id)) {
                    continue;
                }
                double[] values = new double[9];
                for (int level = 2; level <= 10; level++) {
                    values[level - 2] = type.getDouble("requirements.money", level);
                }
                if (!UpgradeMoney.matchesSchedule(values)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // DataQueue (reflective Companion.getDataQueue().submit(Runnable))
    // ---------------------------------------------------------------------------------------------

    boolean submitToDataQueue(Runnable task) {
        try {
            queueSubmitter.accept(task);
            return true;
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "AxMinions DataQueue submit failed", ex);
            return false;
        }
    }

    private void submitToAxDataQueueReflective(Runnable task) {
        try {
            ClassLoader loader = AxMinionPlatform.class.getClassLoader();
            Class<?> pluginClass = Class.forName(PLUGIN_CLASS, false, loader);
            Field companionField = pluginClass.getField("Companion");
            Object companion = companionField.get(null);
            if (companion == null) {
                throw new IllegalStateException("AxMinionsPlugin.Companion unavailable");
            }
            Method getDataQueue = companion.getClass().getMethod("getDataQueue");
            Object queue = getDataQueue.invoke(companion);
            if (queue == null) {
                throw new IllegalStateException("AxMinions data queue unavailable");
            }
            Method submit = queue.getClass().getMethod("submit", Runnable.class);
            submit.invoke(queue, task);
        } catch (InvocationTargetException ex) {
            throw new IllegalStateException("AxMinions DataQueue submit failed", ex.getCause());
        } catch (ReflectiveOperationException | RuntimeException ex) {
            throw new IllegalStateException("AxMinions DataQueue unavailable", ex);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Apply gate / epoch stop barrier (R9-A)
    // ---------------------------------------------------------------------------------------------

    /**
     * Submits an apply task to the Ax DataQueue. The task re-checks gate/epoch before and after
     * acquiring {@code applyGate}; a closed gate or changed epoch means <em>nothing is written</em>.
     */
    boolean submitApply(Runnable body) {
        return submitApply(body, null);
    }

    /** {@code onDropped} runs when the gate/epoch check discards the task without executing the body. */
    boolean submitApply(Runnable body, Runnable onDropped) {
        if (body == null || !accepting || gateClosed) {
            if (onDropped != null) {
                onDropped.run();
            }
            return false;
        }
        long epochAtSubmit = applyEpoch.get();
        Runnable wrapped =
                () -> {
                    if (gateClosed || applyEpoch.get() != epochAtSubmit) {
                        if (onDropped != null) {
                            onDropped.run();
                        }
                        return;
                    }
                    applyGate.lock();
                    try {
                        if (gateClosed || applyEpoch.get() != epochAtSubmit) {
                            if (onDropped != null) {
                                onDropped.run();
                            }
                            return;
                        }
                        body.run();
                    } finally {
                        applyGate.unlock();
                    }
                };
        return submitToDataQueue(wrapped);
    }

    /** Drops cached handler/DataSource/JAR verdict when the live AxMinions API instance changed (reload). */
    void invalidateCachesIfReloaded() {
        try {
            Object api = AxMinionsAPI.getINSTANCE();
            if (api != cachedApi) {
                cachedApi = api;
                cachedDataHandler = null;
                cachedDataSource = null;
                jarOk = null;
            }
        } catch (Throwable ignored) {
            // Next accessor re-resolves fail-closed.
        }
    }

    /**
     * Stop barrier: closes new acceptance, then waits (without timeout) for any running apply task
     * to finish entirely, then closes the gate and increments the epoch so queued stale tasks can
     * never write after the barrier. Called first in {@code onDisable} (bridge disables before
     * AxMinions thanks to softdepend ordering, so our barrier precedes Ax's stop-save).
     */
    void closeGateAndAwait() {
        accepting = false;
        applyGate.lock();
        try {
            gateClosed = true;
            applyEpoch.incrementAndGet();
        } finally {
            applyGate.unlock();
        }
    }

    void reopenGate() {
        accepting = true;
        gateClosed = false;
    }

    boolean gateOpen() {
        return accepting && !gateClosed;
    }

    long applyEpoch() {
        return applyEpoch.get();
    }

    long nextApplyTaskSeq() {
        return applyTaskSeq.incrementAndGet();
    }

    // ---------------------------------------------------------------------------------------------
    // JDBC via reflective H2DataHandler.dataSource (never on the main thread)
    // ---------------------------------------------------------------------------------------------

    DataSource dataSource() {
        try {
            AxMinionsAPI api = AxMinionsAPI.getINSTANCE();
            if (api == null) {
                return null;
            }
            Object handler = api.getDataHandler();
            if (handler == null) {
                return null;
            }
            if (handler == cachedDataHandler && cachedDataSource != null) {
                return cachedDataSource;
            }
            Field field = findField(handler.getClass(), "dataSource");
            if (field == null) {
                return null;
            }
            field.setAccessible(true);
            Object value = field.get(handler);
            if (!(value instanceof DataSource dataSource)) {
                return null;
            }
            cachedDataHandler = handler;
            cachedDataSource = dataSource;
            return dataSource;
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> cursor = type;
        while (cursor != null && cursor != Object.class) {
            try {
                return cursor.getDeclaredField(name);
            } catch (NoSuchFieldException ex) {
                cursor = cursor.getSuperclass();
            }
        }
        return null;
    }

    DbPort dbPort() {
        return new ReflectDbPort();
    }

    final class ReflectDbPort implements DbPort {
        @Override
        public Optional<DbRow> selectByLocationId(int locationId) throws Exception {
            DataSource ds = dataSource();
            if (ds == null) {
                throw new IllegalStateException("AxMinions dataSource unavailable");
            }
            // axminions_minions.type_id is the numeric FK into axminions_types (5 = lumber etc.);
            // callers compare DbRow.typeId() against AxMinions type names ("lumber"), so resolve
            // the name via the types table (found in B-302 isolation verification: selecting the
            // raw TINYINT made every pre-charge probe fail with "db type mismatch").
            String sql =
                    "SELECT m.id, m.level, m.actions, m.owner_id, t.name AS type_id, m.location_id "
                            + "FROM axminions_minions m JOIN axminions_types t ON t.id = m.type_id "
                            + "WHERE m.location_id = ?";
            try (Connection conn = ds.getConnection();
                    PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setQueryTimeout(JDBC_TIMEOUT_SECONDS);
                stmt.setInt(1, locationId);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(
                            new DbRow(
                                    rs.getInt("id"),
                                    rs.getInt("level"),
                                    rs.getLong("actions"),
                                    readString(rs, "owner_id"),
                                    readString(rs, "type_id"),
                                    rs.getInt("location_id")));
                }
            }
        }

        @Override
        public int casLevel(int id, int locationId, int fromLevel, int toLevel) throws Exception {
            DataSource ds = dataSource();
            if (ds == null) {
                throw new IllegalStateException("AxMinions dataSource unavailable");
            }
            String sql = "UPDATE axminions_minions SET level = ? WHERE id = ? AND location_id = ? AND level = ?";
            try (Connection conn = ds.getConnection();
                    PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setQueryTimeout(JDBC_TIMEOUT_SECONDS);
                stmt.setInt(1, toLevel);
                stmt.setInt(2, id);
                stmt.setInt(3, locationId);
                stmt.setInt(4, fromLevel);
                return stmt.executeUpdate();
            }
        }

        private String readString(ResultSet rs, String column) throws SQLException {
            Object value = rs.getObject(column);
            return value == null ? null : value.toString();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Live minion access (main thread callers only for mutation-adjacent reads)
    // ---------------------------------------------------------------------------------------------

    List<LiveRef> liveRefs() {
        ArrayList<LiveRef> out = new ArrayList<>();
        try {
            AxMinionsAPI api = AxMinionsAPI.getINSTANCE();
            List<Minion> minions = api == null ? null : api.getMinions();
            if (minions == null) {
                return out;
            }
            for (Minion minion : minions) {
                if (minion == null) {
                    continue;
                }
                try {
                    Location loc = minion.getLocation();
                    if (loc == null || loc.getWorld() == null) {
                        continue;
                    }
                    String typeId = minion.getType() == null ? null : minion.getType().getName();
                    out.add(
                            new LiveRef(
                                    PlacementGenerations.locKey(
                                            loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()),
                                    minion.getLocationId(),
                                    minion.getOwnerUUID(),
                                    typeId,
                                    minion.getLevel(),
                                    minion.getActionAmount()));
                } catch (RuntimeException ex) {
                    // Skip a half-torn-down live object; the next poll reconciles.
                }
            }
        } catch (Throwable ex) {
            logger.log(Level.FINE, "AxMinions live minion snapshot failed", ex);
        }
        return out;
    }

    Minion findLiveMinionByLocationId(int locationId) {
        try {
            AxMinionsAPI api = AxMinionsAPI.getINSTANCE();
            List<Minion> minions = api == null ? null : api.getMinions();
            if (minions == null) {
                return null;
            }
            for (Minion minion : minions) {
                if (minion != null && minion.getLocationId() == locationId) {
                    return minion;
                }
            }
        } catch (Throwable ex) {
            return null;
        }
        return null;
    }

    /** Reflectively aligns the in-memory {@code level} field after a verified DB read-back. Never calls setLevel. */
    boolean reflectLevel(Object minionImpl, int level) {
        if (minionImpl == null) {
            return false;
        }
        try {
            Field field = findField(minionImpl.getClass(), "level");
            if (field == null || field.getType() != int.class) {
                return false;
            }
            field.setAccessible(true);
            field.setInt(minionImpl, level);
            return field.getInt(minionImpl) == level;
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "AxMinions reflective level alignment failed", ex);
            return false;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Removal detection via getMinions() diff (caller confirms DB-row absence off-main, then bumps)
    // ---------------------------------------------------------------------------------------------

    record RemovedRef(String locKey, int previousLocationId) {}

    /** Reverses a removal detection (DB row still present): the next poll re-evaluates instead of bumping now. */
    void restoreKnown(String locKey, int locationId) {
        synchronized (knownLock) {
            knownLocationIds.putIfAbsent(locKey, locationId);
        }
    }

    List<RemovedRef> detectRemovals(Collection<LiveRef> currentLive) {
        Map<String, Integer> current = new HashMap<>();
        for (LiveRef ref : currentLive) {
            current.put(ref.locKey(), ref.locationId());
        }
        ArrayList<RemovedRef> removed = new ArrayList<>();
        synchronized (knownLock) {
            for (Map.Entry<String, Integer> known : new ArrayList<>(knownLocationIds.entrySet())) {
                Integer now = current.get(known.getKey());
                if (now == null) {
                    removed.add(new RemovedRef(known.getKey(), known.getValue()));
                    knownLocationIds.remove(known.getKey());
                } else if (now.intValue() != known.getValue()) {
                    removed.add(new RemovedRef(known.getKey(), known.getValue()));
                    knownLocationIds.put(known.getKey(), now);
                }
            }
            for (Map.Entry<String, Integer> entry : current.entrySet()) {
                knownLocationIds.putIfAbsent(entry.getKey(), entry.getValue());
            }
        }
        return removed;
    }

    // ---------------------------------------------------------------------------------------------
    // Type helpers for panel/probe callers (main thread)
    // ---------------------------------------------------------------------------------------------

    static String typeIdOf(Minion minion) {
        try {
            return minion == null || minion.getType() == null ? null : minion.getType().getName();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    String locKeyOf(Minion minion) {
        try {
            Location loc = minion.getLocation();
            if (loc == null || loc.getWorld() == null) {
                return null;
            }
            return PlacementGenerations.locKey(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
