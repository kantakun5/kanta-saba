package dev.fugu.companion.client.combat;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java deterministic 16x16 icon atlas index registry for {@code combat_skill_icons.png}
 * ({@code 256x128}, {@code 16x8} = 128 slots).
 */
public final class SkillIconCatalog {
    public static final int ATLAS_COLS = 16;
    public static final int ATLAS_ROWS = 8;
    public static final int TILE_SIZE = 16;
    public static final int ATLAS_W = ATLAS_COLS * TILE_SIZE; // 256
    public static final int ATLAS_H = ATLAS_ROWS * TILE_SIZE; // 128
    public static final int TOTAL_SLOTS = ATLAS_COLS * ATLAS_ROWS; // 128

    // Row 0 shared & element icons (0..15)
    public static final int ICON_WARRIOR_CREST = 8;
    public static final int ICON_DODGE = 9;
    public static final int ICON_HEAVY = 10;
    public static final int ICON_ULT_CROWN = 11;
    public static final int ICON_ELEM_FIRE = 12;
    public static final int ICON_ELEM_ICE = 13;
    public static final int ICON_ELEM_LIGHTNING = 14;
    public static final int ICON_ELEM_HOLY = 15;

    // Row 1..5 job crests
    public static final int ICON_ASSASSIN_CREST = 24;
    public static final int ICON_HUNTER_CREST = 40;
    public static final int ICON_MAGE_CREST = 56;
    public static final int ICON_PRIEST_CREST = 72;
    public static final int ICON_NECROMANCER_CREST = 88;

    // Row 6 debuffs, status & remaining elements (96..111)
    public static final int ICON_DEBUFF_BURN = 96;
    public static final int ICON_DEBUFF_FROST = 97;
    public static final int ICON_DEBUFF_SHOCK = 98;
    public static final int ICON_DEBUFF_POISON = 99;
    public static final int ICON_DEBUFF_MARK = 100;
    public static final int ICON_DEBUFF_CURSE = 101;
    public static final int ICON_DEBUFF_SLOW = 102;
    public static final int ICON_DEBUFF_STUN = 103;
    public static final int ICON_DEBUFF_WEAK = 104;
    public static final int ICON_BOSS_SKULL = 105;
    public static final int ICON_TARGET_RETICLE = 106;
    public static final int ICON_ELEM_POISON = 107;
    public static final int ICON_ELEM_SHADOW = 108;
    public static final int ICON_ELEM_WIND = 109;

    private static final int DEFAULT_TINT_RGB = 0xE6ECF5;
    private static final int DODGE_TINT_RGB = 0x7CE8FF;
    private static final int HEAVY_TINT_RGB = 0xFFAE52;
    private static final int ULT_CROWN_TINT_RGB = 0xFFD84D;
    private static final int BOSS_TINT_RGB = 0xFF4D6D;
    private static final int TARGET_RETICLE_TINT_RGB = 0xFF8A5B;

    private record SkillEntry(int index, String defaultElement) {}

    private record DebuffMeta(int index, String labelJa, int colorRgb) {}

    private static final Map<String, SkillEntry> SKILL_ENTRIES = buildSkillEntries();
    private static final Map<String, Integer> JOB_CRESTS = buildJobCrests();
    private static final Map<String, Integer> JOB_TINTS = buildJobTints();
    private static final Map<String, DebuffMeta> DEBUFFS = buildDebuffs();

    private SkillIconCatalog() {}

    /** Atlas tile coordinate (pixel origin + recommended 24-bit tint RGB). */
    public record IconCell(int index, int uPx, int vPx, int tintRgb) {
        public IconCell {
            if (index < 0 || index >= TOTAL_SLOTS) {
                throw new IllegalArgumentException("IconCell index out of range 0..127: " + index);
            }
            tintRgb &= 0xFFFFFF;
        }
    }

    public static IconCell cellAt(int index, int tintRgb) {
        int clamped = Math.max(0, Math.min(TOTAL_SLOTS - 1, index));
        int uPx = (clamped % ATLAS_COLS) * TILE_SIZE;
        int vPx = (clamped / ATLAS_COLS) * TILE_SIZE;
        return new IconCell(clamped, uPx, vPx, tintRgb & 0xFFFFFF);
    }

    public static IconCell iconForSkill(String skillId, String jobId, String element) {
        String normSkill = normalize(skillId);
        if (!normSkill.isEmpty()) {
            SkillEntry entry = SKILL_ENTRIES.get(normSkill);
            if (entry != null) {
                int tint = resolveTint(element, entry.defaultElement(), jobId);
                return cellAt(entry.index(), tint);
            }
            if ("dodge".equals(normSkill) || "combat_dodge".equals(normSkill)) {
                return iconForDodge();
            }
        }
        String normJob = normalize(jobId);
        Integer crest = JOB_CRESTS.get(normJob);
        if (crest != null) {
            int tint = resolveTint(element, "", normJob);
            return cellAt(crest, tint);
        }
        int elemIdx = elementIndex(element);
        if (elemIdx >= 0) {
            return cellAt(elemIdx, elementColorRgb(element));
        }
        return iconForTargetReticle();
    }

    public static IconCell iconForJob(String jobId) {
        String norm = normalize(jobId);
        int index = JOB_CRESTS.getOrDefault(norm, ICON_WARRIOR_CREST);
        int tint = JOB_TINTS.getOrDefault(norm, DEFAULT_TINT_RGB);
        return cellAt(index, tint);
    }

    public static IconCell iconForDodge() {
        return cellAt(ICON_DODGE, DODGE_TINT_RGB);
    }

    public static IconCell iconForHeavy() {
        return cellAt(ICON_HEAVY, HEAVY_TINT_RGB);
    }

    public static IconCell iconForUltCrown() {
        return cellAt(ICON_ULT_CROWN, ULT_CROWN_TINT_RGB);
    }

    public static IconCell iconForBoss() {
        return cellAt(ICON_BOSS_SKULL, BOSS_TINT_RGB);
    }

    public static IconCell iconForTargetReticle() {
        return cellAt(ICON_TARGET_RETICLE, TARGET_RETICLE_TINT_RGB);
    }

    public static IconCell iconForElement(String element) {
        int idx = elementIndex(element);
        if (idx < 0) {
            return iconForTargetReticle();
        }
        return cellAt(idx, elementColorRgb(element));
    }

    public static IconCell iconForDebuff(String debuffCode) {
        DebuffMeta meta = DEBUFFS.get(normalizeUpper(debuffCode));
        if (meta == null) {
            return cellAt(ICON_DEBUFF_WEAK, 0xC08497);
        }
        return cellAt(meta.index(), meta.colorRgb());
    }

    public static String debuffLabelJa(String debuffCode) {
        String code = normalizeUpper(debuffCode);
        DebuffMeta meta = DEBUFFS.get(code);
        return meta != null ? meta.labelJa() : code;
    }

    public static int debuffColorRgb(String debuffCode) {
        DebuffMeta meta = DEBUFFS.get(normalizeUpper(debuffCode));
        return meta != null ? meta.colorRgb() : 0xC8D0DC;
    }

    public static Set<String> allSkillIds() {
        return Collections.unmodifiableSet(SKILL_ENTRIES.keySet());
    }

    public static Set<String> allDebuffCodes() {
        return Collections.unmodifiableSet(DEBUFFS.keySet());
    }

    private static int resolveTint(String element, String fallbackElement, String jobId) {
        String chosen = !normalize(element).isEmpty() ? element : fallbackElement;
        int elemColor = elementColorRgb(chosen);
        if (elemColor != DEFAULT_TINT_RGB) {
            return elemColor;
        }
        return JOB_TINTS.getOrDefault(normalize(jobId), DEFAULT_TINT_RGB);
    }

    private static int elementIndex(String element) {
        return switch (normalize(element)) {
            case "fire", "火" -> ICON_ELEM_FIRE;
            case "ice", "frost", "氷" -> ICON_ELEM_ICE;
            case "lightning", "shock", "雷" -> ICON_ELEM_LIGHTNING;
            case "holy", "light", "光" -> ICON_ELEM_HOLY;
            case "poison", "nature", "毒", "自然" -> ICON_ELEM_POISON;
            case "shadow", "dark", "闇" -> ICON_ELEM_SHADOW;
            case "wind", "風" -> ICON_ELEM_WIND;
            default -> -1;
        };
    }

    private static int elementColorRgb(String element) {
        String norm = normalize(element);
        if (norm.contains("火") || norm.contains("fire")) {
            return 0xFF6B35;
        }
        if (norm.contains("氷") || norm.contains("ice") || norm.contains("frost")) {
            return 0x5CC8FF;
        }
        if (norm.contains("雷") || norm.contains("lightning") || norm.contains("shock")) {
            return 0xFFD94A;
        }
        if (norm.contains("自然") || norm.contains("毒") || norm.contains("poison") || norm.contains("nature")) {
            return 0x6EE05A;
        }
        if (norm.contains("光") || norm.contains("holy") || norm.contains("light")) {
            return 0xFFF0A6;
        }
        if (norm.contains("闇") || norm.contains("shadow") || norm.contains("dark")) {
            return 0xB37DFF;
        }
        if (norm.contains("風") || norm.contains("wind")) {
            return 0x7AE582;
        }
        return DEFAULT_TINT_RGB;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeUpper(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static Map<String, SkillEntry> buildSkillEntries() {
        Map<String, SkillEntry> map = new LinkedHashMap<>(48);
        // Row 0: Warrior (0..7)
        map.put("warrior_cleave", new SkillEntry(0, "fire"));
        map.put("warrior_charge", new SkillEntry(1, "lightning"));
        map.put("warrior_guard", new SkillEntry(2, "holy"));
        map.put("warrior_slam", new SkillEntry(3, "fire"));
        map.put("warrior_whirlwind", new SkillEntry(4, "lightning"));
        map.put("warrior_warcry", new SkillEntry(5, "holy"));
        map.put("warrior_counter", new SkillEntry(6, "fire"));
        map.put("warrior_ult", new SkillEntry(7, "fire"));

        // Row 1: Assassin (16..23)
        map.put("assassin_shadow_step", new SkillEntry(16, "shadow"));
        map.put("assassin_venom", new SkillEntry(17, "poison"));
        map.put("assassin_flurry", new SkillEntry(18, "lightning"));
        map.put("assassin_smoke", new SkillEntry(19, "shadow"));
        map.put("assassin_shuriken", new SkillEntry(20, "shadow"));
        map.put("assassin_detonate", new SkillEntry(21, "poison"));
        map.put("assassin_cull", new SkillEntry(22, "shadow"));
        map.put("assassin_ult", new SkillEntry(23, "shadow"));

        // Row 2: Hunter (32..39)
        map.put("hunter_rapid", new SkillEntry(32, "lightning"));
        map.put("hunter_trap", new SkillEntry(33, "poison"));
        map.put("hunter_mark", new SkillEntry(34, "shadow"));
        map.put("hunter_backstep", new SkillEntry(35, "lightning"));
        map.put("hunter_rain", new SkillEntry(36, "poison"));
        map.put("hunter_net", new SkillEntry(37, "poison"));
        map.put("hunter_blast", new SkillEntry(38, "fire"));
        map.put("hunter_ult", new SkillEntry(39, "wind"));

        // Row 3: Mage (48..55)
        map.put("mage_fireball", new SkillEntry(48, "fire"));
        map.put("mage_frost_nova", new SkillEntry(49, "ice"));
        map.put("mage_sanctuary", new SkillEntry(50, "holy"));
        map.put("mage_chain_lightning", new SkillEntry(51, "lightning"));
        map.put("mage_blink", new SkillEntry(52, "lightning"));
        map.put("mage_arcane_orb", new SkillEntry(53, "holy"));
        map.put("mage_gravity", new SkillEntry(54, "shadow"));
        map.put("mage_ult", new SkillEntry(55, "fire"));

        // Row 4: Priest (64..71)
        map.put("priest_heal", new SkillEntry(64, "holy"));
        map.put("priest_smite", new SkillEntry(65, "holy"));
        map.put("priest_aegis", new SkillEntry(66, "holy"));
        map.put("priest_bloom", new SkillEntry(67, "poison"));
        map.put("priest_purify", new SkillEntry(68, "holy"));
        map.put("priest_blessing", new SkillEntry(69, "holy"));
        map.put("priest_lance", new SkillEntry(70, "holy"));
        map.put("priest_ult", new SkillEntry(71, "holy"));

        // Row 5: Necromancer (80..87)
        map.put("necromancer_summon", new SkillEntry(80, "shadow"));
        map.put("necromancer_curse", new SkillEntry(81, "shadow"));
        map.put("necromancer_drain", new SkillEntry(82, "shadow"));
        map.put("necromancer_frost_scythe", new SkillEntry(83, "ice"));
        map.put("necromancer_bone_prison", new SkillEntry(84, "ice"));
        map.put("necromancer_corpse_burst", new SkillEntry(85, "shadow"));
        map.put("necromancer_wraith_armor", new SkillEntry(86, "shadow"));
        map.put("necromancer_ult", new SkillEntry(87, "shadow"));
        return Map.copyOf(map);
    }

    private static Map<String, Integer> buildJobCrests() {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put("warrior", ICON_WARRIOR_CREST);
        map.put("assassin", ICON_ASSASSIN_CREST);
        map.put("hunter", ICON_HUNTER_CREST);
        map.put("mage", ICON_MAGE_CREST);
        map.put("priest", ICON_PRIEST_CREST);
        map.put("necromancer", ICON_NECROMANCER_CREST);
        return Map.copyOf(map);
    }

    private static Map<String, Integer> buildJobTints() {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put("warrior", 0xFF7043);
        map.put("assassin", 0xA855F7);
        map.put("hunter", 0x38D399);
        map.put("mage", 0x38BDF8);
        map.put("priest", 0xFDE047);
        map.put("necromancer", 0x2DD4BF);
        return Map.copyOf(map);
    }

    private static Map<String, DebuffMeta> buildDebuffs() {
        Map<String, DebuffMeta> map = new LinkedHashMap<>();
        map.put("BURN", new DebuffMeta(ICON_DEBUFF_BURN, "炎上", 0xFF6B35));
        map.put("FROST", new DebuffMeta(ICON_DEBUFF_FROST, "凍結", 0x5CC8FF));
        map.put("SHOCK", new DebuffMeta(ICON_DEBUFF_SHOCK, "感電", 0xFFD94A));
        map.put("POISON", new DebuffMeta(ICON_DEBUFF_POISON, "毒", 0x6EE05A));
        map.put("MARK", new DebuffMeta(ICON_DEBUFF_MARK, "標的", 0xFF4D6D));
        map.put("CURSE", new DebuffMeta(ICON_DEBUFF_CURSE, "呪印", 0xA66BFF));
        map.put("SLOW", new DebuffMeta(ICON_DEBUFF_SLOW, "鈍足", 0x7FA8C9));
        map.put("STUN", new DebuffMeta(ICON_DEBUFF_STUN, "気絶", 0xFFA938));
        map.put("WEAK", new DebuffMeta(ICON_DEBUFF_WEAK, "衰弱", 0xC08497));
        return Map.copyOf(map);
    }
}
