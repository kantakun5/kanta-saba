package dev.fugu.combat.core;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Material;

/** Six implemented combat jobs in Fugu Combat Reborn. */
public enum CombatJob {
    HUNTER(
            "hunter",
            "ハンター",
            Material.CROSSBOW,
            "クロスボウ／剣",
            true,
            "CROSSBOW",
            "機動連射・罠拘束・狩人の印で戦う遠近両用職"),
    WARRIOR(
            "warrior",
            "ウォーリアー",
            Material.NETHERITE_AXE,
            "剣／斧／盾",
            true,
            "NETHERITE_AXE",
            "広範囲薙ぎ払い・吸収盾・カウンターの前衛重戦士"),
    MAGE(
            "mage",
            "メイジ",
            Material.BLAZE_ROD,
            "杖・本・トライデント／剣",
            true,
            "BLAZE_ROD",
            "遠距離魔法弾・属性反応・回復結界を操る魔導師"),
    ASSASSIN(
            "assassin",
            "アサシン",
            Material.DIAMOND_SWORD,
            "双剣・剣",
            true,
            "DIAMOND_SWORD",
            "高速連撃・背後奇襲・猛毒起爆の暗殺者"),
    PRIEST(
            "priest",
            "プリースト",
            Material.MACE,
            "メイス・杖／剣",
            true,
            "MACE",
            "味方回復＆バリア・聖光支援で戦線を支える聖職者"),
    NECROMANCER(
            "necromancer",
            "ネクロマンサー",
            Material.WITHER_SKELETON_SKULL,
            "鎌・トライデント／剣",
            true,
            "NETHERITE_HOE",
            "死霊ミニオン召喚・呪印・魂吸収・起爆の死霊術師");

    private final String id;
    private final String display;
    private final Material icon;
    private final String weapons;
    private final boolean implemented;
    private final String defaultWeaponIcon;
    private final String roleSummary;

    CombatJob(
            String id,
            String display,
            Material icon,
            String weapons,
            boolean implemented,
            String defaultWeaponIcon,
            String roleSummary) {
        this.id = id;
        this.display = display;
        this.icon = icon;
        this.weapons = weapons;
        this.implemented = implemented;
        this.defaultWeaponIcon = defaultWeaponIcon;
        this.roleSummary = roleSummary;
    }

    public String id() {
        return id;
    }

    public String display() {
        return display;
    }

    public Material icon() {
        return icon;
    }

    public String weapons() {
        return weapons;
    }

    public boolean implemented() {
        return implemented;
    }

    public String defaultWeaponIcon() {
        return defaultWeaponIcon;
    }

    public String roleSummary() {
        return roleSummary;
    }

    public static Optional<CombatJob> fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        for (CombatJob job : values()) {
            if (job.id.equals(key) || job.name().equalsIgnoreCase(key)) {
                return Optional.of(job);
            }
        }
        return Optional.empty();
    }

    public static List<CombatJob> all() {
        return List.of(values());
    }
}
