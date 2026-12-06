package dev.fugu.playerux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.java.JavaPlugin;

/** Durable atomic YAML store ({@code plugins/FuguPlayerUx/pets.yml}) for pets, Soul Sanctuary, and UI prefs. */
public final class PetRegistryStore {
    private record OwnerPrefs(boolean hudEnabled, boolean classicPreferred) {
        static final OwnerPrefs DEFAULT = new OwnerPrefs(true, false);
    }

    private final JavaPlugin plugin;
    private final Path storePath;
    private final Logger logger;
    private final Object writeLock = new Object();
    private final AtomicLong saveSeq = new AtomicLong(0L);
    private final long[] lastWrittenSeq = {0L};
    private final ConcurrentHashMap<UUID, PetRecord> byPetId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, OwnerPrefs> ownerPrefs = new ConcurrentHashMap<>();

    public PetRegistryStore(JavaPlugin plugin) {
        this(plugin, plugin.getDataFolder().toPath().resolve("pets.yml"), plugin.getLogger());
    }

    public PetRegistryStore(Path storePath) {
        this(null, storePath, Logger.getLogger(PetRegistryStore.class.getName()));
    }

    private PetRegistryStore(JavaPlugin plugin, Path storePath, Logger logger) {
        this.plugin = plugin;
        this.storePath = storePath;
        this.logger = logger;
        load();
    }

    public PetRecord getPet(UUID petId) {
        if (petId == null) {
            return null;
        }
        return byPetId.get(petId);
    }

    public List<PetRecord> petsOf(UUID ownerId) {
        if (ownerId == null) {
            return List.of();
        }
        List<PetRecord> out = new ArrayList<>();
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId())) {
                out.add(record);
            }
        }
        out.sort(
                Comparator.comparing(PetRecord::inSoul)
                        .thenComparingLong(PetRecord::createdAtMs)
                        .thenComparing(r -> r.petId().toString()));
        return out;
    }

    public int totalCount(UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId())) {
                count++;
            }
        }
        return count;
    }

    public int aliveCount(UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId()) && !record.inSoul() && !record.archived()) {
                count++;
            }
        }
        return count;
    }

    /** Count of non-archived registered pets (counts against {@code max-pets-per-player}). */
    public int activeRegisteredCount(UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId()) && !record.archived()) {
                count++;
            }
        }
        return count;
    }

    /** Count of archived (hidden from list) pets. */
    public int archivedCount(UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId()) && record.archived()) {
                count++;
            }
        }
        return count;
    }

    public void putPet(PetRecord record) {
        if (record == null) {
            return;
        }
        byPetId.put(record.petId(), record);
    }

    public PetRecord removePet(UUID petId) {
        if (petId == null) {
            return null;
        }
        return byPetId.remove(petId);
    }

    public PetRecord replacePetId(UUID oldPetId, UUID newPetId) {
        if (oldPetId == null || newPetId == null) {
            return null;
        }
        if (oldPetId.equals(newPetId)) {
            return byPetId.get(oldPetId);
        }
        PetRecord existing = byPetId.remove(oldPetId);
        if (existing == null) {
            return null;
        }
        existing.setPetId(newPetId);
        byPetId.put(newPetId, existing);
        return existing;
    }

    public boolean isHudEnabled(UUID ownerId) {
        if (ownerId == null) {
            return true;
        }
        return ownerPrefs.getOrDefault(ownerId, OwnerPrefs.DEFAULT).hudEnabled();
    }

    public boolean setHudEnabled(UUID ownerId, boolean enabled) {
        if (ownerId == null) {
            return true;
        }
        OwnerPrefs next = ownerPrefs.compute(ownerId, (id, cur) -> {
            OwnerPrefs base = cur == null ? OwnerPrefs.DEFAULT : cur;
            return new OwnerPrefs(enabled, base.classicPreferred());
        });
        saveAsync();
        return next.hudEnabled();
    }

    public boolean isClassicPreferred(UUID ownerId) {
        if (ownerId == null) {
            return false;
        }
        return ownerPrefs.getOrDefault(ownerId, OwnerPrefs.DEFAULT).classicPreferred();
    }

    public void setClassicPreferred(UUID ownerId, boolean classicPreferred) {
        if (ownerId == null) {
            return;
        }
        ownerPrefs.compute(ownerId, (id, cur) -> {
            OwnerPrefs base = cur == null ? OwnerPrefs.DEFAULT : cur;
            return new OwnerPrefs(base.hudEnabled(), classicPreferred);
        });
        saveAsync();
    }

    public void saveAsync() {
        long seq = saveSeq.incrementAndGet();
        Snapshot snapshot = snapshot();
        if (plugin != null) {
            PluginTasks.runAsync(plugin, () -> writeSnapshot(seq, snapshot));
        } else {
            writeSnapshot(seq, snapshot);
        }
    }

    public void saveSync() {
        long seq = saveSeq.incrementAndGet();
        writeSnapshot(seq, snapshot());
    }

    private Snapshot snapshot() {
        List<PetRecord> pets = new ArrayList<>(byPetId.size());
        for (PetRecord record : byPetId.values()) {
            pets.add(record.copy());
        }
        Map<UUID, OwnerPrefs> prefs = new LinkedHashMap<>(ownerPrefs);
        return new Snapshot(List.copyOf(pets), Map.copyOf(prefs));
    }

    private void writeSnapshot(long seq, Snapshot snapshot) {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, OwnerPrefs> entry : snapshot.prefs().entrySet()) {
            String base = "owners." + entry.getKey();
            yaml.set(base + ".hud-enabled", entry.getValue().hudEnabled());
            yaml.set(base + ".classic-preferred", entry.getValue().classicPreferred());
        }
        for (PetRecord pet : snapshot.pets()) {
            String base = "pets." + pet.petId();
            yaml.set(base + ".owner", pet.ownerId().toString());
            yaml.set(base + ".species", pet.species().name());
            yaml.set(base + ".name", pet.name());
            yaml.set(base + ".bond-level", pet.bondLevel());
            yaml.set(base + ".bond-xp", pet.bondXp());
            yaml.set(base + ".behavior", pet.behavior().name());
            yaml.set(base + ".in-soul", pet.inSoul());
            yaml.set(base + ".sitting", pet.sitting());
            yaml.set(base + ".backpack", pet.backpack());
            yaml.set(base + ".last-hp", pet.lastHp());
            yaml.set(base + ".last-max-hp", pet.lastMaxHp());
            yaml.set(base + ".last-world", pet.lastWorld());
            yaml.set(base + ".last-x", pet.lastX());
            yaml.set(base + ".last-y", pet.lastY());
            yaml.set(base + ".last-z", pet.lastZ());
            yaml.set(base + ".last-treat-at-ms", pet.lastTreatAtMs());
            yaml.set(base + ".died-at-ms", pet.diedAtMs());
            yaml.set(base + ".created-at-ms", pet.createdAtMs());
            for (Map.Entry<String, String> app : pet.appearance().entrySet()) {
                yaml.set(base + ".appearance." + app.getKey(), app.getValue());
            }
            yaml.set(base + ".soul-gear", new ArrayList<>(pet.soulGearBase64()));
            yaml.set(base + ".awakening-stars", pet.awakeningStars());
            yaml.set(base + ".personality", pet.personality().name());
            yaml.set(base + ".build-path", pet.buildPath().name());
            yaml.set(base + ".selected-nodes", new ArrayList<>(pet.selectedNodes()));
            yaml.set(base + ".owned-accessories", new ArrayList<>(pet.ownedAccessories()));
            yaml.set(base + ".equipped-accessories", new ArrayList<>(pet.equippedAccessories()));
            yaml.set(base + ".happy-until-ms", pet.happyUntilMs());
            yaml.set(base + ".last-petted-at-ms", pet.lastPettedAtMs());
            yaml.set(base + ".archived", pet.archived());
        }
        try {
            DeathEscrowStore.writeTextIfNewer(
                    storePath, seq, lastWrittenSeq, writeLock, yaml.saveToString());
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to save pets registry", ex);
        }
    }

    public void load() {
        byPetId.clear();
        ownerPrefs.clear();
        if (!Files.exists(storePath)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(storePath, StandardCharsets.UTF_8));
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException ex) {
            logger.log(Level.WARNING, "Corrupt pets.yml detected; backing up before continuing", ex);
            try {
                Path backup = storePath.resolveSibling("pets.yml.corrupt-" + System.currentTimeMillis());
                Files.copy(storePath, backup, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException backupEx) {
                logger.log(Level.WARNING, "Failed to back up corrupt pets.yml", backupEx);
            }
            return;
        }
        ConfigurationSection ownersSec = yaml.getConfigurationSection("owners");
        if (ownersSec != null) {
            for (String ownerStr : ownersSec.getKeys(false)) {
                try {
                    UUID ownerId = UUID.fromString(ownerStr);
                    ConfigurationSection sec = ownersSec.getConfigurationSection(ownerStr);
                    if (sec != null) {
                        ownerPrefs.put(
                                ownerId,
                                new OwnerPrefs(
                                        sec.getBoolean("hud-enabled", true),
                                        sec.getBoolean("classic-preferred", false)));
                    }
                } catch (RuntimeException ex) {
                    logger.log(Level.WARNING, "Skipping corrupt owner prefs " + ownerStr, ex);
                }
            }
        }
        ConfigurationSection petsSec = yaml.getConfigurationSection("pets");
        if (petsSec == null) {
            return;
        }
        for (String petIdStr : petsSec.getKeys(false)) {
            try {
                UUID petId = UUID.fromString(petIdStr);
                ConfigurationSection sec = petsSec.getConfigurationSection(petIdStr);
                if (sec == null) {
                    continue;
                }
                UUID ownerId = UUID.fromString(sec.getString("owner", ""));
                EntityType species =
                        EntityType.valueOf(sec.getString("species", "").trim().toUpperCase(Locale.ROOT));
                String name = sec.getString("name", PetSpecies.speciesDisplayName(species));
                int bondLevel = sec.getInt("bond-level", 1);
                int bondXp = sec.getInt("bond-xp", 0);
                PetBehaviorMode behavior = PetBehaviorMode.fromName(sec.getString("behavior", "DEFENSIVE"));
                boolean inSoul = sec.getBoolean("in-soul", false);
                boolean sitting = sec.getBoolean("sitting", false);
                boolean backpack = sec.getBoolean("backpack", false);
                double lastHp = sec.getDouble("last-hp", 20.0d);
                double lastMaxHp = sec.getDouble("last-max-hp", 20.0d);
                String lastWorld = sec.getString("last-world", "world");
                double lastX = sec.getDouble("last-x", 0.0d);
                double lastY = sec.getDouble("last-y", 64.0d);
                double lastZ = sec.getDouble("last-z", 0.0d);
                long lastTreatAtMs = sec.getLong("last-treat-at-ms", 0L);
                long diedAtMs = sec.getLong("died-at-ms", 0L);
                long createdAtMs = sec.getLong("created-at-ms", System.currentTimeMillis());
                Map<String, String> appearance = new LinkedHashMap<>();
                ConfigurationSection appSec = sec.getConfigurationSection("appearance");
                if (appSec != null) {
                    for (String k : appSec.getKeys(false)) {
                        String val = appSec.getString(k);
                        if (val != null && !val.isBlank()) {
                            appearance.put(k, val);
                        }
                    }
                }
                List<String> soulGear = sec.getStringList("soul-gear");
                int awakeningStars = sec.getInt("awakening-stars", 0);
                PetBuildCatalog.Personality personality =
                        PetBuildCatalog.Personality.fromNameOrNull(sec.getString("personality", ""));
                PetBuildCatalog.BuildPath buildPath =
                        PetBuildCatalog.BuildPath.fromName(sec.getString("build-path", "NONE"));
                List<String> selectedNodes = sec.getStringList("selected-nodes");
                List<String> ownedAccessories = sec.getStringList("owned-accessories");
                List<String> equippedAccessories = sec.getStringList("equipped-accessories");
                long happyUntilMs = sec.getLong("happy-until-ms", 0L);
                long lastPettedAtMs = sec.getLong("last-petted-at-ms", 0L);
                // Enforce invariant: soul sanctuary pets are never archived
                boolean archived = !inSoul && sec.getBoolean("archived", false);
                PetRecord record =
                        new PetRecord(
                                petId,
                                ownerId,
                                species,
                                name,
                                bondLevel,
                                bondXp,
                                behavior,
                                inSoul,
                                sitting,
                                backpack,
                                lastHp,
                                lastMaxHp,
                                lastWorld,
                                lastX,
                                lastY,
                                lastZ,
                                lastTreatAtMs,
                                diedAtMs,
                                createdAtMs,
                                appearance,
                                soulGear,
                                awakeningStars,
                                personality,
                                buildPath,
                                selectedNodes,
                                ownedAccessories,
                                equippedAccessories,
                                happyUntilMs,
                                lastPettedAtMs,
                                archived);
                byPetId.put(petId, record);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Skipping corrupt pet record " + petIdStr, ex);
            }
        }
    }

    private record Snapshot(List<PetRecord> pets, Map<UUID, OwnerPrefs> prefs) {}
}
