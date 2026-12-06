package dev.fugu.playerux;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.DyeColor;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.TropicalFish;
import org.bukkit.entity.Wolf;
import org.bukkit.inventory.ItemStack;

/** Persistent state of a registered pet (live or preserved in Soul Sanctuary). */
public final class PetRecord {
    private static final Logger LOGGER = Logger.getLogger(PetRecord.class.getName());
    public static final int GEAR_SLOTS = 4;

    private UUID petId;
    private final UUID ownerId;
    private final EntityType species;
    private String name;
    private int bondLevel;
    private int bondXp;
    private PetBehaviorMode behavior;
    private boolean inSoul;
    private boolean sitting;
    private boolean backpack;
    private double lastHp;
    private double lastMaxHp;
    private String lastWorld;
    private double lastX;
    private double lastY;
    private double lastZ;
    private long lastTreatAtMs;
    private long diedAtMs;
    private final long createdAtMs;
    private final Map<String, String> appearance;
    private List<String> soulGearBase64;

    public PetRecord(
            UUID petId,
            UUID ownerId,
            EntityType species,
            String name,
            int bondLevel,
            int bondXp,
            PetBehaviorMode behavior,
            boolean inSoul,
            boolean sitting,
            boolean backpack,
            double lastHp,
            double lastMaxHp,
            String lastWorld,
            double lastX,
            double lastY,
            double lastZ,
            long lastTreatAtMs,
            long diedAtMs,
            long createdAtMs,
            Map<String, String> appearance,
            List<String> soulGearBase64) {
        this.petId = Objects.requireNonNull(petId, "petId");
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
        this.species = Objects.requireNonNull(species, "species");
        this.name = (name == null || name.isBlank()) ? PetSpecies.speciesDisplayName(species) : name;
        this.bondLevel = Math.max(1, bondLevel);
        this.bondXp = Math.max(0, bondXp);
        this.behavior = behavior == null ? PetBehaviorMode.DEFENSIVE : behavior;
        this.inSoul = inSoul;
        this.sitting = sitting;
        this.backpack = backpack;
        this.lastHp = Double.isFinite(lastHp) && lastHp >= 0 ? lastHp : 0.0d;
        this.lastMaxHp = Double.isFinite(lastMaxHp) && lastMaxHp > 0 ? lastMaxHp : 20.0d;
        this.lastWorld = lastWorld == null || lastWorld.isBlank() ? "world" : lastWorld;
        this.lastX = Double.isFinite(lastX) ? lastX : 0.0d;
        this.lastY = Double.isFinite(lastY) ? lastY : 64.0d;
        this.lastZ = Double.isFinite(lastZ) ? lastZ : 0.0d;
        this.lastTreatAtMs = Math.max(0L, lastTreatAtMs);
        this.diedAtMs = Math.max(0L, diedAtMs);
        this.createdAtMs = createdAtMs > 0L ? createdAtMs : System.currentTimeMillis();
        this.appearance = new LinkedHashMap<>();
        if (appearance != null) {
            appearance.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null && !v.isBlank()) {
                    this.appearance.put(k, v);
                }
            });
        }
        this.soulGearBase64 = normalizeGearBase64(soulGearBase64);
    }

    public static PetRecord createNew(
            UUID petId,
            UUID ownerId,
            EntityType species,
            String name,
            String worldName,
            double x,
            double y,
            double z,
            double hp,
            double maxHp,
            Map<String, String> appearance) {
        return new PetRecord(
                petId,
                ownerId,
                species,
                name,
                1,
                0,
                PetBehaviorMode.DEFENSIVE,
                false,
                false,
                false,
                hp,
                maxHp,
                worldName,
                x,
                y,
                z,
                0L,
                0L,
                System.currentTimeMillis(),
                appearance,
                emptyGearBase64());
    }

    public UUID petId() {
        return petId;
    }

    void setPetId(UUID petId) {
        this.petId = Objects.requireNonNull(petId, "petId");
    }

    public UUID ownerId() {
        return ownerId;
    }

    public EntityType species() {
        return species;
    }

    public String name() {
        return name;
    }

    public void setName(String name) {
        if (name != null && !name.isBlank()) {
            this.name = name;
        }
    }

    public int bondLevel() {
        return bondLevel;
    }

    public void setBondLevel(int bondLevel) {
        this.bondLevel = Math.max(1, bondLevel);
    }

    public int bondXp() {
        return bondXp;
    }

    public void setBondXp(int bondXp) {
        this.bondXp = Math.max(0, bondXp);
    }

    public PetBehaviorMode behavior() {
        return behavior;
    }

    public void setBehavior(PetBehaviorMode behavior) {
        this.behavior = behavior == null ? PetBehaviorMode.DEFENSIVE : behavior;
    }

    public boolean inSoul() {
        return inSoul;
    }

    public void setInSoul(boolean inSoul) {
        this.inSoul = inSoul;
    }

    public boolean sitting() {
        return sitting;
    }

    public void setSitting(boolean sitting) {
        this.sitting = sitting;
    }

    public boolean backpack() {
        return backpack;
    }

    public void setBackpack(boolean backpack) {
        this.backpack = backpack;
    }

    public double lastHp() {
        return lastHp;
    }

    public void setLastHp(double lastHp) {
        this.lastHp = Double.isFinite(lastHp) && lastHp >= 0 ? lastHp : 0.0d;
    }

    public double lastMaxHp() {
        return lastMaxHp;
    }

    public void setLastMaxHp(double lastMaxHp) {
        if (Double.isFinite(lastMaxHp) && lastMaxHp > 0) {
            this.lastMaxHp = lastMaxHp;
        }
    }

    public String lastWorld() {
        return lastWorld;
    }

    public void setLastLocation(String world, double x, double y, double z) {
        if (world != null && !world.isBlank()) {
            this.lastWorld = world;
        }
        if (Double.isFinite(x)) {
            this.lastX = x;
        }
        if (Double.isFinite(y)) {
            this.lastY = y;
        }
        if (Double.isFinite(z)) {
            this.lastZ = z;
        }
    }

    public double lastX() {
        return lastX;
    }

    public double lastY() {
        return lastY;
    }

    public double lastZ() {
        return lastZ;
    }

    public long lastTreatAtMs() {
        return lastTreatAtMs;
    }

    public void setLastTreatAtMs(long lastTreatAtMs) {
        this.lastTreatAtMs = Math.max(0L, lastTreatAtMs);
    }

    public long diedAtMs() {
        return diedAtMs;
    }

    public void setDiedAtMs(long diedAtMs) {
        this.diedAtMs = Math.max(0L, diedAtMs);
    }

    public long createdAtMs() {
        return createdAtMs;
    }

    public Map<String, String> appearance() {
        return Collections.unmodifiableMap(appearance);
    }

    public void replaceAppearance(Map<String, String> updated) {
        appearance.clear();
        if (updated != null) {
            updated.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null && !v.isBlank()) {
                    appearance.put(k, v);
                }
            });
        }
    }

    public List<String> soulGearBase64() {
        return soulGearBase64;
    }

    public void setSoulGearBase64(List<String> encoded) {
        this.soulGearBase64 = normalizeGearBase64(encoded);
    }

    public void setSoulGearItems(ItemStack[] gear) {
        List<String> out = new ArrayList<>(GEAR_SLOTS);
        for (int i = 0; i < GEAR_SLOTS; i++) {
            ItemStack stack = gear != null && i < gear.length ? gear[i] : null;
            if (stack == null || stack.isEmpty()) {
                out.add("");
            } else {
                out.add(Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()));
            }
        }
        this.soulGearBase64 = Collections.unmodifiableList(out);
    }

    public ItemStack[] decodeSoulGearItems() {
        ItemStack[] out = new ItemStack[GEAR_SLOTS];
        for (int i = 0; i < GEAR_SLOTS && i < soulGearBase64.size(); i++) {
            String raw = soulGearBase64.get(i);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                ItemStack stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(raw));
                if (stack != null && !stack.isEmpty()) {
                    out[i] = stack;
                }
            } catch (RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Corrupted soul gear slot " + i + " for pet " + petId, ex);
            }
        }
        return out;
    }

    public boolean hasSoulGear() {
        for (String raw : soulGearBase64) {
            if (raw != null && !raw.isBlank()) {
                return true;
            }
        }
        return false;
    }

    public void clearSoulGear() {
        this.soulGearBase64 = emptyGearBase64();
    }

    public PetRecord copy() {
        return new PetRecord(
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
                soulGearBase64);
    }

    public static List<String> emptyGearBase64() {
        return List.of("", "", "", "");
    }

    private static List<String> normalizeGearBase64(List<String> raw) {
        List<String> out = new ArrayList<>(GEAR_SLOTS);
        for (int i = 0; i < GEAR_SLOTS; i++) {
            String v = raw != null && i < raw.size() && raw.get(i) != null ? raw.get(i) : "";
            out.add(v);
        }
        return Collections.unmodifiableList(out);
    }

    public static Map<String, String> captureAppearance(Entity entity) {
        Map<String, String> map = new LinkedHashMap<>();
        if (entity == null) {
            return map;
        }
        if (entity instanceof Ageable ageable && !ageable.isAdult()) {
            map.put("baby", "true");
        }
        if (entity instanceof Wolf wolf) {
            try {
                NamespacedKey variantKey =
                        RegistryAccess.registryAccess()
                                .getRegistry(RegistryKey.WOLF_VARIANT)
                                .getKey(wolf.getVariant());
                if (variantKey != null) {
                    map.put("wolfVariant", variantKey.toString());
                }
            } catch (RuntimeException ignored) {
            }
            map.put("collarColor", wolf.getCollarColor().name());
        }
        if (entity instanceof Cat cat) {
            try {
                NamespacedKey catKey =
                        RegistryAccess.registryAccess()
                                .getRegistry(RegistryKey.CAT_VARIANT)
                                .getKey(cat.getCatType());
                if (catKey != null) {
                    map.put("catType", catKey.toString());
                }
            } catch (RuntimeException ignored) {
            }
            map.put("collarColor", cat.getCollarColor().name());
        }
        if (entity instanceof Fox fox) {
            map.put("foxType", fox.getFoxType().name());
        }
        if (entity instanceof Parrot parrot) {
            map.put("parrotVariant", parrot.getVariant().name());
        }
        if (entity instanceof Axolotl axolotl) {
            map.put("axolotlVariant", axolotl.getVariant().name());
        }
        if (entity instanceof TropicalFish fish) {
            map.put("fishBodyColor", fish.getBodyColor().name());
            map.put("fishPatternColor", fish.getPatternColor().name());
            map.put("fishPattern", fish.getPattern().name());
        }
        return map;
    }

    public static void applyAppearance(Entity entity, Map<String, String> map) {
        if (entity == null || map == null || map.isEmpty()) {
            return;
        }
        if (entity instanceof Ageable ageable) {
            if ("true".equalsIgnoreCase(map.get("baby"))) {
                ageable.setBaby();
            } else {
                ageable.setAdult();
            }
        }
        if (entity instanceof Wolf wolf) {
            String v = map.get("wolfVariant");
            if (v != null && !v.isBlank()) {
                NamespacedKey key = NamespacedKey.fromString(v);
                if (key != null) {
                    try {
                        Registry<Wolf.Variant> reg =
                                RegistryAccess.registryAccess().getRegistry(RegistryKey.WOLF_VARIANT);
                        Wolf.Variant variant = reg.get(key);
                        if (variant != null) {
                            wolf.setVariant(variant);
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            parseDye(map.get("collarColor"), wolf::setCollarColor);
        }
        if (entity instanceof Cat cat) {
            String v = map.get("catType");
            if (v != null && !v.isBlank()) {
                NamespacedKey key = NamespacedKey.fromString(v);
                if (key != null) {
                    try {
                        Registry<Cat.Type> reg =
                                RegistryAccess.registryAccess().getRegistry(RegistryKey.CAT_VARIANT);
                        Cat.Type catType = reg.get(key);
                        if (catType != null) {
                            cat.setCatType(catType);
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            parseDye(map.get("collarColor"), cat::setCollarColor);
        }
        if (entity instanceof Fox fox) {
            String v = map.get("foxType");
            if (v != null && !v.isBlank()) {
                try {
                    fox.setFoxType(Fox.Type.valueOf(v.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        if (entity instanceof Parrot parrot) {
            String v = map.get("parrotVariant");
            if (v != null && !v.isBlank()) {
                try {
                    parrot.setVariant(Parrot.Variant.valueOf(v.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        if (entity instanceof Axolotl axolotl) {
            String v = map.get("axolotlVariant");
            if (v != null && !v.isBlank()) {
                try {
                    axolotl.setVariant(Axolotl.Variant.valueOf(v.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        if (entity instanceof TropicalFish fish) {
            parseDye(map.get("fishBodyColor"), fish::setBodyColor);
            parseDye(map.get("fishPatternColor"), fish::setPatternColor);
            String pattern = map.get("fishPattern");
            if (pattern != null && !pattern.isBlank()) {
                try {
                    fish.setPattern(TropicalFish.Pattern.valueOf(pattern.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
    }

    private static void parseDye(String raw, java.util.function.Consumer<DyeColor> setter) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        try {
            setter.accept(DyeColor.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ignored) {
        }
    }
}
