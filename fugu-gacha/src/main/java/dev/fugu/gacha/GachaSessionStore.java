package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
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
            boolean freeSpin) {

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
                    freeSpin);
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
                    freeSpin);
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
                    freeSpin);
        }
    }

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final Function<Session, ItemStack> prizeRebuilder;
    private final ConcurrentHashMap<UUID, Session> byPlayer = new ConcurrentHashMap<>();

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

    public void put(Session session) {
        Objects.requireNonNull(session, "session");
        byPlayer.put(session.playerId(), session);
        writeSection(session);
        save();
    }

    public Session get(UUID playerId) {
        return byPlayer.get(playerId);
    }

    public Session take(UUID playerId) {
        Session removed = byPlayer.remove(playerId);
        if (removed != null) {
            yaml.set(playerId.toString(), null);
            save();
        }
        return removed;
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
                        freeSpin);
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
                    freeSpin);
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
