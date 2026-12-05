package dev.fugu.combat.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Unified 4-branch, 29-node combat passive tree (Mastery + Hunt + Wild + Track). */
public final class CombatPassiveTree {
    public enum Branch {
        MASTERY("武器マスタリー"),
        HUNT("狩猟"),
        WILD("野性"),
        TRACK("追跡");

        private final String displayName;

        Branch(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public record Node(
            String id,
            Branch branch,
            String name,
            String summary,
            int costSp,
            List<String> requiresAny,
            String exclusiveGroup,
            boolean keystone,
            int tier) {}

    public enum UnlockStatus {
        OK,
        UNKNOWN_NODE,
        ALREADY_UNLOCKED,
        MISSING_PREREQUISITE,
        EXCLUSIVE_CONFLICT,
        INSUFFICIENT_SP
    }

    public record UnlockCheck(boolean ok, UnlockStatus status, String message, Node node) {
        static UnlockCheck fail(UnlockStatus status, String message, Node node) {
            return new UnlockCheck(false, status, message, node);
        }

        static UnlockCheck success(Node node) {
            return new UnlockCheck(true, UnlockStatus.OK, "OK:" + node.id(), node);
        }
    }

    private static final List<Node> NODES =
            List.of(
                    // MASTERY (11)
                    new Node("ATK01", Branch.MASTERY, "鋭利", "与ダメ+12%", 1, List.of(), null, false, 1),
                    new Node("ATK02", Branch.MASTERY, "切れ込み", "与ダメ+15%", 1, List.of("ATK01"), null, false, 2),
                    new Node("ATK03", Branch.MASTERY, "伸ばす一打", "リーチ+0.25", 2, List.of("ATK02"), null, false, 3),
                    new Node("ATK04", Branch.MASTERY, "さらに届く", "リーチ+0.25", 2, List.of("ATK03"), null, false, 4),
                    new Node("ATK05", Branch.MASTERY, "剣気", "剣装備時リーチ+0.25", 2, List.of("ATK04"), null, false, 5),
                    new Node("ATK06", Branch.MASTERY, "突き", "前方リーチ+0.40", 3, List.of("ATK05"), null, false, 6),
                    new Node("ATK07", Branch.MASTERY, "薙ぎ", "横幅スイープ攻撃", 3, List.of("ATK05"), null, false, 6),
                    new Node("ATK08", Branch.MASTERY, "重撃の極み", "会心ダメ+12%", 2, List.of("ATK03"), null, false, 4),
                    new Node("ATK09", Branch.MASTERY, "狩人の瞳", "ボス・精英与ダメ+10%", 2, List.of("ATK08"), null, false, 5),
                    new Node("ATK10", Branch.MASTERY, "夜刃", "夜間与ダメ+10%", 3, List.of("ATK09"), null, false, 6),
                    new Node("ATK11", Branch.MASTERY, "アンデッド特効", "アンデッド与ダメ+12%", 3, List.of("ATK09"), null, false, 6),
                    // HUNT (6)
                    new Node("hunter_quick", Branch.HUNT, "疾風装填", "攻撃速度+10%/詠唱+8%", 1, List.of(), null, false, 1),
                    new Node("hunter_ranged", Branch.HUNT, "遠距離熟練", "遠距離ダメ+10%", 1, List.of("hunter_quick"), null, false, 2),
                    new Node("hunter_crit", Branch.HUNT, "急所見切り", "会心率+6%", 2, List.of("hunter_ranged"), null, false, 3),
                    new Node("hunter_sniper", Branch.HUNT, "精密狙撃", "会心ダメ+25%/射程+3.0", 2, List.of("hunter_crit"), "hunt_choice", false, 4),
                    new Node("hunter_barrage", Branch.HUNT, "弾幕展開", "CD短縮+10%/連射・雨ソウル+2", 2, List.of("hunter_crit"), "hunt_choice", false, 4),
                    new Node("hunter_ks_deadeye", Branch.HUNT, "死線の射手", "会心時3秒スキル+18%＆CD-0.5s", 3, List.of("hunter_sniper", "hunter_barrage"), null, true, 5),
                    // WILD (6)
                    new Node("hunter_combo", Branch.WILD, "連撃の勘", "剣3段目+15%/コンボ猶予+0.4s", 1, List.of(), null, false, 1),
                    new Node("hunter_soul_flow", Branch.WILD, "魂の奔流", "ソウル上限+20/獲得+15%", 1, List.of("hunter_combo"), null, false, 2),
                    new Node("hunter_heavy_master", Branch.WILD, "剛撃", "重撃ダメ+22%/命中ソウル+6", 2, List.of("hunter_soul_flow"), null, false, 3),
                    new Node("hunter_berserk", Branch.WILD, "狂嵐の牙", "属性ダメ+18%/属性反応+25%", 2, List.of("hunter_heavy_master"), "wild_choice", false, 4),
                    new Node("hunter_vanguard", Branch.WILD, "鋼の猟兵", "最大HP+15%/被ダメ軽減+8%/CC耐性+15%", 2, List.of("hunter_heavy_master"), "wild_choice", false, 4),
                    new Node("hunter_ks_apex", Branch.WILD, "百獣の覇気", "ソウル60+で与ダメ+15%/必殺後6秒+20%＆HP15%回復", 3, List.of("hunter_berserk", "hunter_vanguard"), null, true, 5),
                    // TRACK (6)
                    new Node("hunter_mark", Branch.TRACK, "弱点看破", "印付き対象+12%", 1, List.of(), null, false, 1),
                    new Node("hunter_agility", Branch.TRACK, "猟師の脚", "移動+8%/回避CD-12%", 1, List.of("hunter_mark"), null, false, 2),
                    new Node("hunter_trapper", Branch.TRACK, "罠師の知恵", "罠・投網ダメ＆拘束強化+20%", 2, List.of("hunter_agility"), null, false, 3),
                    new Node("hunter_shadow_step", Branch.TRACK, "影踏み", "ジャスト回避+80ms/反撃+35%", 2, List.of("hunter_trapper"), "track_choice", false, 4),
                    new Node("hunter_predator", Branch.TRACK, "追撃の烙印", "印付き会心+10%/撃破ソウル+15＆俊足", 2, List.of("hunter_trapper"), "track_choice", false, 4),
                    new Node("hunter_ks_phantom", Branch.TRACK, "幻影の狩人", "回避時次スキル消費ソウル-50%＆周囲4m雷追撃0.7x", 3, List.of("hunter_shadow_step", "hunter_predator"), null, true, 5));

    private static final Map<String, Node> BY_ID;
    private static final Map<String, Node> BY_ID_LOWER;

    static {
        Map<String, Node> exact = new LinkedHashMap<>();
        Map<String, Node> lower = new LinkedHashMap<>();
        for (Node node : NODES) {
            exact.put(node.id(), node);
            lower.put(node.id().toLowerCase(Locale.ROOT), node);
        }
        BY_ID = Map.copyOf(exact);
        BY_ID_LOWER = Map.copyOf(lower);
    }

    private CombatPassiveTree() {}

    public static List<Node> all() {
        return NODES;
    }

    public static Optional<Node> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        Node exact = BY_ID.get(id);
        if (exact != null) {
            return Optional.of(exact);
        }
        return Optional.ofNullable(BY_ID_LOWER.get(id.toLowerCase(Locale.ROOT)));
    }

    public static List<Node> byBranch(Branch branch) {
        if (branch == null) {
            return List.of();
        }
        List<Node> out = new ArrayList<>();
        for (Node node : NODES) {
            if (node.branch() == branch) {
                out.add(node);
            }
        }
        return List.copyOf(out);
    }

    public static int spentSp(Set<String> unlocked) {
        if (unlocked == null || unlocked.isEmpty()) {
            return 0;
        }
        int spent = 0;
        for (Node node : NODES) {
            if (unlocked.contains(node.id())) {
                spent += node.costSp();
            }
        }
        return spent;
    }

    public static UnlockCheck canUnlock(Set<String> unlocked, String nodeId, int availableSp) {
        Node node = byId(nodeId).orElse(null);
        if (node == null) {
            return UnlockCheck.fail(UnlockStatus.UNKNOWN_NODE, "不明なノード: " + nodeId, null);
        }
        Set<String> have = unlocked == null ? Set.of() : unlocked;
        if (have.contains(node.id())) {
            return UnlockCheck.fail(UnlockStatus.ALREADY_UNLOCKED, "既に習得済みです: " + node.name(), node);
        }
        if (!node.requiresAny().isEmpty()) {
            boolean met = false;
            for (String req : node.requiresAny()) {
                if (have.contains(req)) {
                    met = true;
                    break;
                }
            }
            if (!met) {
                return UnlockCheck.fail(
                        UnlockStatus.MISSING_PREREQUISITE,
                        "前提ノードが必要です: " + String.join(" または ", node.requiresAny()),
                        node);
            }
        }
        if (node.exclusiveGroup() != null && !node.exclusiveGroup().isBlank()) {
            for (String existingId : have) {
                Node existing = BY_ID.get(existingId);
                if (existing != null
                        && !existing.id().equals(node.id())
                        && node.exclusiveGroup().equals(existing.exclusiveGroup())) {
                    return UnlockCheck.fail(
                            UnlockStatus.EXCLUSIVE_CONFLICT,
                            "排他分岐「" + existing.name() + "」を既に習得しています",
                            node);
                }
            }
        }
        if (availableSp < node.costSp()) {
            return UnlockCheck.fail(
                    UnlockStatus.INSUFFICIENT_SP,
                    "SP不足 (必要: " + node.costSp() + " / 所持: " + availableSp + ")",
                    node);
        }
        return UnlockCheck.success(node);
    }

    public static double masteryDamageMultiplier(
            Set<String> unlocked, boolean undead, boolean boss, boolean night, boolean critical) {
        if (unlocked == null || unlocked.isEmpty()) {
            return 1.0d;
        }
        double multiplier = 1.0d;
        if (unlocked.contains("ATK01")) {
            multiplier *= 1.12d;
        }
        if (unlocked.contains("ATK02")) {
            multiplier *= 1.15d;
        }
        if (unlocked.contains("ATK08") && critical) {
            multiplier *= 1.12d;
        }
        if (unlocked.contains("ATK09") && boss) {
            multiplier *= 1.10d;
        }
        if (unlocked.contains("ATK10") && night) {
            multiplier *= 1.10d;
        }
        if (unlocked.contains("ATK11") && undead) {
            multiplier *= 1.12d;
        }
        return multiplier;
    }

    public static double reachBaseBonus(Set<String> unlocked) {
        if (unlocked == null || unlocked.isEmpty()) {
            return 0.0d;
        }
        double bonus = 0.0d;
        if (unlocked.contains("ATK03")) {
            bonus += 0.25d;
        }
        if (unlocked.contains("ATK04")) {
            bonus += 0.25d;
        }
        return Math.min(1.0d, bonus);
    }

    public static double reachSwordBonus(Set<String> unlocked, boolean holdingSword) {
        if (!holdingSword || unlocked == null || !unlocked.contains("ATK05")) {
            return 0.0d;
        }
        double room = Math.max(0.0d, 1.0d - reachBaseBonus(unlocked));
        return Math.min(0.25d, room);
    }
}
