package dev.fugu.companion.client.pet;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable pet terminal snapshot pushed from Paper {@code FuguPlayerUx} over {@code fugu:pet_s2c}
 * ({@code FPT1} v1).
 */
public record PetSnapshot(
        boolean open,
        long generation,
        String tab,
        String selectedPetId,
        int maxPets,
        int reviveShards,
        boolean hudEnabled,
        int callCooldownSec,
        int reviveCooldownSec,
        String notice,
        List<PetEntry> pets,
        long balanceCoins,
        boolean showArchived,
        int archivedCount) {

    public static final String TAB_OVERVIEW = "OVERVIEW";
    public static final String TAB_GEAR = "GEAR";
    public static final String TAB_SKILL = "SKILL";
    public static final String TAB_SOUL = "SOUL";

    public static final String STATUS_FOLLOWING = "FOLLOWING";
    public static final String STATUS_SITTING = "SITTING";
    public static final String STATUS_CARRIED = "CARRIED";
    public static final String STATUS_BACKPACK = "BACKPACK";
    public static final String STATUS_REMOTE = "REMOTE";
    public static final String STATUS_SOUL = "SOUL";

    public static final String BEHAVIOR_AGGRESSIVE = "AGGRESSIVE";
    public static final String BEHAVIOR_DEFENSIVE = "DEFENSIVE";
    public static final String BEHAVIOR_PASSIVE = "PASSIVE";
    public static final String BEHAVIOR_STAY = "STAY";

    public static final String SLOT_HEAD = "HEAD";
    public static final String SLOT_CHEST = "CHEST";
    public static final String SLOT_LEGS = "LEGS";
    public static final String SLOT_WEAPON = "WEAPON";

    public static final PetSnapshot EMPTY =
            new PetSnapshot(
                    false,
                    0L,
                    TAB_OVERVIEW,
                    "",
                    12,
                    0,
                    true,
                    0,
                    0,
                    "",
                    List.of(),
                    -1L,
                    false,
                    0);

    public PetSnapshot(
            boolean open,
            long generation,
            String tab,
            String selectedPetId,
            int maxPets,
            int reviveShards,
            boolean hudEnabled,
            int callCooldownSec,
            int reviveCooldownSec,
            String notice,
            List<PetEntry> pets) {
        this(
                open,
                generation,
                tab,
                selectedPetId,
                maxPets,
                reviveShards,
                hudEnabled,
                callCooldownSec,
                reviveCooldownSec,
                notice,
                pets,
                -1L,
                false,
                0);
    }

    public PetSnapshot {
        generation = Math.max(0L, generation);
        tab = normalizeTab(tab);
        selectedPetId = safe(selectedPetId);
        maxPets = Math.max(0, maxPets);
        reviveShards = Math.max(0, reviveShards);
        callCooldownSec = Math.max(0, callCooldownSec);
        reviveCooldownSec = Math.max(0, reviveCooldownSec);
        notice = safe(notice);
        pets = copyNonNull(pets);
        balanceCoins = balanceCoins < -1L ? -1L : balanceCoins;
        archivedCount = Math.max(0, archivedCount);
    }

    public PetEntry selectedPet() {
        if (pets.isEmpty()) {
            return null;
        }
        if (!selectedPetId.isEmpty()) {
            PetEntry found = findPet(selectedPetId);
            if (found != null) {
                return found;
            }
        }
        return pets.get(0);
    }

    public List<PetEntry> alivePets() {
        return pets.stream().filter(p -> !p.isSoul()).toList();
    }

    public List<PetEntry> soulPets() {
        return pets.stream().filter(PetEntry::isSoul).toList();
    }

    public PetEntry findPet(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        String target = id.trim();
        for (PetEntry pet : pets) {
            if (target.equalsIgnoreCase(pet.id())) {
                return pet;
            }
        }
        return null;
    }

    public static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return TAB_OVERVIEW;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case TAB_GEAR -> TAB_GEAR;
            case TAB_SKILL -> TAB_SKILL;
            case TAB_SOUL -> TAB_SOUL;
            default -> TAB_OVERVIEW;
        };
    }

    public static String normalizeStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return STATUS_FOLLOWING;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case STATUS_SITTING -> STATUS_SITTING;
            case STATUS_CARRIED -> STATUS_CARRIED;
            case STATUS_BACKPACK -> STATUS_BACKPACK;
            case STATUS_REMOTE -> STATUS_REMOTE;
            case STATUS_SOUL -> STATUS_SOUL;
            default -> STATUS_FOLLOWING;
        };
    }

    public static String normalizeBehavior(String raw) {
        if (raw == null || raw.isBlank()) {
            return BEHAVIOR_DEFENSIVE;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case BEHAVIOR_AGGRESSIVE -> BEHAVIOR_AGGRESSIVE;
            case BEHAVIOR_PASSIVE -> BEHAVIOR_PASSIVE;
            case BEHAVIOR_STAY -> BEHAVIOR_STAY;
            default -> BEHAVIOR_DEFENSIVE;
        };
    }

    public static String normalizeSlot(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case SLOT_HEAD -> SLOT_HEAD;
            case SLOT_CHEST -> SLOT_CHEST;
            case SLOT_LEGS -> SLOT_LEGS;
            case SLOT_WEAPON -> SLOT_WEAPON;
            default -> raw.trim().toUpperCase(Locale.ROOT);
        };
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static double finiteNonNegative(double value) {
        return Double.isFinite(value) && value > 0.0 ? value : 0.0;
    }

    private static <T> List<T> copyNonNull(List<T> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().filter(Objects::nonNull).toList();
    }

    public record PetEntry(
            String id,
            String name,
            String species,
            String speciesLabel,
            String iconMaterial,
            String status,
            String statusLabel,
            String behavior,
            String behaviorLabel,
            int bondLevel,
            int bondXp,
            int bondNextXp,
            double hp,
            double maxHp,
            String worldName,
            int x,
            int y,
            int z,
            boolean canHoldWeapon,
            boolean backpackEligible,
            int treatCooldownSec,
            String treatHint,
            double armorPoints,
            double armorToughness,
            int epfTotal,
            int affixDefensePct,
            int affixHealthPct,
            int affixKnockbackPct,
            double weaponBonus,
            int affixCritPct,
            int bondHpPct,
            int bondAtkPct,
            int bondSpeedPct,
            String passiveName,
            int passiveRank,
            String passiveDesc,
            String passiveNextUnlock,
            List<GearSlotEntry> gear,
            int awakeningStars,
            int maxBondLevel,
            String personality,
            String personalityLabel,
            String personalitySummary,
            String buildPath,
            String buildPathLabel,
            List<String> selectedNodes,
            List<String> ownedAccessories,
            List<String> equippedAccessories,
            int happyRemainingSec,
            int petCooldownSec,
            boolean archived) {

        public PetEntry(
                String id,
                String name,
                String species,
                String speciesLabel,
                String iconMaterial,
                String status,
                String statusLabel,
                String behavior,
                String behaviorLabel,
                int bondLevel,
                int bondXp,
                int bondNextXp,
                double hp,
                double maxHp,
                String worldName,
                int x,
                int y,
                int z,
                boolean canHoldWeapon,
                boolean backpackEligible,
                int treatCooldownSec,
                String treatHint,
                double armorPoints,
                double armorToughness,
                int epfTotal,
                int affixDefensePct,
                int affixHealthPct,
                int affixKnockbackPct,
                double weaponBonus,
                int affixCritPct,
                int bondHpPct,
                int bondAtkPct,
                int bondSpeedPct,
                String passiveName,
                int passiveRank,
                String passiveDesc,
                String passiveNextUnlock,
                List<GearSlotEntry> gear) {
            this(
                    id,
                    name,
                    species,
                    speciesLabel,
                    iconMaterial,
                    status,
                    statusLabel,
                    behavior,
                    behaviorLabel,
                    bondLevel,
                    bondXp,
                    bondNextXp,
                    hp,
                    maxHp,
                    worldName,
                    x,
                    y,
                    z,
                    canHoldWeapon,
                    backpackEligible,
                    treatCooldownSec,
                    treatHint,
                    armorPoints,
                    armorToughness,
                    epfTotal,
                    affixDefensePct,
                    affixHealthPct,
                    affixKnockbackPct,
                    weaponBonus,
                    affixCritPct,
                    bondHpPct,
                    bondAtkPct,
                    bondSpeedPct,
                    passiveName,
                    passiveRank,
                    passiveDesc,
                    passiveNextUnlock,
                    gear,
                    0,
                    20,
                    "BRAVE",
                    "勇敢",
                    "攻撃 +10%",
                    "NONE",
                    "未選択",
                    List.of("", "", "", ""),
                    List.of(),
                    List.of(),
                    0,
                    0,
                    false);
        }

        public PetEntry {
            id = safe(id);
            name = safe(name);
            species = safe(species);
            speciesLabel = safe(speciesLabel);
            iconMaterial = safe(iconMaterial);
            status = normalizeStatus(status);
            statusLabel = safe(statusLabel);
            behavior = normalizeBehavior(behavior);
            behaviorLabel = safe(behaviorLabel);
            bondLevel = Math.max(0, bondLevel);
            bondXp = Math.max(0, bondXp);
            bondNextXp = Math.max(0, bondNextXp);
            hp = finiteNonNegative(hp);
            maxHp = finiteNonNegative(maxHp);
            worldName = safe(worldName);
            treatCooldownSec = Math.max(0, treatCooldownSec);
            treatHint = safe(treatHint);
            armorPoints = finiteNonNegative(armorPoints);
            armorToughness = finiteNonNegative(armorToughness);
            epfTotal = Math.max(0, epfTotal);
            affixDefensePct = Math.max(0, affixDefensePct);
            affixHealthPct = Math.max(0, affixHealthPct);
            affixKnockbackPct = Math.max(0, affixKnockbackPct);
            weaponBonus = finiteNonNegative(weaponBonus);
            affixCritPct = Math.max(0, affixCritPct);
            bondHpPct = Math.max(0, bondHpPct);
            bondAtkPct = Math.max(0, bondAtkPct);
            bondSpeedPct = Math.max(0, bondSpeedPct);
            passiveName = safe(passiveName);
            passiveRank = Math.max(0, passiveRank);
            passiveDesc = safe(passiveDesc);
            passiveNextUnlock = safe(passiveNextUnlock);
            gear = copyNonNull(gear);
            awakeningStars = Math.max(0, Math.min(5, awakeningStars));
            maxBondLevel = Math.max(20, maxBondLevel);
            personality = safe(personality);
            personalityLabel = safe(personalityLabel);
            personalitySummary = safe(personalitySummary);
            buildPath = safe(buildPath).isEmpty() ? "NONE" : buildPath.trim().toUpperCase(Locale.ROOT);
            buildPathLabel = safe(buildPathLabel);
            selectedNodes = copyNonNull(selectedNodes);
            ownedAccessories = copyNonNull(ownedAccessories);
            equippedAccessories = copyNonNull(equippedAccessories);
            happyRemainingSec = Math.max(0, happyRemainingSec);
            petCooldownSec = Math.max(0, petCooldownSec);
        }

        public boolean isSoul() {
            return STATUS_SOUL.equals(status);
        }

        public GearSlotEntry gearSlot(String slot) {
            String normalized = normalizeSlot(slot);
            for (GearSlotEntry entry : gear) {
                if (normalized.equals(entry.slot())) {
                    return entry;
                }
            }
            return new GearSlotEntry(normalized, false, "", "", "", "");
        }
    }

    public record GearSlotEntry(
            String slot,
            boolean occupied,
            String material,
            String displayName,
            String summary,
            String affixLine) {
        public GearSlotEntry {
            slot = normalizeSlot(slot);
            material = safe(material);
            displayName = safe(displayName);
            summary = safe(summary);
            affixLine = safe(affixLine);
        }
    }
}
