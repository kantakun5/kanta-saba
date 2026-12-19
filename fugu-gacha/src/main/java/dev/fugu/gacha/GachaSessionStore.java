package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Durable pending gacha result for 3-reel GUI / resume (D-027).
 * Backed by {@code sessions.yml} so restart does not drop paid pulls.
 */
public final class GachaSessionStore {
    public record Session(
            UUID playerId,
            String ticketRarity,
            int level,
            boolean upside,
            boolean pityForced,
            String materialName,
            String enchantLabel,
            String enchantKey,
            ItemStack prize,
            long createdAtMs,
            boolean revealed,
            boolean rerollUsed,
            boolean freeSpin,
            String sessionId,
            String origin,
            long version,
            boolean legacyLocked) {

        /** Legacy 13-arg constructor: CLASSIC origin, version 0 (YAML-loaded rows override origin). */
        public Session(
                UUID playerId, String ticketRarity, int level, boolean upside, boolean pityForced,
                String materialName, String enchantLabel, String enchantKey, ItemStack prize,
                long createdAtMs, boolean revealed, boolean rerollUsed, boolean freeSpin) {
            this(
                    playerId, ticketRarity, level, upside, pityForced, materialName, enchantLabel,
                    enchantKey, prize, createdAtMs, revealed, rerollUsed, freeSpin,
                    "legacy:" + createdAtMs, "CLASSIC", 0L, false);
        }

        public Session {
            sessionId =
                    sessionId == null || sessionId.isBlank()
                            ? "legacy:" + createdAtMs
                            : sessionId;
            origin = origin == null || origin.isBlank() ? "CLASSIC" : origin.trim().toUpperCase(java.util.Locale.ROOT);
            version = Math.max(0L, version);
        }

        public Session withRevealed(boolean value) {
            return new Session(
                    playerId, ticketRarity, level, upside, pityForced, materialName, enchantLabel,
                    enchantKey, prize, createdAtMs, value, rerollUsed, freeSpin, sessionId, origin,
                    version, legacyLocked);
        }

        public Session withRerollUsed(boolean value) {
            return new Session(
                    playerId, ticketRarity, level, upside, pityForced, materialName, enchantLabel,
                    enchantKey, prize, createdAtMs, revealed, value, freeSpin, sessionId, origin,
                    version, legacyLocked);
        }

        public Session withResult(
                int newLevel, boolean newUpside, String newMaterial, String newEnchantLabel,
                String newEnchantKey, ItemStack newPrize, boolean markRerollUsed) {
            return new Session(
                    playerId, ticketRarity, newLevel, newUpside, pityForced, newMaterial,
                    newEnchantLabel, newEnchantKey, newPrize, createdAtMs, false,
                    markRerollUsed || rerollUsed, freeSpin, sessionId, origin, version + 1L,
                    legacyLocked);
        }

        public Session withSessionMeta(String newSessionId, String newOrigin, long newVersion,
                boolean newLegacyLocked) {
            return new Session(
                    playerId, ticketRarity, level, upside, pityForced, materialName, enchantLabel,
                    enchantKey, prize, createdAtMs, revealed, rerollUsed, freeSpin,
                    newSessionId == null || newSessionId.isBlank() ? sessionId : newSessionId,
                    newOrigin == null || newOrigin.isBlank() ? origin : newOrigin, newVersion,
                    newLegacyLocked);
        }
    }

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final Function<Session, ItemStack> prizeRebuilder;
    private final ConcurrentHashMap<UUID, Session> byPlayer = new ConcurrentHashMap<>();
    /**
     * B-279 A-5 (EC72) / Fix-5: players whose ledger session row exists but cannot be rebuilt
     * ({@code fromRow} returned null). Their rows must never be silently overwritten by a new
     * draw, and they are never auto-deleted: the original row and rights are preserved (the
     * admin command also refuses deletion; recovery is an offline, separately approved procedure).
     */
    private final Set<UUID> corruptSessionPlayers = ConcurrentHashMap.newKeySet();
    private volatile GachaLedgerDb ledger;

    public GachaSessionStore(File dataFolder, Logger logger) {
        this(dataFolder, logger, GachaSessionStore::defaultRebuildPrize);
    }

    GachaSessionStore(File dataFolder, Logger logger, Function<Session, ItemStack> prizeRebuilder) {
        this.file = new File(Objects.requireNonNull(dataFolder), "sessions.yml");
        this.logger = Objects.requireNonNull(logger);
        this.prizeRebuilder = Objects.requireNonNull(prizeRebuilder);
        this.yaml = YamlConfiguration.loadConfiguration(file);
        loadAll();
    }

    /** B-248: ledger becomes the session authority; reload all rows from gacha_sessions. */
    public void bindLedger(GachaLedgerDb ledgerDb) {
        this.ledger = ledgerDb;
        if (ledgerDb != null && ledgerDb.isOpen() && !ledgerDb.isFailClosed()) {
            reloadFromLedger();
        }
    }

    /**
     * B-279 A-5 / Fix-5: re-reads all ledger session rows, rebuilding both the live session map
     * and the corrupt-session set from scratch. Returns the corrupt count. No row is ever
     * deleted or overwritten here — corrupt originals are preserved as-is.
     */
    public int refreshCorruptSessions() {
        if (ledger == null || !ledger.isOpen() || ledger.isFailClosed()) {
            return corruptSessionPlayers.size();
        }
        reloadFromLedger();
        return corruptSessionPlayers.size();
    }

    private void reloadFromLedger() {
        byPlayer.clear();
        corruptSessionPlayers.clear();
        for (GachaLedgerDb.SessionRow row : ledger.listSessions()) {
            Session session = fromRow(row);
            if (session != null) {
                byPlayer.put(session.playerId(), session);
            } else {
                UUID playerId = parsePlayerUuid(row.playerUuid());
                if (playerId != null) {
                    corruptSessionPlayers.add(playerId);
                }
            }
        }
        if (!corruptSessionPlayers.isEmpty()) {
            logger.warning(
                    "gacha ledger corrupt session(s) detected (fail-closed, original row preserved; no auto-delete): players="
                            + corruptSessionPlayers);
        }
    }

    private static UUID parsePlayerUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** B-279 A-5: true when the player's ledger session row could not be rebuilt. */
    public boolean isCorruptSession(UUID playerId) {
        return playerId != null && corruptSessionPlayers.contains(playerId);
    }

    /** B-279 A-5: snapshot of players with unrebuildable ledger session rows. */
    public Set<UUID> corruptSessionPlayers() {
        return Set.copyOf(corruptSessionPlayers);
    }

    /**
     * B-279 A-5 / Fix-5: forgets the corrupt marker in memory only (call only after {@link
     * #refreshCorruptSessions()} re-read the row as healthy, or after an approved offline
     * recovery). The ledger original is never deleted by this store.
     */
    public void clearCorruptSession(UUID playerId) {
        if (playerId != null) {
            corruptSessionPlayers.remove(playerId);
        }
    }

    public boolean ledgerBacked() {
        return ledger != null;
    }

    private void requireLedger() {
        if (ledger == null || !ledger.isOpen() || ledger.isFailClosed()) {
            throw new IllegalStateException("gacha ledger unavailable for sessions (fail-closed)");
        }
    }

    public void put(Session session) {
        Objects.requireNonNull(session, "session");
        // B-279 Fix-5 (A-5): internal guard — never overwrite a corrupt original (ledger row,
        // YAML section, or memory entry) on the normal save path. Healthy sessions are unaffected.
        if (isCorruptSession(session.playerId())) {
            logger.warning(
                    "gacha corrupt session put refused (original preserved) player="
                            + session.playerId());
            return;
        }
        if (ledger != null) {
            requireLedger();
            String existingPayment = null;
            String existingConsumption = null;
            String existingLastReroll = null;
            try {
                var existing = ledger.getSessionByPlayer(session.playerId().toString());
                if (existing.isPresent()) {
                    var row = existing.get();
                    existingPayment = row.paymentAttemptId();
                    existingConsumption = row.consumptionAttemptId();
                    existingLastReroll = row.lastRerollPaymentAttemptId();
                }
            } catch (RuntimeException ignored) {
                existingPayment = null;
                existingConsumption = null;
                existingLastReroll = null;
            }
            ledger.upsertSession(
                    toRow(session, existingPayment, existingConsumption, existingLastReroll));
            byPlayer.put(session.playerId(), session);
            // B-279 Fix-1 (A-03) / Fix-5: never auto-clear the corrupt marker on the normal save
            // path, and never auto-delete the original row. The marker is released only by
            // refreshCorruptSessions() re-reading the ledger as healthy.
            return;
        }
        byPlayer.put(session.playerId(), session);
        writeSection(session);
        save();
    }

    /** Memory-only put used after the caller already committed the row in its own TX. */
    public void putMemory(Session session) {
        Objects.requireNonNull(session, "session");
        byPlayer.put(session.playerId(), session);
        if (ledger == null) {
            writeSection(session);
            save();
        }
    }

    public GachaLedgerDb.SessionRow toRow(Session session, String paymentAttemptId,
            String consumptionAttemptId) {
        return toRow(session, paymentAttemptId, consumptionAttemptId, null);
    }

    public GachaLedgerDb.SessionRow toRow(Session session, String paymentAttemptId,
            String consumptionAttemptId, String lastRerollPaymentAttemptId) {
        byte[] bytes = null;
        if (session.prize() != null) {
            try {
                bytes = session.prize().serializeAsBytes();
            } catch (RuntimeException ignored) {
                bytes = null;
            }
        }
        long now = System.currentTimeMillis();
        // B-279 D-4 (EC393/EC395): record the live pool version and the canonical enchant key.
        String canonicalEnchantKey = GachaPrizePool.normalizeEnchantKey(session.enchantKey());
        return new GachaLedgerDb.SessionRow(
                session.playerId().toString(), session.sessionId(), session.version(),
                session.origin(), session.legacyLocked(), 0L, paymentAttemptId,
                lastRerollPaymentAttemptId,
                consumptionAttemptId, session.pityForced(), session.revealed(),
                session.rerollUsed(), session.freeSpin(), session.freeSpin() ? "GRANTED" : null,
                null, 0L, bytes, session.ticketRarity(), session.level(), session.upside(),
                session.materialName(), session.enchantLabel(),
                canonicalEnchantKey != null ? canonicalEnchantKey : session.enchantKey(),
                session.createdAtMs(), now, GachaPrizePool.POOL_VERSION);
    }

    public Session fromRow(GachaLedgerDb.SessionRow row) {
        UUID playerId;
        try {
            playerId = UUID.fromString(row.playerUuid());
        } catch (RuntimeException ex) {
            return null;
        }
        ItemStack prize = null;
        if (row.prizeBytes() != null && row.prizeBytes().length > 0) {
            try {
                prize = ItemStack.deserializeBytes(row.prizeBytes());
            } catch (RuntimeException ignored) {
                prize = null;
            }
        }
        Session draft =
                new Session(
                        playerId, row.ticketRarity(), Math.max(1, row.level()), row.upside(),
                        row.pityForced(), row.materialName(), row.enchantLabel(), row.enchantKey(),
                        prize, row.createdAtMs(), row.revealed(), row.rerollUsed(), row.freeSpin(),
                        row.sessionId(), row.origin(), row.version(), row.legacyLocked());
        if (prize == null) {
            // B-279 D-4 (EC393): column-only rebuild is allowed only when the row was recorded
            // with the current pool version. A mismatch (incl. legacy version 0) is treated as
            // unrebuildable: null here feeds the A-5 corrupt-session freeze.
            if (row.prizePoolVersion() != GachaPrizePool.POOL_VERSION) {
                logger.warning(
                        "ledger session pool version mismatch (cannot rebuild) player=" + playerId
                                + " rowVersion=" + row.prizePoolVersion()
                                + " current=" + GachaPrizePool.POOL_VERSION);
                return null;
            }
            ItemStack rebuilt = prizeRebuilder.apply(draft);
            if (rebuilt == null || GachaFishingOdds.isAir(rebuilt.getType())) {
                logger.warning("ledger session could not rebuild prize for " + playerId);
                return null;
            }
            return new Session(
                    playerId, row.ticketRarity(), Math.max(1, row.level()), row.upside(),
                    row.pityForced(), row.materialName(), row.enchantLabel(), row.enchantKey(),
                    rebuilt, row.createdAtMs(), row.revealed(), row.rerollUsed(), row.freeSpin(),
                    row.sessionId(), row.origin(), row.version(), row.legacyLocked());
        }
        return draft;
    }

    public Session get(UUID playerId) {
        return byPlayer.get(playerId);
    }

    /**
     * Removes the session definitively (memory + ledger row / YAML section) for healthy,
     * completed sessions only. B-279 Fix-1 (A-03) / Fix-5: this does <em>not</em> release the
     * corrupt-session marker and must never be used to delete a corrupt original — corrupt rows
     * are preserved (no auto-delete). Marker release stays an explicit step via {@link
     * #refreshCorruptSessions()} re-reading the ledger as healthy.
     */
    public Session take(UUID playerId) {
        // B-279 Fix-5 (A-5): internal guard — a corrupt original is never deleted here (memory,
        // ledger row, and YAML section all stay intact) and {@code null} is returned instead.
        if (isCorruptSession(playerId)) {
            logger.warning(
                    "gacha corrupt session take refused (original preserved) player=" + playerId);
            return null;
        }
        Session removed = byPlayer.remove(playerId);
        if (ledger != null) {
            requireLedger();
            ledger.deleteSession(playerId.toString());
            return removed;
        }
        if (removed != null) {
            yaml.set(playerId.toString(), null);
            save();
        }
        return removed;
    }

    public void removeMemory(UUID playerId) {
        byPlayer.remove(playerId);
    }

    public void markRevealed(UUID playerId) {
        Session s = byPlayer.get(playerId);
        if (s == null || s.revealed()) {
            return;
        }
        put(s.withRevealed(true));
    }

    public Set<UUID> playerIds() {
        return Set.copyOf(byPlayer.keySet());
    }

    public int size() {
        return byPlayer.size();
    }

    public void save() {
        if (ledger != null) {
            return; // ledger rows are written synchronously by put/take
        }
        if (file.getParentFile() != null
                && new File(file.getParentFile(), "gacha-ledger.db").isFile()) {
            return; // migrated to ledger gacha_sessions; do not recreate legacy YAML
        }
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "sessions.yml save failed", ex);
        }
    }

    private void loadAll() {
        byPlayer.clear();
        for (String key : yaml.getKeys(false)) {
            UUID playerId;
            try {
                playerId = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                logger.warning("sessions.yml skip bad uuid key=" + key);
                continue;
            }
            ConfigurationSection section = yaml.getConfigurationSection(key);
            if (section == null) {
                continue;
            }
            Session session = readSection(playerId, section);
            if (session != null) {
                byPlayer.put(playerId, session);
            }
        }
        if (!byPlayer.isEmpty()) {
            logger.info("loaded " + byPlayer.size() + " durable gacha session(s)");
        }
    }

    private void writeSection(Session session) {
        String path = session.playerId().toString();
        yaml.set(path + ".ticketRarity", session.ticketRarity());
        yaml.set(path + ".level", session.level());
        yaml.set(path + ".upside", session.upside());
        yaml.set(path + ".pityForced", session.pityForced());
        yaml.set(path + ".materialName", session.materialName());
        yaml.set(path + ".enchantLabel", session.enchantLabel());
        yaml.set(path + ".enchantKey", session.enchantKey());
        yaml.set(path + ".createdAtMs", session.createdAtMs());
        yaml.set(path + ".revealed", session.revealed());
        yaml.set(path + ".rerollUsed", session.rerollUsed());
        yaml.set(path + ".freeSpin", session.freeSpin());
        if (session.prize() != null) {
            yaml.set(path + ".prize", session.prize().clone());
        } else {
            yaml.set(path + ".prize", null);
        }
    }

    private Session readSection(UUID playerId, ConfigurationSection section) {
        String ticketRarity = section.getString("ticketRarity");
        String materialName = section.getString("materialName");
        if (ticketRarity == null || materialName == null) {
            logger.warning("sessions.yml incomplete for " + playerId);
            return null;
        }
        String enchantLabel = section.getString("enchantLabel", "");
        String enchantKey = section.getString("enchantKey", enchantLabel);
        int level = Math.max(1, section.getInt("level", 1));
        boolean upside = section.getBoolean("upside", false);
        boolean pityForced = section.getBoolean("pityForced", false);
        long createdAtMs = section.getLong("createdAtMs", System.currentTimeMillis());
        boolean revealed = section.getBoolean("revealed", false);
        boolean rerollUsed = section.getBoolean("rerollUsed", false);
        boolean freeSpin = section.getBoolean("freeSpin", false);

        ItemStack prize = null;
        Object rawPrize = section.get("prize");
        if (rawPrize instanceof ItemStack stack && !stack.getType().isAir()) {
            prize = stack.clone();
            ensureGachaPrizeTag(prize);
        }

        Session draft =
                new Session(
                        playerId,
                        ticketRarity,
                        level,
                        upside,
                        pityForced,
                        materialName,
                        enchantLabel,
                        enchantKey,
                        prize,
                        createdAtMs,
                        revealed,
                        rerollUsed,
                        freeSpin,
                        "legacy:" + createdAtMs,
                        "LEGACY_CLASSIC",
                        0L,
                        true);
        if (prize == null) {
            ItemStack rebuilt = prizeRebuilder.apply(draft);
            if (rebuilt == null || rebuilt.getType().isAir()) {
                logger.warning("sessions.yml could not rebuild prize for " + playerId);
                return null;
            }
            return new Session(
                    playerId,
                    ticketRarity,
                    level,
                    upside,
                    pityForced,
                    materialName,
                    enchantLabel,
                    enchantKey,
                    rebuilt,
                    createdAtMs,
                    revealed,
                    rerollUsed,
                    freeSpin,
                    "legacy:" + createdAtMs,
                    "LEGACY_CLASSIC",
                    0L,
                    true);
        }
        return draft;
    }

    static boolean ensureGachaPrizeTag(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || GachaPrizePool.GACHA_PRIZE_KEY == null) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (!ensureGachaPrizeTag(meta.getPersistentDataContainer())) {
            return false;
        }
        stack.setItemMeta(meta);
        return true;
    }

    static boolean ensureGachaPrizeTag(PersistentDataContainer pdc) {
        if (pdc == null || GachaPrizePool.GACHA_PRIZE_KEY == null) {
            return false;
        }
        if (pdc.has(GachaPrizePool.GACHA_PRIZE_KEY)) {
            return false;
        }
        pdc.set(GachaPrizePool.GACHA_PRIZE_KEY, PersistentDataType.BYTE, (byte) 1);
        return true;
    }

    static ItemStack defaultRebuildPrize(Session session) {
        if (session == null) {
            return null;
        }
        Material material = resolveMaterialName(session.materialName());
        if (material == null) {
            return null;
        }
        Enchantment enchant =
                resolveEnchantByKeyOrLabel(
                        session.enchantKey(), session.enchantLabel(), GachaSessionStore::resolveEnchant);
        if (enchant == null) {
            return null;
        }
        return GachaPrizePool.createDefault()
                .buildPrize(material, enchant, session.level())
                .stack();
    }

    /**
     * B-279 Fix-1 (A-09): shared exact material-name resolution for the rebuild and reroll paths.
     * Null, blank, unknown, and air names resolve to null; matching is trim-then-uppercase. Enum
     * based only (no Registry dependency), so a bad legacy row degrades to "unrebuildable"
     * instead of throwing out of {@code reloadFromLedger}.
     */
    static Material resolveMaterialName(String rawMaterialName) {
        if (rawMaterialName == null) {
            return null;
        }
        try {
            Material material = Material.valueOf(rawMaterialName.trim().toUpperCase(Locale.ROOT));
            return GachaFishingOdds.isAir(material) ? null : material;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * B-279 Fix-1 (A-04): resolves the canonical enchant key first; the label is consulted only
     * when the stored key is blank (legacy rows). A non-blank key that does not resolve yields
     * null — it is never reinterpreted under another (e.g. {@code minecraft:}) namespace, per
     * design §3.3 D-4 ("完全一致のみ・解決不能は失敗"). Generic over the resolver result so the
     * decision rule stays unit-testable without a live enchantment registry.
     */
    static <T> T resolveEnchantByKeyOrLabel(
            String enchantKey, String enchantLabel, Function<String, T> resolver) {
        T byKey = resolver.apply(enchantKey);
        if (byKey != null) {
            return byKey;
        }
        if (enchantKey != null && !enchantKey.isBlank()) {
            return null;
        }
        return resolver.apply(enchantLabel);
    }

    /**
     * B-279 D-4 (EC395): exact canonical-key lookup only. Bare legacy keys resolve solely as
     * {@code minecraft:<key>}; the old tail-match fallback across namespaces is removed.
     */
    private static Enchantment resolveEnchant(String raw) {
        String canonical = GachaPrizePool.normalizeEnchantKey(raw);
        if (canonical == null) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(canonical);
        return key == null ? null : Registry.ENCHANTMENT.get(key);
    }
}
