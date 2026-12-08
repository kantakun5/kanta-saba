package dev.fugu.playerux;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Zero-dependency server-side binary framing + JSON codec for {@code fugu:pet_s2c} ({@code FPT1} v1),
 * {@code fugu:pet_c2s} ({@code FPA1} v1), and {@code fugu:pet_hud_s2c} ({@code FPH1} v1).
 *
 * <p>Wire-identical to {@code dev.fugu.companion.client.pet.PetProtocolCodec}.
 */
public final class PetWireCodec {
    public static final String S2C_CHANNEL = "fugu:pet_s2c";
    public static final String C2S_CHANNEL = "fugu:pet_c2s";
    public static final String HUD_S2C_CHANNEL = "fugu:pet_hud_s2c";
    public static final String BACK_S2C_CHANNEL = "fugu:pet_back_s2c";

    public static final int MAGIC_S2C = 0x46505431; // FPT1
    public static final int MAGIC_C2S = 0x46504131; // FPA1
    public static final int MAGIC_HUD_S2C = 0x46504831; // FPH1
    public static final int MAGIC_BACK_S2C = 0x46504231; // FPB1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int BACK_HEADER_BYTES = 9;

    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;
    public static final int MAX_HUD_S2C_BYTES = 8_192;
    public static final int MAX_BACK_JSON_BYTES = 32_768;
    public static final int MAX_BACK_ENTRIES = 64;
    public static final int MAX_BACK_FALLBACK_UUIDS = 16;
    public static final String STYLE_FRONT_CRADLE = "FRONT_CRADLE";

    private PetWireCodec() {}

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
                new PetSnapshot(false, 0L, TAB_OVERVIEW, "", 12, 0, true, 0, 0, "", List.of(), -1L, false, 0);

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
            status = PetSnapshot.normalizeStatus(status);
            statusLabel = safe(statusLabel);
            behavior = PetSnapshot.normalizeBehavior(behavior);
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
    }

    public record GearSlotEntry(
            String slot,
            boolean occupied,
            String material,
            String displayName,
            String summary,
            String affixLine) {
        public GearSlotEntry {
            slot = PetSnapshot.normalizeSlot(slot);
            material = safe(material);
            displayName = safe(displayName);
            summary = safe(summary);
            affixLine = safe(affixLine);
        }
    }

    public record PetAction(String type, String petId, String arg, long generation) {
        public static final int MAX_PET_ID_CHARS = 64;
        public static final int MAX_ARG_CHARS = 64;

        public static final String TYPE_SELECT_PET = "SELECT_PET";
        public static final String TYPE_SET_TAB = "SET_TAB";
        public static final String TYPE_SET_BEHAVIOR = "SET_BEHAVIOR";
        public static final String TYPE_TOGGLE_SIT = "TOGGLE_SIT";
        public static final String TYPE_CALL_PET = "CALL_PET";
        public static final String TYPE_CARRY = "CARRY";
        public static final String TYPE_BACKPACK = "BACKPACK";
        public static final String TYPE_DISMOUNT = "DISMOUNT";
        public static final String TYPE_FEED_TREAT = "FEED_TREAT";
        public static final String TYPE_OPEN_GEAR = "OPEN_GEAR";
        public static final String TYPE_REVIVE_PET = "REVIVE_PET";
        public static final String TYPE_RECLAIM_SOUL_GEAR = "RECLAIM_SOUL_GEAR";
        public static final String TYPE_RELEASE_PET = "RELEASE_PET";
        public static final String TYPE_TOGGLE_HUD = "TOGGLE_HUD";
        public static final String TYPE_SWITCH_CLASSIC = "SWITCH_CLASSIC";
        public static final String TYPE_CLOSE = "CLOSE";
        public static final String TYPE_AWAKEN_PET = "AWAKEN_PET";
        public static final String TYPE_SET_BUILD_PATH = "SET_BUILD_PATH";
        public static final String TYPE_SELECT_BUILD_NODE = "SELECT_BUILD_NODE";
        public static final String TYPE_BUY_ACCESSORY = "BUY_ACCESSORY";
        public static final String TYPE_EQUIP_ACCESSORY = "EQUIP_ACCESSORY";
        public static final String TYPE_UNEQUIP_ACCESSORY = "UNEQUIP_ACCESSORY";
        public static final String TYPE_PET_PETTING = "PET_PETTING";
        public static final String TYPE_ARCHIVE_PET = "ARCHIVE_PET";
        public static final String TYPE_UNARCHIVE_PET = "UNARCHIVE_PET";
        public static final String TYPE_TOGGLE_ARCHIVED_VIEW = "TOGGLE_ARCHIVED_VIEW";

        private static final Set<String> VALID_TYPES =
                Set.of(
                        TYPE_SELECT_PET,
                        TYPE_SET_TAB,
                        TYPE_SET_BEHAVIOR,
                        TYPE_TOGGLE_SIT,
                        TYPE_CALL_PET,
                        TYPE_CARRY,
                        TYPE_BACKPACK,
                        TYPE_DISMOUNT,
                        TYPE_FEED_TREAT,
                        TYPE_OPEN_GEAR,
                        TYPE_REVIVE_PET,
                        TYPE_RECLAIM_SOUL_GEAR,
                        TYPE_RELEASE_PET,
                        TYPE_TOGGLE_HUD,
                        TYPE_SWITCH_CLASSIC,
                        TYPE_CLOSE,
                        TYPE_AWAKEN_PET,
                        TYPE_SET_BUILD_PATH,
                        TYPE_SELECT_BUILD_NODE,
                        TYPE_BUY_ACCESSORY,
                        TYPE_EQUIP_ACCESSORY,
                        TYPE_UNEQUIP_ACCESSORY,
                        TYPE_PET_PETTING,
                        TYPE_ARCHIVE_PET,
                        TYPE_UNARCHIVE_PET,
                        TYPE_TOGGLE_ARCHIVED_VIEW);

        private static final Set<String> VALID_TABS =
                Set.of(
                        PetSnapshot.TAB_OVERVIEW,
                        PetSnapshot.TAB_GEAR,
                        PetSnapshot.TAB_SKILL,
                        PetSnapshot.TAB_SOUL);

        private static final Set<String> VALID_BEHAVIORS =
                Set.of(
                        PetSnapshot.BEHAVIOR_AGGRESSIVE,
                        PetSnapshot.BEHAVIOR_DEFENSIVE,
                        PetSnapshot.BEHAVIOR_PASSIVE,
                        PetSnapshot.BEHAVIOR_STAY);

        public PetAction {
            type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
            petId = petId == null ? "" : petId.trim();
            String normalizedArg = arg == null ? "" : arg.trim();
            if (TYPE_SET_TAB.equals(type)
                    || TYPE_SET_BEHAVIOR.equals(type)
                    || TYPE_TOGGLE_HUD.equals(type)
                    || TYPE_TOGGLE_ARCHIVED_VIEW.equals(type)
                    || TYPE_SET_BUILD_PATH.equals(type)
                    || TYPE_SELECT_BUILD_NODE.equals(type)
                    || TYPE_BUY_ACCESSORY.equals(type)
                    || TYPE_EQUIP_ACCESSORY.equals(type)
                    || TYPE_UNEQUIP_ACCESSORY.equals(type)) {
                normalizedArg = normalizedArg.toUpperCase(Locale.ROOT);
            }
            arg = normalizedArg;
        }

        public boolean isValid() {
            if (!VALID_TYPES.contains(type)) {
                return false;
            }
            if (petId.length() > MAX_PET_ID_CHARS || arg.length() > MAX_ARG_CHARS) {
                return false;
            }
            if (generation < 0L) {
                return false;
            }
            return switch (type) {
                case TYPE_SET_TAB -> VALID_TABS.contains(arg);
                case TYPE_SET_BEHAVIOR -> !petId.isEmpty() && VALID_BEHAVIORS.contains(arg);
                case TYPE_TOGGLE_HUD, TYPE_TOGGLE_ARCHIVED_VIEW ->
                        arg.isEmpty() || "ON".equalsIgnoreCase(arg) || "OFF".equalsIgnoreCase(arg);
                case TYPE_SET_BUILD_PATH,
                        TYPE_SELECT_BUILD_NODE,
                        TYPE_BUY_ACCESSORY,
                        TYPE_EQUIP_ACCESSORY,
                        TYPE_UNEQUIP_ACCESSORY ->
                        !petId.isEmpty() && !arg.isEmpty();
                case TYPE_SELECT_PET,
                        TYPE_TOGGLE_SIT,
                        TYPE_CALL_PET,
                        TYPE_CARRY,
                        TYPE_BACKPACK,
                        TYPE_FEED_TREAT,
                        TYPE_OPEN_GEAR,
                        TYPE_REVIVE_PET,
                        TYPE_RECLAIM_SOUL_GEAR,
                        TYPE_RELEASE_PET,
                        TYPE_AWAKEN_PET,
                        TYPE_PET_PETTING,
                        TYPE_ARCHIVE_PET,
                        TYPE_UNARCHIVE_PET ->
                        !petId.isEmpty();
                default -> true;
            };
        }
    }

    public record PetHudSnapshot(boolean visible, List<HudPetEntry> entries) {
        public static final int MAX_ENTRIES = 3;
        public static final PetHudSnapshot EMPTY = new PetHudSnapshot(false, List.of());

        public PetHudSnapshot {
            entries =
                    entries == null || entries.isEmpty()
                            ? List.of()
                            : entries.stream().filter(Objects::nonNull).limit(MAX_ENTRIES).toList();
        }
    }

    public record HudPetEntry(
            String id,
            String name,
            String species,
            String iconMaterial,
            int bondLevel,
            double hp,
            double maxHp,
            String status,
            String behavior) {

        public HudPetEntry {
            id = safe(id);
            name = safe(name);
            species = safe(species);
            iconMaterial = safe(iconMaterial);
            bondLevel = Math.max(0, bondLevel);
            hp = finiteNonNegative(hp);
            maxHp = finiteNonNegative(maxHp);
            status = PetSnapshot.normalizeStatus(status);
            behavior = PetSnapshot.normalizeBehavior(behavior);
        }
    }

    public record BackAccessoryEntry(
            String playerUuid,
            String petEntityUuid,
            String species,
            String carrierStyle,
            String petName,
            int bondLevel,
            int primaryColor,
            int secondaryColor,
            int accentColor,
            String variantKey,
            boolean hasHelmet,
            int helmetColor,
            boolean hasWeapon,
            String weaponMaterial,
            List<String> fallbackDisplayUuids) {
        public BackAccessoryEntry {
            playerUuid = safe(playerUuid);
            petEntityUuid = safe(petEntityUuid);
            species = safe(species);
            carrierStyle = safe(carrierStyle);
            petName = safe(petName);
            bondLevel = Math.max(0, bondLevel);
            variantKey = safe(variantKey);
            weaponMaterial = safe(weaponMaterial);
            fallbackDisplayUuids =
                    fallbackDisplayUuids == null || fallbackDisplayUuids.isEmpty()
                            ? List.of()
                            : fallbackDisplayUuids.stream()
                                    .filter(s -> s != null && !s.isBlank())
                                    .limit(MAX_BACK_FALLBACK_UUIDS)
                                    .toList();
        }
    }

    public static byte[] encodeSnapshotS2C(PetSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        return frame(MAGIC_S2C, toJson(snapshot), MAX_S2C_BYTES, "pet_s2c");
    }

    public static PetSnapshot decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "pet_s2c");
        return toSnapshot(root);
    }

    public static byte[] encodeActionC2S(PetAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid pet_c2s action: " + action);
        }
        return frame(MAGIC_C2S, toJson(action), MAX_C2S_BYTES, "pet_c2s");
    }

    public static PetAction decodeActionC2S(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "pet_c2s");
        PetAction action =
                new PetAction(
                        asString(root.get("type")),
                        asString(root.get("petId")),
                        asString(root.get("arg")),
                        asLong(root.get("generation"), 0L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid pet_c2s action: " + action);
        }
        return action;
    }

    public static byte[] encodeHudS2C(PetHudSnapshot hud) {
        if (hud == null) {
            throw new IllegalArgumentException("hud must not be null");
        }
        return frame(MAGIC_HUD_S2C, toJson(hud), MAX_HUD_S2C_BYTES, "pet_hud_s2c");
    }

    public static PetHudSnapshot decodeHudS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_HUD_S2C, MAX_HUD_S2C_BYTES, "pet_hud_s2c");
        List<HudPetEntry> entries = new ArrayList<>();
        if (root.get("entries") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    entries.add(toHudEntry(m));
                }
            }
        }
        return new PetHudSnapshot(asBoolean(root.get("visible"), false), entries);
    }

    public static byte[] encodeBackAccessoryS2C(List<BackAccessoryEntry> entries) {
        List<BackAccessoryEntry> capped =
                entries == null || entries.isEmpty()
                        ? new ArrayList<>()
                        : new ArrayList<>(entries.stream().filter(Objects::nonNull).limit(MAX_BACK_ENTRIES).toList());
        byte[] utf8 = toBackJson(capped).getBytes(StandardCharsets.UTF_8);
        while (utf8.length > MAX_BACK_JSON_BYTES && !capped.isEmpty()) {
            capped.remove(capped.size() - 1);
            utf8 = toBackJson(capped).getBytes(StandardCharsets.UTF_8);
        }
        ByteBuffer buf = ByteBuffer.allocate(BACK_HEADER_BYTES + utf8.length);
        buf.putInt(MAGIC_BACK_S2C);
        buf.put((byte) PROTOCOL_VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static List<BackAccessoryEntry> decodeBackAccessoryS2C(byte[] payload) {
        if (payload == null || payload.length < BACK_HEADER_BYTES + 2) {
            throw new IllegalArgumentException(
                    "pet_back_s2c payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != MAGIC_BACK_S2C) {
            throw new IllegalArgumentException("unexpected pet_back_s2c magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported pet_back_s2c version: " + version);
        }
        int jsonLen = buf.getInt();
        if (jsonLen < 2 || jsonLen > MAX_BACK_JSON_BYTES || payload.length != BACK_HEADER_BYTES + jsonLen) {
            throw new IllegalArgumentException("pet_back_s2c JSON length mismatch: " + jsonLen);
        }
        String json = decodeUtf8Strict(payload, BACK_HEADER_BYTES, jsonLen);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("pet_back_s2c root JSON must be an object");
        }
        int v = asInt(root.get("v"), 0);
        if (v != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported pet_back_s2c body version: " + v);
        }
        List<BackAccessoryEntry> out = new ArrayList<>();
        if (root.get("entries") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    out.add(toBackEntry(m));
                    if (out.size() >= MAX_BACK_ENTRIES) {
                        break;
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    private static byte[] frame(int magic, String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload exceeds " + maxBytes + " bytes: " + (HEADER_BYTES + utf8.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(magic);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    private static Map<?, ?> unframeObject(byte[] payload, int expectedMagic, int maxBytes, String label) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException("unexpected " + label + " magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(label + " root JSON must be an object");
        }
        return rawMap;
    }

    private static String toJson(PetAction a) {
        StringBuilder sb = new StringBuilder(160);
        sb.append('{');
        appendField(sb, "type", a.type(), true);
        appendField(sb, "petId", a.petId(), false);
        appendField(sb, "arg", a.arg(), false);
        appendField(sb, "generation", a.generation(), false);
        sb.append('}');
        return sb.toString();
    }

    private static String toJson(PetHudSnapshot h) {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        appendField(sb, "visible", h.visible(), true);
        sb.append(",\"entries\":[");
        for (int i = 0; i < h.entries().size(); i++) {
            if (i > 0) sb.append(',');
            appendHudEntry(sb, h.entries().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendHudEntry(StringBuilder sb, HudPetEntry e) {
        sb.append('{');
        appendField(sb, "id", e.id(), true);
        appendField(sb, "name", e.name(), false);
        appendField(sb, "species", e.species(), false);
        appendField(sb, "iconMaterial", e.iconMaterial(), false);
        appendField(sb, "bondLevel", e.bondLevel(), false);
        appendField(sb, "hp", e.hp(), false);
        appendField(sb, "maxHp", e.maxHp(), false);
        appendField(sb, "status", e.status(), false);
        appendField(sb, "behavior", e.behavior(), false);
        sb.append('}');
    }

    private static String toJson(PetSnapshot s) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "generation", s.generation(), false);
        appendField(sb, "tab", s.tab(), false);
        appendField(sb, "selectedPetId", s.selectedPetId(), false);
        appendField(sb, "maxPets", s.maxPets(), false);
        appendField(sb, "reviveShards", s.reviveShards(), false);
        appendField(sb, "hudEnabled", s.hudEnabled(), false);
        appendField(sb, "callCooldownSec", s.callCooldownSec(), false);
        appendField(sb, "reviveCooldownSec", s.reviveCooldownSec(), false);
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "balanceCoins", s.balanceCoins(), false);
        appendField(sb, "showArchived", s.showArchived(), false);
        appendField(sb, "archivedCount", s.archivedCount(), false);
        sb.append(",\"pets\":[");
        for (int i = 0; i < s.pets().size(); i++) {
            if (i > 0) sb.append(',');
            appendPetEntry(sb, s.pets().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendPetEntry(StringBuilder sb, PetEntry p) {
        sb.append('{');
        appendField(sb, "id", p.id(), true);
        appendField(sb, "name", p.name(), false);
        appendField(sb, "species", p.species(), false);
        appendField(sb, "speciesLabel", p.speciesLabel(), false);
        appendField(sb, "iconMaterial", p.iconMaterial(), false);
        appendField(sb, "status", p.status(), false);
        appendField(sb, "statusLabel", p.statusLabel(), false);
        appendField(sb, "behavior", p.behavior(), false);
        appendField(sb, "behaviorLabel", p.behaviorLabel(), false);
        appendField(sb, "bondLevel", p.bondLevel(), false);
        appendField(sb, "bondXp", p.bondXp(), false);
        appendField(sb, "bondNextXp", p.bondNextXp(), false);
        appendField(sb, "hp", p.hp(), false);
        appendField(sb, "maxHp", p.maxHp(), false);
        appendField(sb, "worldName", p.worldName(), false);
        appendField(sb, "x", p.x(), false);
        appendField(sb, "y", p.y(), false);
        appendField(sb, "z", p.z(), false);
        appendField(sb, "canHoldWeapon", p.canHoldWeapon(), false);
        appendField(sb, "backpackEligible", p.backpackEligible(), false);
        appendField(sb, "treatCooldownSec", p.treatCooldownSec(), false);
        appendField(sb, "treatHint", p.treatHint(), false);
        appendField(sb, "armorPoints", p.armorPoints(), false);
        appendField(sb, "armorToughness", p.armorToughness(), false);
        appendField(sb, "epfTotal", p.epfTotal(), false);
        appendField(sb, "affixDefensePct", p.affixDefensePct(), false);
        appendField(sb, "affixHealthPct", p.affixHealthPct(), false);
        appendField(sb, "affixKnockbackPct", p.affixKnockbackPct(), false);
        appendField(sb, "weaponBonus", p.weaponBonus(), false);
        appendField(sb, "affixCritPct", p.affixCritPct(), false);
        appendField(sb, "bondHpPct", p.bondHpPct(), false);
        appendField(sb, "bondAtkPct", p.bondAtkPct(), false);
        appendField(sb, "bondSpeedPct", p.bondSpeedPct(), false);
        appendField(sb, "passiveName", p.passiveName(), false);
        appendField(sb, "passiveRank", p.passiveRank(), false);
        appendField(sb, "passiveDesc", p.passiveDesc(), false);
        appendField(sb, "passiveNextUnlock", p.passiveNextUnlock(), false);
        appendField(sb, "awakeningStars", p.awakeningStars(), false);
        appendField(sb, "maxBondLevel", p.maxBondLevel(), false);
        appendField(sb, "personality", p.personality(), false);
        appendField(sb, "personalityLabel", p.personalityLabel(), false);
        appendField(sb, "personalitySummary", p.personalitySummary(), false);
        appendField(sb, "buildPath", p.buildPath(), false);
        appendField(sb, "buildPathLabel", p.buildPathLabel(), false);
        appendStringList(sb, "selectedNodes", p.selectedNodes());
        appendStringList(sb, "ownedAccessories", p.ownedAccessories());
        appendStringList(sb, "equippedAccessories", p.equippedAccessories());
        appendField(sb, "happyRemainingSec", p.happyRemainingSec(), false);
        appendField(sb, "petCooldownSec", p.petCooldownSec(), false);
        appendField(sb, "archived", p.archived(), false);
        sb.append(",\"gear\":[");
        for (int i = 0; i < p.gear().size(); i++) {
            if (i > 0) sb.append(',');
            appendGearSlot(sb, p.gear().get(i));
        }
        sb.append("]}");
    }

    private static void appendStringList(StringBuilder sb, String key, List<String> list) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                appendJsonString(sb, list.get(i));
            }
        }
        sb.append(']');
    }

    private static void appendGearSlot(StringBuilder sb, GearSlotEntry g) {
        sb.append('{');
        appendField(sb, "slot", g.slot(), true);
        appendField(sb, "occupied", g.occupied(), false);
        appendField(sb, "material", g.material(), false);
        appendField(sb, "displayName", g.displayName(), false);
        appendField(sb, "summary", g.summary(), false);
        appendField(sb, "affixLine", g.affixLine(), false);
        sb.append('}');
    }

    private static PetSnapshot toSnapshot(Map<?, ?> root) {
        List<PetEntry> pets = new ArrayList<>();
        if (root.get("pets") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    pets.add(toPetEntry(m));
                }
            }
        }
        return new PetSnapshot(
                asBoolean(root.get("open"), false),
                asLong(root.get("generation"), 0L),
                asString(root.get("tab")),
                asString(root.get("selectedPetId")),
                asInt(root.get("maxPets"), 12),
                asInt(root.get("reviveShards"), 0),
                asBoolean(root.get("hudEnabled"), true),
                asInt(root.get("callCooldownSec"), 0),
                asInt(root.get("reviveCooldownSec"), 0),
                asString(root.get("notice")),
                pets,
                asLong(root.get("balanceCoins"), -1L),
                asBoolean(root.get("showArchived"), false),
                asInt(root.get("archivedCount"), 0));
    }

    private static PetEntry toPetEntry(Map<?, ?> m) {
        List<GearSlotEntry> gear = new ArrayList<>();
        if (m.get("gear") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> gm) {
                    gear.add(toGearSlot(gm));
                }
            }
        }
        return new PetEntry(
                asString(m.get("id")),
                asString(m.get("name")),
                asString(m.get("species")),
                asString(m.get("speciesLabel")),
                asString(m.get("iconMaterial")),
                asString(m.get("status")),
                asString(m.get("statusLabel")),
                asString(m.get("behavior")),
                asString(m.get("behaviorLabel")),
                asInt(m.get("bondLevel"), 0),
                asInt(m.get("bondXp"), 0),
                asInt(m.get("bondNextXp"), 0),
                asDouble(m.get("hp"), 0.0),
                asDouble(m.get("maxHp"), 0.0),
                asString(m.get("worldName")),
                asInt(m.get("x"), 0),
                asInt(m.get("y"), 0),
                asInt(m.get("z"), 0),
                asBoolean(m.get("canHoldWeapon"), false),
                asBoolean(m.get("backpackEligible"), false),
                asInt(m.get("treatCooldownSec"), 0),
                asString(m.get("treatHint")),
                asDouble(m.get("armorPoints"), 0.0),
                asDouble(m.get("armorToughness"), 0.0),
                asInt(m.get("epfTotal"), 0),
                asInt(m.get("affixDefensePct"), 0),
                asInt(m.get("affixHealthPct"), 0),
                asInt(m.get("affixKnockbackPct"), 0),
                asDouble(m.get("weaponBonus"), 0.0),
                asInt(m.get("affixCritPct"), 0),
                asInt(m.get("bondHpPct"), 0),
                asInt(m.get("bondAtkPct"), 0),
                asInt(m.get("bondSpeedPct"), 0),
                asString(m.get("passiveName")),
                asInt(m.get("passiveRank"), 0),
                asString(m.get("passiveDesc")),
                asString(m.get("passiveNextUnlock")),
                gear,
                asInt(m.get("awakeningStars"), 0),
                asInt(m.get("maxBondLevel"), 20),
                asString(m.get("personality")),
                asString(m.get("personalityLabel")),
                asString(m.get("personalitySummary")),
                asString(m.get("buildPath")),
                asString(m.get("buildPathLabel")),
                asStringList(m.get("selectedNodes")),
                asStringList(m.get("ownedAccessories")),
                asStringList(m.get("equippedAccessories")),
                asInt(m.get("happyRemainingSec"), 0),
                asInt(m.get("petCooldownSec"), 0),
                asBoolean(m.get("archived"), false));
    }

    private static List<String> asStringList(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            out.add(item instanceof String s ? s : "");
        }
        return List.copyOf(out);
    }

    private static GearSlotEntry toGearSlot(Map<?, ?> m) {
        return new GearSlotEntry(
                asString(m.get("slot")),
                asBoolean(m.get("occupied"), false),
                asString(m.get("material")),
                asString(m.get("displayName")),
                asString(m.get("summary")),
                asString(m.get("affixLine")));
    }

    private static String toBackJson(List<BackAccessoryEntry> entries) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"v\":").append(PROTOCOL_VERSION).append(",\"entries\":[");
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) sb.append(',');
            appendBackEntry(sb, entries.get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendBackEntry(StringBuilder sb, BackAccessoryEntry e) {
        sb.append('{');
        appendField(sb, "playerUuid", e.playerUuid(), true);
        appendField(sb, "petEntityUuid", e.petEntityUuid(), false);
        appendField(sb, "species", e.species(), false);
        appendField(sb, "carrierStyle", e.carrierStyle(), false);
        appendField(sb, "petName", e.petName(), false);
        appendField(sb, "bondLevel", e.bondLevel(), false);
        appendField(sb, "primaryColor", e.primaryColor(), false);
        appendField(sb, "secondaryColor", e.secondaryColor(), false);
        appendField(sb, "accentColor", e.accentColor(), false);
        appendField(sb, "variantKey", e.variantKey(), false);
        appendField(sb, "hasHelmet", e.hasHelmet(), false);
        appendField(sb, "helmetColor", e.helmetColor(), false);
        appendField(sb, "hasWeapon", e.hasWeapon(), false);
        appendField(sb, "weaponMaterial", e.weaponMaterial(), false);
        sb.append(",\"fallbackDisplayUuids\":[");
        for (int i = 0; i < e.fallbackDisplayUuids().size(); i++) {
            if (i > 0) sb.append(',');
            appendJsonString(sb, e.fallbackDisplayUuids().get(i));
        }
        sb.append("]}");
    }

    private static HudPetEntry toHudEntry(Map<?, ?> m) {
        return new HudPetEntry(
                asString(m.get("id")),
                asString(m.get("name")),
                asString(m.get("species")),
                asString(m.get("iconMaterial")),
                asInt(m.get("bondLevel"), 0),
                asDouble(m.get("hp"), 0.0),
                asDouble(m.get("maxHp"), 0.0),
                asString(m.get("status")),
                asString(m.get("behavior")));
    }

    private static BackAccessoryEntry toBackEntry(Map<?, ?> m) {
        List<String> uuids = new ArrayList<>();
        if (m.get("fallbackDisplayUuids") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s && !s.isBlank()) {
                    uuids.add(s);
                    if (uuids.size() >= MAX_BACK_FALLBACK_UUIDS) {
                        break;
                    }
                }
            }
        }
        return new BackAccessoryEntry(
                asString(m.get("playerUuid")),
                asString(m.get("petEntityUuid")),
                asString(m.get("species")),
                asString(m.get("carrierStyle")),
                asString(m.get("petName")),
                asInt(m.get("bondLevel"), 0),
                asInt(m.get("primaryColor"), 0),
                asInt(m.get("secondaryColor"), 0),
                asInt(m.get("accentColor"), 0),
                asString(m.get("variantKey")),
                asBoolean(m.get("hasHelmet"), false),
                asInt(m.get("helmetColor"), 0),
                asBoolean(m.get("hasWeapon"), false),
                asString(m.get("weaponMaterial")),
                uuids);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static double finiteNonNegative(double v) {
        return Double.isFinite(v) && v > 0.0d ? v : 0.0d;
    }

    private static <T> List<T> copyNonNull(List<T> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        return items.stream().filter(Objects::nonNull).toList();
    }

    private static void appendField(StringBuilder sb, String key, String value, boolean first) {
        appendKey(sb, key, first);
        appendJsonString(sb, value);
    }

    private static void appendField(StringBuilder sb, String key, int value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, long value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, double value, boolean first) {
        appendKey(sb, key, first);
        double finite = Double.isFinite(value) ? value : 0.0;
        sb.append(finite);
    }

    private static void appendField(StringBuilder sb, String key, boolean value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendKey(StringBuilder sb, String key, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        String s = value == null ? "" : value;
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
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
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, length));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 payload", ex);
        }
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : "";
    }

    private static int asInt(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("integer out of range: " + l);
            }
            return l.intValue();
        }
        if (value instanceof Integer i) {
            return i;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("expected integer, got: " + d);
            }
            return (int) d.doubleValue();
        }
        throw new IllegalArgumentException("expected integer, got: " + value);
    }

    private static long asLong(Object value, long fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        throw new IllegalArgumentException("expected integer long, got: " + value);
    }

    private static double asDouble(Object value, double fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("non-finite double: " + d);
            }
            return d;
        }
        if (value instanceof Long l) {
            return l.doubleValue();
        }
        if (value instanceof Integer i) {
            return i.doubleValue();
        }
        throw new IllegalArgumentException("expected number, got: " + value);
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("unexpected trailing JSON content at " + pos);
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("unexpected JSON char '" + c + "' at " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected string key at " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}' at " + pos);
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("incomplete \\u escape at " + pos);
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            for (int h = 0; h < 4; h++) {
                                char hc = hex.charAt(h);
                                boolean isHex =
                                        (hc >= '0' && hc <= '9')
                                                || (hc >= 'a' && hc <= 'f')
                                                || (hc >= 'A' && hc <= 'F');
                                if (!isHex) {
                                    throw new IllegalArgumentException("invalid \\u escape: " + hex);
                                }
                            }
                            out.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("invalid JSON escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.parseDouble(raw);
                }
                return Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                try {
                    return Double.parseDouble(raw);
                } catch (NumberFormatException ex2) {
                    throw new IllegalArgumentException("invalid number: " + raw, ex2);
                }
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("unexpected token at " + pos);
            }
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected '" + ch + "' at " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
