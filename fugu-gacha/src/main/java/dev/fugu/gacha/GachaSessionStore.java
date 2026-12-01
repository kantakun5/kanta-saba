package dev.fugu.gacha;

import java.io.File;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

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
            String deliveryToken) {
        public Session(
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
                boolean freeSpin) {
            this(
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
                    UUID.randomUUID().toString());
        }

        public Session {
            deliveryToken =
                    deliveryToken == null || deliveryToken.isBlank()
                            ? UUID.randomUUID().toString()
                            : deliveryToken;
        }

        public Session withRevealed(boolean value) {
            return new Session(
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
                    value,
                    rerollUsed,
                    freeSpin,
                    deliveryToken);
        }

        public Session withRerollUsed(boolean value) {
            return new Session(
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
                    value,
                    freeSpin,
                    deliveryToken);
        }

        public Session withResult(
                int newLevel,
                boolean newUpside,
                String newMaterial,
                String newEnchantLabel,
                String newEnchantKey,
                ItemStack newPrize,
                boolean markRerollUsed) {
            return new Session(
                    playerId,
                    ticketRarity,
                    newLevel,
                    newUpside,
                    pityForced,
                    newMaterial,
                    newEnchantLabel,
                    newEnchantKey,
                    newPrize,
                    createdAtMs,
                    false,
                    markRerollUsed || rerollUsed,
                    freeSpin,
                    UUID.randomUUID().toString());
        }
    }

    enum ClaimStatus {
        NONE,
        DELIVERED,
        ENQUEUED_PENDING,
        ALREADY_DELIVERED_CLEANED,
        SAVE_FAILED
    }

    record ClaimResult(ClaimStatus status, Session session) {
        static ClaimResult none() {
            return new ClaimResult(ClaimStatus.NONE, null);
        }
    }

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final Function<Session, ItemStack> prizeRebuilder;
    private final GachaPendingStore.ItemCodec itemCodec;
    private final BooleanSupplier saveHook;
    private final ConcurrentHashMap<UUID, Session> byPlayer = new ConcurrentHashMap<>();

    public GachaSessionStore(File dataFolder, Logger logger) {
        this(dataFolder, logger, GachaSessionStore::defaultRebuildPrize);
    }

    GachaSessionStore(File dataFolder, Logger logger, Function<Session, ItemStack> prizeRebuilder) {
        this(dataFolder, logger, prizeRebuilder, GachaPendingStore.ItemCodec.BUKKIT, null);
    }

    GachaSessionStore(
            File dataFolder,
            Logger logger,
            Function<Session, ItemStack> prizeRebuilder,
            BooleanSupplier saveHook) {
        this(dataFolder, logger, prizeRebuilder, GachaPendingStore.ItemCodec.BUKKIT, saveHook);
    }

    GachaSessionStore(
            File dataFolder,
            Logger logger,
            Function<Session, ItemStack> prizeRebuilder,
            GachaPendingStore.ItemCodec itemCodec,
            BooleanSupplier saveHook) {
        this.file = new File(Objects.requireNonNull(dataFolder), "sessions.yml");
        this.logger = Objects.requireNonNull(logger);
        this.prizeRebuilder = Objects.requireNonNull(prizeRebuilder);
        this.itemCodec = Objects.requireNonNull(itemCodec);
        this.saveHook = saveHook;
        this.yaml = YamlConfiguration.loadConfiguration(file);
        loadAll();
    }

    public synchronized boolean put(Session session) {
        Objects.requireNonNull(session, "session");
        Session prev = byPlayer.get(session.playerId());
        writeSection(session);
        if (!saveAtomic()) {
            if (prev != null) {
                writeSection(prev);
            } else {
                yaml.set(session.playerId().toString(), null);
            }
            return false;
        }
        byPlayer.put(session.playerId(), session);
        return true;
    }

    public Session get(UUID playerId) {
        return byPlayer.get(playerId);
    }

    public synchronized Session take(UUID playerId) {
        Session existing = byPlayer.get(playerId);
        if (existing == null) {
            return null;
        }
        yaml.set(playerId.toString(), null);
        if (!saveAtomic()) {
            writeSection(existing);
            return null;
        }
        return byPlayer.remove(playerId);
    }

    /**
     * Crash-atomic session completion (P-010): keeps session in YAML until the prize is either
     * flushed via {@code player.saveData()} with its PDC delivery token or durably enqueued to
     * {@link GachaPendingStore}.
     */
    synchronized ClaimResult deliverAndTake(Player player, GachaPendingStore pendingStore) {
        if (player == null) {
            return ClaimResult.none();
        }
        UUID playerId = player.getUniqueId();
        Session session = byPlayer.get(playerId);
        if (session == null || session.prize() == null || session.prize().getType().isAir()) {
            return ClaimResult.none();
        }
        GachaDeliveryMarker.DeliveryOutcome outcome =
                GachaDeliveryMarker.deliverOnceCrashAtomic(
                        player,
                        session.deliveryToken(),
                        session.prize(),
                        () -> take(playerId) != null,
                        logger);
        return switch (outcome) {
            case DELIVERED -> new ClaimResult(ClaimStatus.DELIVERED, session);
            case ALREADY_DELIVERED_CLEANED ->
                    new ClaimResult(ClaimStatus.ALREADY_DELIVERED_CLEANED, session);
            case SAVE_DATA_FAILED, YAML_CLEANUP_FAILED ->
                    new ClaimResult(ClaimStatus.SAVE_FAILED, session);
            case NO_FIT -> {
                if (pendingStore == null
                        || !pendingStore.enqueue(playerId, session.deliveryToken(), session.prize())) {
                    yield new ClaimResult(ClaimStatus.SAVE_FAILED, session);
                }
                if (take(playerId) == null) {
                    yield new ClaimResult(ClaimStatus.SAVE_FAILED, session);
                }
                yield new ClaimResult(ClaimStatus.ENQUEUED_PENDING, session);
            }
        };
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
        saveAtomic();
    }

    public synchronized boolean saveAtomic() {
        if (saveHook != null && !saveHook.getAsBoolean()) {
            return false;
        }
        return GachaAtomicYaml.save(file, yaml, logger, "sessions.yml");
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
        yaml.set(path + ".deliveryToken", session.deliveryToken());
        if (session.prize() != null) {
            ConfigurationSection sec = yaml.getConfigurationSection(path);
            if (sec == null) {
                sec = yaml.createSection(path);
            }
            itemCodec.write(sec, "prize", session.prize());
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
        String deliveryToken = section.getString("deliveryToken");
        if (deliveryToken == null || deliveryToken.isBlank()) {
            deliveryToken = "legacy-session-" + playerId + "-" + createdAtMs;
        }

        ItemStack prize = itemCodec.read(section, "prize");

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
                        deliveryToken);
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
                    deliveryToken);
        }
        return draft;
    }

    static ItemStack defaultRebuildPrize(Session session) {
        Material material;
        try {
            material = Material.valueOf(session.materialName());
        } catch (IllegalArgumentException ex) {
            return null;
        }
        Enchantment enchant = resolveEnchant(session.enchantKey());
        if (enchant == null) {
            enchant = resolveEnchant(session.enchantLabel());
        }
        if (enchant == null) {
            return null;
        }
        return GachaPrizePool.createDefault()
                .buildPrize(material, enchant, session.level())
                .stack();
    }

    private static Enchantment resolveEnchant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        NamespacedKey key = NamespacedKey.fromString(trimmed.contains(":") ? trimmed : "minecraft:" + trimmed);
        if (key != null) {
            Enchantment byKey = Registry.ENCHANTMENT.get(key);
            if (byKey != null) {
                return byKey;
            }
        }
        for (Enchantment enchantment : Registry.ENCHANTMENT) {
            if (enchantment.getKey().getKey().equalsIgnoreCase(trimmed)
                    || enchantment.getKey().asString().equalsIgnoreCase(trimmed)) {
                return enchantment;
            }
        }
        return null;
    }
}
