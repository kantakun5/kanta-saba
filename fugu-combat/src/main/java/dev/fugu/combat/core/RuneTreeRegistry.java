package dev.fugu.combat.core;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Full-radial PoE-scale rune tree registry (458 nodes across Combat 85 + Life 73 + 6 Job trees x 50).
 * Pure Java, zero Bukkit runtime dependencies.
 */
public final class RuneTreeRegistry {
    public static final String COMBAT_TREE_ID = "combat";
    public static final String LIFE_TREE_ID = "life";
    public static final String GLOBAL_TREE_ID = "global";
    public static final String COMBAT_CORE_ID = "combat_core";
    public static final String LIFE_CORE_ID = "life_core";
    public static final String CORE_ORIGIN_ID = "core_origin";

    public enum Pool {
        CORE,
        COMBAT,
        LIFE,
        JOB
    }

    public enum NodeTier {
        CORE,
        MINOR,
        NOTABLE,
        KEYSTONE
    }

    public record RuneNode(
            String id,
            String treeId,
            Pool pool,
            CombatJob job,
            String branch,
            String branchColor,
            NodeTier tier,
            String name,
            String benefit,
            String drawback,
            String synergy,
            int costSp,
            int x,
            int y,
            List<String> requiresAny,
            String exclusiveGroup) {
        public RuneNode {
            requiresAny = requiresAny == null ? List.of() : List.copyOf(requiresAny);
            drawback = drawback == null ? "" : drawback;
            synergy = synergy == null ? "" : synergy;
            branchColor = branchColor == null ? "#E2E8F0" : branchColor;
        }
    }

    public record UnlockCheck(boolean ok, String status, String message, RuneNode node) {
        static UnlockCheck fail(String status, String message, RuneNode node) {
            return new UnlockCheck(false, status, message, node);
        }

        static UnlockCheck success(RuneNode node) {
            return new UnlockCheck(true, "OK", "OK:" + node.id(), node);
        }
    }

    private static final int[] COMBAT_R = {
        120, 210, 310, 310, 420, 420, 540, 540, 540, 670, 670, 785, 900, 900
    };
    private static final double[] COMBAT_DA = {
        0.0, 0.0, -11.0, 11.0, -13.0, 13.0, -15.5, 0.0, 15.5, -11.0, 11.0, 0.0, -9.5, 9.5
    };

    private static final int[] SOUL_R = {
        120, 210, 310, 310, 420, 420, 540, 540, 670, 670, 850, 890, 890, 850
    };
    private static final double[] SOUL_DA = {
        0.0, 0.0, -11.0, 11.0, -13.0, 13.0, -15.5, 15.5, -11.0, 11.0, -19.0, -6.5, 6.5, 19.0
    };

    private static final int[] LIFE_R = {
        120, 215, 320, 320, 435, 435, 560, 560, 560, 695, 835, 835
    };
    private static final double[] LIFE_DA = {
        0.0, 0.0, -11.5, 11.5, -13.5, 13.5, -16.0, 0.0, 16.0, 0.0, -10.0, 10.0
    };

    private static final int[] JOB_R = {
        105, 195, 295, 295, 405, 405, 520, 520, 520, 635, 745, 745
    };
    private static final double[] JOB_DA = {
        0.0, 0.0, -10.0, 10.0, -14.0, 14.0, -16.0, 0.0, 16.0, 0.0, -11.0, 11.0
    };

    private static final List<RuneNode> ALL;
    private static final Map<String, RuneNode> BY_ID;
    private static final Map<String, RuneNode> BY_ID_LOWER;
    private static final List<RuneNode> COMBAT_NODES;
    private static final List<RuneNode> LIFE_NODES;
    private static final List<RuneNode> GLOBAL_NODES;
    private static final Map<CombatJob, List<RuneNode>> JOB_NODES;
    private static final Map<String, List<RuneNode>> BY_TREE;

    static {
        List<RuneNode> list = new ArrayList<>(458);
        List<RuneNode> combat = buildCombatNodes();
        List<RuneNode> life = buildLifeNodes();
        list.addAll(combat);
        list.addAll(life);

        List<RuneNode> global = new ArrayList<>(combat.size() + life.size());
        global.addAll(combat);
        global.addAll(life);

        Map<CombatJob, List<RuneNode>> byJob = new EnumMap<>(CombatJob.class);
        for (CombatJob job : CombatJob.values()) {
            List<RuneNode> nodes = buildJobNodes(job);
            byJob.put(job, List.copyOf(nodes));
            list.addAll(nodes);
        }

        ALL = List.copyOf(list);
        COMBAT_NODES = List.copyOf(combat);
        LIFE_NODES = List.copyOf(life);
        GLOBAL_NODES = List.copyOf(global);
        JOB_NODES = Map.copyOf(byJob);

        Map<String, RuneNode> exact = new LinkedHashMap<>();
        Map<String, RuneNode> lower = new LinkedHashMap<>();
        Map<String, List<RuneNode>> treeBuckets = new LinkedHashMap<>();
        for (RuneNode node : ALL) {
            exact.put(node.id(), node);
            lower.put(node.id().toLowerCase(Locale.ROOT), node);
            treeBuckets.computeIfAbsent(node.treeId(), ignored -> new ArrayList<>()).add(node);
        }
        BY_ID = Map.copyOf(exact);
        BY_ID_LOWER = Map.copyOf(lower);

        Map<String, List<RuneNode>> frozenTrees = new LinkedHashMap<>();
        for (Map.Entry<String, List<RuneNode>> entry : treeBuckets.entrySet()) {
            frozenTrees.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        BY_TREE = Map.copyOf(frozenTrees);
    }

    private RuneTreeRegistry() {}

    public static List<RuneNode> all() {
        return ALL;
    }

    public static Optional<RuneNode> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        RuneNode exact = BY_ID.get(id);
        if (exact != null) {
            return Optional.of(exact);
        }
        return Optional.ofNullable(BY_ID_LOWER.get(id.toLowerCase(Locale.ROOT)));
    }

    public static List<RuneNode> combatNodes() {
        return COMBAT_NODES;
    }

    public static List<RuneNode> lifeNodes() {
        return LIFE_NODES;
    }

    public static List<RuneNode> globalNodes() {
        return GLOBAL_NODES;
    }

    public static List<RuneNode> jobNodes(CombatJob job) {
        if (job == null) {
            return List.of();
        }
        return JOB_NODES.getOrDefault(job, List.of());
    }

    public static List<RuneNode> nodesForTree(String treeId) {
        if (treeId == null || treeId.isBlank()) {
            return List.of();
        }
        String norm = treeId.trim().toLowerCase(Locale.ROOT);
        if (GLOBAL_TREE_ID.equals(norm)) {
            return COMBAT_NODES;
        }
        return BY_TREE.getOrDefault(norm, List.of());
    }

    public static String coreIdForTree(String treeId) {
        if (treeId == null || treeId.isBlank()) {
            return "";
        }
        String norm = treeId.trim().toLowerCase(Locale.ROOT);
        if (COMBAT_TREE_ID.equals(norm) || GLOBAL_TREE_ID.equals(norm)) {
            return COMBAT_CORE_ID;
        }
        if (LIFE_TREE_ID.equals(norm)) {
            return LIFE_CORE_ID;
        }
        return CombatJob.fromId(norm).map(RuneTreeRegistry::jobCoreId).orElse("");
    }

    public static String jobCoreId(CombatJob job) {
        return job.id() + "_core";
    }

    public static int spentSp(Set<String> unlocked, Pool pool, CombatJob job) {
        if (unlocked == null || unlocked.isEmpty() || pool == null) {
            return 0;
        }
        int spent = 0;
        for (String id : unlocked) {
            RuneNode node = byId(id).orElse(null);
            if (node == null || node.pool() != pool) {
                continue;
            }
            if (pool == Pool.JOB && job != null && node.job() != job) {
                continue;
            }
            spent += node.costSp();
        }
        return spent;
    }

    public static UnlockCheck canUnlock(Set<String> unlocked, String nodeId, int availableSp) {
        RuneNode node = byId(nodeId).orElse(null);
        if (node == null) {
            return UnlockCheck.fail("UNKNOWN_NODE", "不明なルーンノード: " + nodeId, null);
        }
        Set<String> have = unlocked == null ? Set.of() : unlocked;
        if (have.contains(node.id())) {
            return UnlockCheck.fail("ALREADY_UNLOCKED", "既に習得済みです: " + node.name(), node);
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
                        "MISSING_PREREQUISITE",
                        "前提ノードが必要です: " + String.join(" または ", node.requiresAny()),
                        node);
            }
        }
        if (availableSp < node.costSp()) {
            return UnlockCheck.fail(
                    "INSUFFICIENT_SP",
                    "SP不足 (必要: " + node.costSp() + " / 所持: " + availableSp + ")",
                    node);
        }
        return UnlockCheck.success(node);
    }

    private static int px(int radius, double angleDeg) {
        return (int) Math.round(radius * Math.cos(Math.toRadians(angleDeg)));
    }

    private static int py(int radius, double angleDeg) {
        return (int) Math.round(radius * Math.sin(Math.toRadians(angleDeg)));
    }

    private static RuneNode radialNode(
            String id,
            String treeId,
            Pool pool,
            String branch,
            String color,
            NodeTier tier,
            String name,
            String benefit,
            String drawback,
            String synergy,
            int costSp,
            int radius,
            double angleDeg,
            List<String> req) {
        return radialNode(
                id, treeId, pool, branch, color, tier, name, benefit, drawback, synergy, costSp,
                radius, angleDeg, req, null);
    }

    private static RuneNode radialNode(
            String id,
            String treeId,
            Pool pool,
            String branch,
            String color,
            NodeTier tier,
            String name,
            String benefit,
            String drawback,
            String synergy,
            int costSp,
            int radius,
            double angleDeg,
            List<String> req,
            String exclusiveGroup) {
        return new RuneNode(
                id,
                treeId,
                pool,
                null,
                branch,
                color,
                tier,
                name,
                benefit,
                drawback,
                synergy,
                costSp,
                radius == 0 ? 0 : px(radius, angleDeg),
                radius == 0 ? 0 : py(radius, angleDeg),
                req,
                exclusiveGroup);
    }

    private static RuneNode jobNode(
            String id,
            CombatJob job,
            String branch,
            String color,
            NodeTier tier,
            String name,
            String benefit,
            String drawback,
            String synergy,
            int costSp,
            int radius,
            double angleDeg,
            List<String> req) {
        return jobNode(
                id, job, branch, color, tier, name, benefit, drawback, synergy, costSp,
                radius, angleDeg, req, null);
    }

    private static RuneNode jobNode(
            String id,
            CombatJob job,
            String branch,
            String color,
            NodeTier tier,
            String name,
            String benefit,
            String drawback,
            String synergy,
            int costSp,
            int radius,
            double angleDeg,
            List<String> req,
            String exclusiveGroup) {
        return new RuneNode(
                id,
                job.id(),
                tier == NodeTier.CORE ? Pool.CORE : Pool.JOB,
                job,
                branch,
                color,
                tier,
                name,
                benefit,
                drawback,
                synergy,
                costSp,
                radius == 0 ? 0 : px(radius, angleDeg),
                radius == 0 ? 0 : py(radius, angleDeg),
                req,
                exclusiveGroup);
    }

    private record Spec(
            String id,
            NodeTier tier,
            String name,
            String benefit,
            String drawback,
            String synergy,
            int costSp,
            List<String> req,
            String exclusiveGroup) {
        Spec(
                String id,
                NodeTier tier,
                String name,
                String benefit,
                String drawback,
                String synergy,
                int costSp,
                List<String> req) {
            this(id, tier, name, benefit, drawback, synergy, costSp, req, null);
        }
    }

    private static Spec m(String id, String name, String benefit, String synergy, String... req) {
        return new Spec(id, NodeTier.MINOR, name, benefit, "", synergy, 1, List.of(req));
    }

    private static Spec n(String id, String name, String benefit, String synergy, String... req) {
        return new Spec(id, NodeTier.NOTABLE, name, benefit, "", synergy, 2, List.of(req));
    }

    private static Spec k(
            String id,
            String name,
            String benefit,
            String drawback,
            String synergy,
            String... req) {
        return new Spec(id, NodeTier.KEYSTONE, name, benefit, drawback, synergy, 3, List.of(req));
    }

    private static Spec kx(
            String id,
            String name,
            String benefit,
            String drawback,
            String synergy,
            String exclusiveGroup,
            String... req) {
        return new Spec(
                id, NodeTier.KEYSTONE, name, benefit, drawback, synergy, 3, List.of(req), exclusiveGroup);
    }

    private static void addRadialBranch(
            List<RuneNode> out,
            String treeId,
            Pool pool,
            String branch,
            String color,
            double baseAngle,
            int[] radii,
            double[] da,
            List<Spec> specs) {
        if (specs.size() != radii.length) {
            throw new IllegalStateException("Branch size mismatch: " + treeId + " " + branch);
        }
        for (int i = 0; i < specs.size(); i++) {
            Spec s = specs.get(i);
            out.add(radialNode(
                    s.id(),
                    treeId,
                    pool,
                    branch,
                    color,
                    s.tier(),
                    s.name(),
                    s.benefit(),
                    s.drawback(),
                    s.synergy(),
                    s.costSp(),
                    radii[i],
                    baseAngle + da[i],
                    s.req(),
                    s.exclusiveGroup()));
        }
    }

    private static void addJobBranch(
            List<RuneNode> out,
            CombatJob job,
            String branch,
            String color,
            double baseAngle,
            List<Spec> specs) {
        if (specs.size() != JOB_R.length) {
            throw new IllegalStateException("Job branch size mismatch: " + job.id() + " " + branch);
        }
        for (int i = 0; i < specs.size(); i++) {
            Spec s = specs.get(i);
            out.add(jobNode(
                    s.id(),
                    job,
                    branch,
                    color,
                    s.tier(),
                    s.name(),
                    s.benefit(),
                    s.drawback(),
                    s.synergy(),
                    s.costSp(),
                    JOB_R[i],
                    baseAngle + JOB_DA[i],
                    s.req(),
                    s.exclusiveGroup()));
        }
    }

    private static List<RuneNode> buildCombatNodes() {
        List<RuneNode> c = new ArrayList<>(85);
        c.add(radialNode(
                COMBAT_CORE_ID,
                COMBAT_TREE_ID,
                Pool.CORE,
                "戦神",
                "#EF4444",
                NodeTier.CORE,
                "戦神の核",
                "戦闘SPを使う360°戦闘ルーンツリーの起点",
                "",
                "全戦闘系統",
                0,
                0,
                0.0,
                List.of()));

        // 6 major branches x 14 nodes = 84 Pool.COMBAT nodes at 60° intervals (-90, -30, +30, +90, +150, -150)
        addRadialBranch(
                c,
                COMBAT_TREE_ID,
                Pool.COMBAT,
                "武勇・斬撃",
                "#EF4444",
                -90.0,
                COMBAT_R,
                COMBAT_DA,
                List.of(
                        m("g_c_atk1", "鋭利なる刃", "全与ダメージ+8%", "全攻撃", COMBAT_CORE_ID),
                        m("g_c_atk2", "研ぎ澄ます一撃", "全与ダメージ+10%", "全攻撃", "g_c_atk1"),
                        m("g_c_reach1", "踏み込みの理", "攻撃リーチ+0.35m", "近接・剣", "g_c_atk2"),
                        m("g_c_crit1", "急所見切り", "会心率+6% / 会心ダメ+12%", "会心", "g_c_atk2"),
                        m("g_c_slash1", "疾風の斬撃", "通常攻撃ダメージ+10%", "通常攻撃", "g_c_reach1", "g_c_agil2"),
                        m("g_c_fierce1", "重厚なる構え", "重撃ダメージ+12%", "重撃", "g_c_crit1"),
                        n("g_c_boss", "巨獣討伐", "ボス・精英与ダメージ+15%", "ボス戦", "g_c_slash1"),
                        n("g_c_undead", "破魔の夜刃", "夜間・アンデッド与ダメージ+14%", "対アンデッド/夜間", "g_c_slash1", "g_c_fierce1"),
                        n("g_c_combo", "疾風連斬", "通常3段目+18% / 通常攻撃+8%", "通常コンボ", "g_c_fierce1"),
                        n("g_c_heavy", "剛撃の型", "重撃ダメージ+22% / 会心ダメ+12%", "重撃", "g_c_boss", "g_c_undead"),
                        n("g_c_leech1", "鮮血の渇き", "全攻撃吸血+2.5% / 全与ダメ+6%", "近接・連撃", "g_c_undead", "g_c_combo"),
                        n("g_c_warlord", "覇王の剣閃", "全与ダメージ+12% / リーチ+0.3m", "全攻撃", "g_c_heavy", "g_c_leech1"),
                        k("ks_glass_cannon", "諸刃の極致", "与ダメージ+35% / 会心ダメージ+40%", "最大HP-25%", "全攻撃 / 会心特化", "g_c_heavy", "g_c_warlord"),
                        k("ks_blood_pact", "血の契約", "全攻撃で与ダメージの8%吸血", "自然回復・ポーション回復量-50%", "高手数コンボ / 近接", "g_c_leech1", "g_c_warlord")));

        addRadialBranch(
                c,
                COMBAT_TREE_ID,
                Pool.COMBAT,
                "精密・会心",
                "#F97316",
                -30.0,
                COMBAT_R,
                COMBAT_DA,
                List.of(
                        m("g_c_prec1", "静止する照準", "会心率+4%", "会心", COMBAT_CORE_ID),
                        m("g_c_prec2", "心眼の一閃", "会心ダメージ+14%", "会心", "g_c_prec1"),
                        m("g_c_range_p1", "遠矢の理", "スキル射程+1.2m", "遠距離スキル", "g_c_prec2"),
                        m("g_c_crit_p2", "急所の連打", "会心率+5% / 通常攻撃+5%", "会心・通常", "g_c_prec2"),
                        m("g_c_ult_p1", "決戦の気迫", "必殺技与ダメージ+12%", "必殺技", "g_c_range_p1", "g_c_crit1"),
                        m("g_c_weakspot1", "鎧貫きの眼", "会心ダメ+16% / ボスダメ+6%", "ボス・重撃", "g_c_crit_p2"),
                        n("g_c_hawk_eye", "鷹の視界", "スキル射程+2.2m / 会心率+6%", "遠距離・狙撃", "g_c_ult_p1"),
                        n("g_c_lethal_edge", "必殺の極刃", "会心率+7% / 会心ダメ+20%", "会心特化", "g_c_ult_p1", "g_c_weakspot1"),
                        n("g_c_ult_focus", "奥義練成", "必殺技与ダメージ+18% / スキルダメ+8%", "必殺技", "g_c_weakspot1"),
                        n("g_c_deadeye_aim", "死線の照準", "会心ダメージ+26% / 射程+1.5m", "狙撃・会心", "g_c_hawk_eye", "g_c_lethal_edge"),
                        n("g_c_grand_finale", "終幕の号令", "必殺技与ダメージ+20% / 会心率+6%", "必殺技", "g_c_lethal_edge", "g_c_ult_focus"),
                        n("g_c_apex_aim", "星辰の照準", "会心率+6% / 会心ダメ+22% / 必殺+10%", "会心 / 必殺", "g_c_deadeye_aim", "g_c_grand_finale"),
                        k("ks_pinpoint_sniper", "一点突破の狙撃", "会心ダメ+55% / 射程+5m", "範囲半径-1.5m", "単体高火力 / 遠距離", "g_c_deadeye_aim", "g_c_apex_aim"),
                        k("ks_ult_devotion", "必殺の執念", "必殺技与ダメージ+45%", "通常攻撃ダメージ-18%", "必殺技特化", "g_c_grand_finale", "g_c_apex_aim")));

        addRadialBranch(
                c,
                COMBAT_TREE_ID,
                Pool.COMBAT,
                "元素・反応",
                "#38BDF8",
                30.0,
                COMBAT_R,
                COMBAT_DA,
                List.of(
                        m("g_c_elem1", "元素親和", "全属性ダメージ+8%", "全属性スキル", COMBAT_CORE_ID),
                        m("g_c_react1", "元素共鳴", "属性反応ダメージ+18%", "属性反応", "g_c_elem1"),
                        m("g_c_cd1", "魔力循環", "スキルCD短縮+6%", "全スキル", "g_c_react1"),
                        m("g_c_elem2", "属性増幅", "全属性ダメージ+10%", "全属性スキル", "g_c_react1"),
                        m("g_c_icd1", "反応加速", "属性反応ICD短縮+50ms", "属性反応", "g_c_cd1", "g_c_weakspot1"),
                        m("g_c_refund1", "元素還元", "反応時ソウル+2 / 反応ダメ+10%", "属性反応", "g_c_elem2"),
                        n("g_c_cast1", "高速詠唱", "詠唱速度+16% / スキルCD短縮+5%", "詠唱スキル", "g_c_icd1"),
                        n("g_c_aoe1", "術式拡大", "スキル射程+1.5m / 範囲+0.6m", "範囲スキル", "g_c_icd1", "g_c_refund1"),
                        n("g_c_skill1", "秘術増幅", "スキル与ダメージ+14% / 属性ダメ+8%", "全スキル", "g_c_refund1"),
                        n("g_c_react_rad", "連鎖反応域", "属性反応範囲+1.0m / 反応ダメ+20%", "属性反応", "g_c_cast1", "g_c_aoe1"),
                        n("g_c_chain_react", "万象連鎖", "反応ICD短縮+80ms / 反応時ソウル+3", "高速属性反応", "g_c_aoe1", "g_c_skill1"),
                        n("g_c_arcana_core", "元素の炉心", "属性ダメ+14% / 属性反応ダメ+22%", "全属性 / 反応", "g_c_react_rad", "g_c_chain_react"),
                        k("ks_elem_overload", "元素過載", "属性反応ダメ+55% / スキル・反応範囲+2.0m", "通常攻撃ダメージ-20%", "属性反応 / 範囲魔法", "g_c_react_rad", "g_c_arcana_core"),
                        k("ks_elemental_cascade", "万象の連鎖", "属性反応ICD短縮+180ms＆反応時ソウル+6", "単体基礎ダメージ-15%", "属性反応ループ", "g_c_chain_react", "g_c_arcana_core")));

        addRadialBranch(
                c,
                COMBAT_TREE_ID,
                Pool.COMBAT,
                "ソウル・魔力",
                "#A855F7",
                90.0,
                SOUL_R,
                SOUL_DA,
                List.of(
                        m("g_c_soul_regen1", "魂の湧水", "魂自然回復+1.0/s", "ソウル循環", COMBAT_CORE_ID),
                        m("g_c_soul_cap1", "魂の器", "魂上限+20", "高コストスキル", "g_c_soul_regen1"),
                        m("g_c_soul_gain1", "魂の収穫", "全魂獲得量+15%", "ソウル循環", "g_c_soul_cap1"),
                        m("g_c_soul_save1", "省魂の心得", "全スキルの魂消費-8%", "スキル連打", "g_c_soul_cap1"),
                        m("g_c_soul_hit", "連撃吸魂", "通常3段・重撃命中で魂+3", "近接・連撃", "g_c_soul_gain1", "g_c_refund1"),
                        m("g_c_soul_cap2", "魂の大器", "魂上限+30", "必殺技 / 高コスト", "g_c_soul_save1"),
                        n("g_c_soul_regen2", "魂の奔流", "魂自然回復+1.5/s / 全魂獲得量+15%", "継続戦闘", "g_c_soul_hit"),
                        n("g_c_soul_save2", "省魂の極意", "全スキルの魂消費-8%", "魔導循環", "g_c_soul_cap2"),
                        n("g_c_soul_full", "満魂の威圧", "魂70%以上で全与ダメ+15%", "高魂維持 / 一撃特化", "g_c_soul_regen2", "g_c_soul_save2"),
                        n("g_c_soul_low", "渇魂の奮起", "魂30%以下で自然回復&獲得+50%", "低魂リカバリー", "g_c_soul_regen2", "g_c_soul_save2"),
                        kx("ks_soul_tyrant", "魂枯れの暴君", "スキル&必殺与ダメ+42%・魂消費技の会心率+18%", "魂自然回復-80%・全魂獲得量-35%", "瞬間火力 / 短期決戦", "soul_doctrine", "g_c_soul_regen2", "g_c_soul_full"),
                        kx("ks_soul_overburn", "魂燃の過負荷", "魂上限+50・スキル与ダメ+32%・範囲+1.2m", "全スキルの魂消費量+35%", "広範囲バースト / 高上限", "soul_doctrine", "g_c_soul_full"),
                        kx("ks_infinite_well", "無限の魂泉", "魂自然回復+5/s・消費-30%・CD短縮+12%", "最大HP-20%・単発スキル与ダメ-12%", "スキル連射 / 魔導循環", "soul_doctrine", "g_c_soul_low"),
                        kx("ks_blood_magic", "血魂転換", "魂不足時HP(0.4/魂)で肩代わり強制発動・魂消費技5%吸血", "魂の自然回復-100%", "不屈の連打 / 吸血ビルド", "soul_doctrine", "g_c_soul_save2", "g_c_soul_low")));

        addRadialBranch(
                c,
                COMBAT_TREE_ID,
                Pool.COMBAT,
                "鉄壁・回復",
                "#F59E0B",
                150.0,
                COMBAT_R,
                COMBAT_DA,
                List.of(
                        m("g_c_hp1", "強靭な体躯", "最大HP+10%", "耐久", COMBAT_CORE_ID),
                        m("g_c_dr1", "硬皮の護り", "被ダメージ軽減+6%", "防御", "g_c_hp1"),
                        m("g_c_hp2", "鉄心の生命", "最大HP+12%", "耐久", "g_c_dr1"),
                        m("g_c_ward1", "光壁の誓い", "シールド強度+14%", "吸収シールド", "g_c_dr1"),
                        m("g_c_regen_hp1", "癒やしの脈動", "回復効果+12%", "回復", "g_c_hp2", "g_c_soul_cap2"),
                        m("g_c_resolve1", "泰山の構え", "CC耐性+18% / 被ダメ軽減+4%", "前衛耐久", "g_c_ward1"),
                        n("g_c_heal1", "慈愛の再生", "回復効果+18%", "回復・吸収", "g_c_regen_hp1"),
                        n("g_c_cc1", "不動の精神", "CC耐性+25% / 被ダメージ軽減+5%", "前衛耐久", "g_c_regen_hp1", "g_c_resolve1"),
                        n("g_c_shield", "守護の障壁", "シールド強度+22% / 最大HP+8%", "吸収シールド", "g_c_resolve1"),
                        n("g_c_bastion", "不落の城壁", "被ダメ軽減+10% / 最大HP+12%", "重装タンク", "g_c_heal1", "g_c_cc1"),
                        n("g_c_sanctuary_heart", "聖域の鼓動", "回復効果+20% / シールド強度+18%", "回復・保護", "g_c_cc1", "g_c_shield"),
                        n("g_c_aegis_core", "金剛不壊", "最大HP+14% / 被ダメ軽減+8% / CC耐性+20%", "タンク / 支援", "g_c_bastion", "g_c_sanctuary_heart"),
                        k("ks_juggernaut", "不屈の巨神", "最大HP+30% / 被ダメ-22% / ノックバック耐性", "移動速度-12% / 回避CD+35%", "重装タンク / 鉄壁 / 聖盾", "g_c_bastion", "g_c_aegis_core"),
                        k("ks_bastion_healer", "聖域の守護者", "回復効果+45% / 吸収盾+45%", "自身の与ダメージ-20%", "純ヒーラー / 盾支援", "g_c_sanctuary_heart", "g_c_aegis_core")));

        addRadialBranch(
                c,
                COMBAT_TREE_ID,
                Pool.COMBAT,
                "瞬迅・回避",
                "#14B8A6",
                -150.0,
                COMBAT_R,
                COMBAT_DA,
                List.of(
                        m("g_c_spd1", "俊敏な足捌き", "移動速度+8%", "機動力", COMBAT_CORE_ID),
                        m("g_c_dodge1", "見切りのステップ", "回避CD-10% / 回避無敵+40ms", "回避", "g_c_spd1"),
                        m("g_c_agil2", "疾風歩法", "移動速度+8% / 攻撃時ソウル+1", "機動・連撃", "g_c_dodge1"),
                        m("g_c_reflex1", "直感の残像", "回避無敵+60ms / CD短縮+4%", "回避", "g_c_dodge1"),
                        m("g_c_tempo1", "戦場の拍動", "スキルCD短縮+6% / 詠唱+6%", "高速回転", "g_c_agil2", "g_c_resolve1"),
                        m("g_c_counter_prep", "返しの構え", "ジャスト回避反撃ダメ+20%", "ジャスト回避", "g_c_reflex1"),
                        n("g_c_jcounter", "瞬撃の返し", "ジャスト回避無敵+80ms / 反撃ダメ+30%", "ジャスト回避", "g_c_tempo1"),
                        n("g_c_swift_blade", "飛燕連撃", "移動速度+10% / 通常3段目+14%", "機動コンボ", "g_c_tempo1", "g_c_counter_prep"),
                        n("g_c_flash_step", "閃光ステップ", "回避CD-14% / 詠唱速度+12%", "回避機動", "g_c_counter_prep"),
                        n("g_c_wind_dance", "旋風の舞", "CD短縮+8% / 移動速度+8%", "全スキル", "g_c_jcounter", "g_c_swift_blade"),
                        n("g_c_mirror_step", "鏡花水月", "ジャスト回避無敵+90ms / 反撃+35%", "ジャスト回避", "g_c_swift_blade", "g_c_flash_step"),
                        n("g_c_gale_master", "神速の覇気", "回避CD-12% / 移動+10% / CD短縮+6%", "機動力 / 回避", "g_c_wind_dance", "g_c_mirror_step"),
                        k("ks_phantom_tempo", "瞬迅の極み", "CD短縮+15% / 回避CD-25% / 移動+10%", "被ダメージ+15%", "回避機動 / 連撃", "g_c_wind_dance", "g_c_gale_master"),
                        k("ks_parry_master", "見切りの達人", "ジャスト回避猶予+140ms＆反撃+70%", "通常回避CD+30%", "ジャスト回避 / 反撃特化", "g_c_mirror_step", "g_c_gale_master")));

        return c;
    }

    private static List<RuneNode> buildLifeNodes() {
        List<RuneNode> l = new ArrayList<>(73);
        l.add(radialNode(
                LIFE_CORE_ID,
                LIFE_TREE_ID,
                Pool.CORE,
                "生活",
                "#22C55E",
                NodeTier.CORE,
                "生活の核",
                "生活SPを使う360°生活ルーンツリーの起点",
                "",
                "全生活系統",
                0,
                0,
                0.0,
                List.of()));

        // 6 major branches x 12 nodes = 72 Pool.LIFE nodes at 60° intervals (-90, -30, +30, +90, +150, -150)
        addRadialBranch(
                l,
                LIFE_TREE_ID,
                Pool.LIFE,
                "採掘・坑道",
                "#FB923C",
                -90.0,
                LIFE_R,
                LIFE_DA,
                List.of(
                        m("g_l_mine1", "熟練のつるはし", "採掘速度+10%", "採掘", LIFE_CORE_ID),
                        m("g_l_mine2", "岩盤破砕", "採掘速度+14%", "採掘", "g_l_mine1"),
                        m("g_l_ore1", "鉱脈嗅覚", "鉱石追加ドロップ率+12%", "鉱石採掘", "g_l_mine2"),
                        m("g_l_mine_dur0", "石工の手入れ", "ツール耐久消費軽減+10%", "ツール保全", "g_l_mine2"),
                        m("g_l_ore2", "貴石探索", "鉱石追加ドロップ率+14%", "鉱石採掘", "g_l_ore1"),
                        m("g_l_tunnel1", "坑道掘進", "採掘速度+12% / 満腹軽減+8%", "地下作業", "g_l_mine_dur0", "g_l_lantern"),
                        n("g_l_torch", "坑夫の夜目", "暗視付与 / 採掘速度+8%", "地下探索", "g_l_ore2"),
                        n("g_l_dur1", "道具愛護", "ツール耐久消費軽減+18%", "ツール保全", "g_l_ore2", "g_l_tunnel1"),
                        n("g_l_mine_xp", "地脈の知識", "採掘生活XP+20% / 鉱石追加+8%", "生活XP", "g_l_tunnel1"),
                        n("g_l_bedrock", "深層掘削術", "採掘速度+16% / 鉱石追加+12%", "鉱石大量採取", "g_l_torch", "g_l_dur1", "g_l_mine_xp"),
                        k("ks_deep_vein", "深層鉱脈の覇者", "鉱石追加ドロップ+35% / 採掘急上昇(+35%)", "ツール追加耐久消費+30%", "鉱石大量採取", "g_l_torch", "g_l_bedrock"),
                        k("ks_stone_eater", "岩盤粉砕者", "石系高速採掘(+30%) / 満腹軽減+30%", "生活移動速度-6%", "大規模掘削", "g_l_mine_xp", "g_l_bedrock")));

        addRadialBranch(
                l,
                LIFE_TREE_ID,
                Pool.LIFE,
                "伐採・開拓",
                "#84CC16",
                -30.0,
                LIFE_R,
                LIFE_DA,
                List.of(
                        m("g_l_wood1", "森人の斧", "原木・苗木追加ドロップ+12%", "伐採", LIFE_CORE_ID),
                        m("g_l_dig1", "開拓者のシャベル", "土・砂・砂利掘削速度+12%", "整地", "g_l_wood1"),
                        m("g_l_wood2", "巨木見立て", "原木・苗木追加ドロップ+15%", "伐採", "g_l_dig1"),
                        m("g_l_dig2", "整地の知恵", "土・砂・砂利掘削速度+14%", "整地", "g_l_dig1"),
                        m("g_l_axe_save", "刃こぼれ防止", "ツール耐久消費軽減+12%", "ツール保全", "g_l_wood2", "g_l_mine_dur0"),
                        m("g_l_pioneer_food", "野営の食事", "満腹消費軽減+12%", "長期開拓", "g_l_dig2"),
                        n("g_l_timber_pro", "木こりの極意", "原木追加+20% / 採掘速度+10%", "伐採", "g_l_axe_save"),
                        n("g_l_spade_pro", "大地整形術", "掘削速度+20% / ツール耐久軽減+10%", "整地", "g_l_axe_save", "g_l_pioneer_food"),
                        n("g_l_forest_xp", "森林生態学", "伐採開拓XP+22% / 原木追加+10%", "生活XP", "g_l_pioneer_food"),
                        n("g_l_frontier", "開拓領主の技", "掘削速度+18% / 満腹軽減+12% / 生活移動+6%", "大規模開拓", "g_l_timber_pro", "g_l_spade_pro", "g_l_forest_xp"),
                        k("ks_timber_king", "森羅の伐採王", "原木/苗木+50%＆伐採高速(+30%)", "ツール追加耐久消費+25%", "植林・伐採", "g_l_timber_pro", "g_l_frontier"),
                        k("ks_terra_shaper", "大地開拓者", "土/砂/砂利高速掘削(+35%)＆満腹軽減+30%", "生活移動速度-5%", "整地・土木", "g_l_forest_xp", "g_l_frontier")));

        addRadialBranch(
                l,
                LIFE_TREE_ID,
                Pool.LIFE,
                "農業・収穫",
                "#22C55E",
                30.0,
                LIFE_R,
                LIFE_DA,
                List.of(
                        m("g_l_crop1", "肥沃の恵み", "作物追加収穫+12%", "農業", LIFE_CORE_ID),
                        m("g_l_food1", "節制の知恵", "満腹消費軽減+12%", "生活持続", "g_l_crop1"),
                        m("g_l_crop_heal1", "野草の癒やし", "収穫時HP回復+0.8", "農業回復", "g_l_food1"),
                        m("g_l_crop3", "種まきの熟練", "作物追加収穫+14%", "農業", "g_l_food1"),
                        m("g_l_soil_care", "輪作の知恵", "満腹軽減+10% / 生活XP+8%", "農作業", "g_l_crop_heal1", "g_l_pioneer_food"),
                        m("g_l_seed_luck", "実りの選別", "作物追加収穫+14% / 収穫時HP回復+0.5", "農業", "g_l_crop3"),
                        n("g_l_crop2", "豊作の祈り", "作物追加収穫+18% / 満腹軽減+8%", "農業", "g_l_soil_care"),
                        n("g_l_farm_xp", "自然調和", "農漁生活XP獲得+22%", "生活XP", "g_l_soil_care", "g_l_seed_luck"),
                        n("g_l_green_blessing", "大地の息吹", "収穫時HP回復+1.2 / 作物追加+15%", "農業回復", "g_l_seed_luck"),
                        n("g_l_bountiful", "黄金の穂波", "作物追加収穫+22% / 生活XP+15%", "大規模農場", "g_l_crop2", "g_l_farm_xp", "g_l_green_blessing"),
                        k("ks_harvest_lord", "大地の豊穣", "作物収穫+50% / 自動種再植え", "生活移動速度-6%", "大規模農場", "g_l_crop2", "g_l_bountiful"),
                        k("ks_nature_grace", "自然の恩寵", "収穫時HP回復(+2.0)＆追加経験値+40%", "生活時攻撃力-20%", "農業 / 経験値育成", "g_l_green_blessing", "g_l_bountiful")));

        addRadialBranch(
                l,
                LIFE_TREE_ID,
                Pool.LIFE,
                "釣り・海洋",
                "#06B6D4",
                90.0,
                LIFE_R,
                LIFE_DA,
                List.of(
                        m("g_l_fish1", "太公望の勘", "釣り報酬・経験値+15%", "釣り", LIFE_CORE_ID),
                        m("g_l_swim1", "潮乗りの泳法", "水中移動・泳速+12%", "水中移動", "g_l_fish1"),
                        m("g_l_fish2", "撒き餌の工夫", "釣り報酬+16%", "釣り", "g_l_swim1"),
                        m("g_l_swim2", "海流の脚", "泳速+14% / 水中採掘+6%", "海底作業", "g_l_swim1"),
                        m("g_l_tide1", "潮見の知恵", "釣り報酬+12% / 満腹軽減+8%", "釣り", "g_l_fish2", "g_l_seed_luck"),
                        m("g_l_coral_eye", "潮風の網繕い", "ツール耐久軽減+12%", "釣竿保全", "g_l_swim2"),
                        n("g_l_aqua", "水神の加護", "釣り報酬+15% / ツール耐久軽減+10%", "漁業", "g_l_tide1"),
                        n("g_l_ocean_xp", "海図の記録", "海洋生活XP+22% / 釣り報酬+12%", "生活XP", "g_l_tide1", "g_l_coral_eye"),
                        n("g_l_gill", "深海の眼差し", "泳速+18% / 暗視付与", "海底探索", "g_l_coral_eye"),
                        n("g_l_leviathan_rod", "龍宮の釣竿", "釣り報酬+24% / ツール耐久軽減+14%", "大物釣り", "g_l_aqua", "g_l_ocean_xp", "g_l_gill"),
                        k("ks_sea_blessing", "海神の釣り師", "釣り報酬・経験値+60% / 常時水中呼吸", "ダッシュ満腹消費増(+25%)", "釣り / 水中作業", "g_l_aqua", "g_l_leviathan_rod"),
                        k("ks_abyss_diver", "深海潜水士", "常時水中採掘(+30%)＆暗視＆泳速+35%", "陸上生活移動速度-6%", "海底採掘・探索", "g_l_gill", "g_l_leviathan_rod")));

        addRadialBranch(
                l,
                LIFE_TREE_ID,
                Pool.LIFE,
                "建築・高所",
                "#38BDF8",
                150.0,
                LIFE_R,
                LIFE_DA,
                List.of(
                        m("g_l_reach1", "建築家の手", "ブロックリーチ+0.6m", "建築", LIFE_CORE_ID),
                        m("g_l_fall1", "軽やかな着地", "落下ダメージ軽減+20%", "高所作業", "g_l_reach1"),
                        m("g_l_reach2", "匠の伸縮", "ブロックリーチ+0.9m", "建築", "g_l_fall1"),
                        m("g_l_build_spd1", "足場歩き", "生活移動速度+6% / リーチ+0.4m", "建築", "g_l_fall1"),
                        m("g_l_scaffold1", "組足場の知恵", "段差アシスト+0.4 / 落下軽減+10%", "高所建築", "g_l_reach2", "g_l_coral_eye"),
                        m("g_l_craft_xp", "設計図の記録", "建築生活XP+14%", "生活XP", "g_l_build_spd1"),
                        n("g_l_reach3", "巨匠の腕", "ブロックリーチ+1.2m", "遠距離建築", "g_l_scaffold1"),
                        n("g_l_feather_build", "風乗りの足場", "落下軽減+25% / 跳躍強化", "高所安全", "g_l_scaffold1", "g_l_craft_xp"),
                        n("g_l_mason_xp", "石工棟梁", "建築探索XP+20% / ツール耐久軽減+12%", "建築XP", "g_l_craft_xp"),
                        n("g_l_spire_hand", "尖塔の設計者", "ブロックリーチ+1.2m / 段差アシスト+0.5", "巨大建築", "g_l_reach3", "g_l_feather_build", "g_l_mason_xp"),
                        k("ks_sky_architect", "天空の建築家", "ブロックリーチ+2.2m / 落下ダメージ-60%", "生活モード被ダメージ+20%", "高所建築", "g_l_reach3", "g_l_spire_hand"),
                        k("ks_scaffold_master", "立体足場の巨匠", "ブロックリーチ+1.8m＆段差+1.0＆落下半減(+50%)", "生活満腹消費増(+22%)", "立体建築 / 段差踏破", "g_l_mason_xp", "g_l_spire_hand")));

        addRadialBranch(
                l,
                LIFE_TREE_ID,
                Pool.LIFE,
                "探索・旅運",
                "#EAB308",
                -150.0,
                LIFE_R,
                LIFE_DA,
                List.of(
                        m("g_l_spd1", "旅人の歩法", "生活移動速度+8%", "移動・探索", LIFE_CORE_ID),
                        m("g_l_step", "踏破の脚", "段差アシスト+0.4 / 落下軽減+15%", "探索", "g_l_spd1"),
                        m("g_l_trail1", "街道の早駆け", "生活移動速度+8%", "遠征", "g_l_step"),
                        m("g_l_luck1", "トレジャーハンターの勘", "探索生活XP+14% / 鉱石追加+6%", "探索幸運", "g_l_step"),
                        m("g_l_stride2", "軽装の旅支度", "満腹消費軽減+12% / 移動+5%", "長距離移動", "g_l_trail1", "g_l_craft_xp"),
                        m("g_l_lantern", "旅人の灯火", "暗視付与 / 落下軽減+12%", "洞窟・夜間", "g_l_luck1"),
                        n("g_l_explore_xp", "開拓者の記録", "建築探索XP+20% / 生活移動+6%", "生活XP", "g_l_stride2"),
                        n("g_l_scout_sense", "財宝の嗅覚", "鉱石・作物・釣り幸運+12%", "採取幸運", "g_l_stride2", "g_l_lantern"),
                        n("g_l_marathon", "不疲れの旅路", "生活移動速度+12% / 満腹軽減+14%", "高速探索", "g_l_lantern"),
                        n("g_l_pathfinder", "世界踏破者", "生活XP+22% / 段差アシスト+0.5", "広域探索", "g_l_explore_xp", "g_l_scout_sense", "g_l_marathon"),
                        k("ks_wind_traveler", "韋駄天の旅人", "生活移動速度+22% / 跳躍力強化", "生活モード満腹消費増(+25%)", "高速移動 / 探索", "g_l_explore_xp", "g_l_pathfinder"),
                        k("ks_relic_seeker", "秘宝の探求者", "全生活XP+35%＆採取幸運+35%", "生活被ダメージ+15%", "全生活採取 / レベリング", "g_l_marathon", "g_l_pathfinder")));

        return l;
    }

    private static List<RuneNode> buildJobNodes(CombatJob job) {
        return switch (job) {
            case HUNTER -> buildHunterNodes();
            case WARRIOR -> buildWarriorNodes();
            case MAGE -> buildMageNodes();
            case ASSASSIN -> buildAssassinNodes();
            case PRIEST -> buildPriestNodes();
            case NECROMANCER -> buildNecromancerNodes();
        };
    }

    private static List<RuneNode> buildHunterNodes() {
        CombatJob j = CombatJob.HUNTER;
        String core = jobCoreId(j);
        List<RuneNode> n = new ArrayList<>(50);
        n.add(jobNode(core, j, "狩人の核", "#F59E0B", NodeTier.CORE, "ハンターの核", "ハンター専用ルーンの起点", "", "ハンター全スキル", 0, 0, 0.0, List.of()));

        addJobBranch(n, j, "狙撃・弾幕", "#F59E0B", -145.0, List.of(
                m("hunter_r_bow1", "疾風装填", "スキル与ダメ+10% / 詠唱+8%", "連射 / 炸裂矢", core),
                m("hunter_r_crit1", "鷹の目", "会心率+6% / 会心ダメ+12%", "狙撃会心", "hunter_r_bow1"),
                m("hunter_r_bow2", "高速引き絞り", "詠唱速度+10% / 通常攻撃+6%", "連射", "hunter_r_crit1"),
                m("hunter_r_aim1", "遠距離照準", "スキル射程+1.8m", "連射 / 百獣の斉射", "hunter_r_crit1"),
                m("hunter_r_arrow1", "貫通矢羽", "会心ダメージ+15%", "狙撃", "hunter_r_bow2"),
                m("hunter_r_focus1", "集中呼吸", "スキルCD短縮+6% / 攻撃時ソウル+1", "連射 / 雨", "hunter_r_aim1"),
                n("hunter_r_sniper", "精密狙撃", "スキル射程+3.0m / 会心ダメ+18%", "連射 / 百獣の斉射", "hunter_r_arrow1"),
                n("hunter_r_barrage", "弾幕展開", "スキルCD短縮+10% / ソウル獲得+15%", "連射 / ボルトの雨", "hunter_r_arrow1", "hunter_r_focus1"),
                n("hunter_r_volley", "矢嵐の構え", "必殺与ダメ+16% / 詠唱+10%", "百獣の斉射", "hunter_r_focus1"),
                n("hunter_r_deadly_bolt", "致命の剛矢", "会心率+8% / スキル与ダメ+12%", "狙撃 / 斉射", "hunter_r_sniper", "hunter_r_barrage", "hunter_r_volley"),
                k("hunter_ks_lone_sniper", "孤高の狙撃手", "8m以上の遠距離攻撃ダメ+38% / 射程+3.0m", "近距離(4m以内)与ダメ-18%", "連射 / 炸裂矢 / 百獣の斉射", "hunter_r_sniper", "hunter_r_deadly_bolt"),
                k("hunter_ks_storm_barrage", "嵐の弾幕", "連射・雨・斉射CD大幅短縮 / 詠唱+20%", "スキル消費ソウル+20%", "連射 / ボルトの雨 / 百獣の斉射", "hunter_r_volley", "hunter_r_deadly_bolt")));

        addJobBranch(n, j, "罠毒・処刑", "#22C55E", -35.0, List.of(
                m("hunter_r_trap1", "罠師の知恵", "罠・投網ダメ+14%", "罠 / 投網", core),
                m("hunter_r_mark1", "弱点看破", "印・弱体対象への与ダメ+12%", "狩人の印", "hunter_r_trap1"),
                m("hunter_r_toxin1", "毒針塗布", "属性ダメージ+10%", "罠 / ボルトの雨", "hunter_r_mark1"),
                m("hunter_r_snare1", "拘束強化", "属性反応ダメ+14%", "投網 / 罠", "hunter_r_mark1"),
                m("hunter_r_barbed", "返しの棘", "属性反応ダメ+15%", "罠 / 投網", "hunter_r_toxin1"),
                m("hunter_r_hunt_mark", "必殺の烙印", "会心率+5% / 消費ソウル-8%", "狩人の印", "hunter_r_snare1"),
                n("hunter_r_poison", "毒嵐の仕掛け", "属性ダメ+14% / 属性反応+20%", "罠 / ボルトの雨", "hunter_r_barbed"),
                n("hunter_r_execute", "追撃の烙印", "会心率+10% / ソウル獲得+10%", "狩人の印 / 炸裂矢", "hunter_r_barbed", "hunter_r_hunt_mark"),
                n("hunter_r_acid_net", "腐食の網", "反応範囲+1.0m / スキル範囲+0.8m", "投網 / ボルトの雨", "hunter_r_hunt_mark"),
                n("hunter_r_viper_master", "毒蛇の策士", "属性反応ICD-100ms / 反応時ソウル+3", "罠 / 投網 / ボルトの雨", "hunter_r_poison", "hunter_r_execute", "hunter_r_acid_net"),
                k("hunter_ks_trap_chain", "罠毒連鎖", "罠・投網・ボルトの雨与ダメ+42% / 範囲+1.5m", "通常攻撃ダメージ-15%", "罠 / 投網 / ボルトの雨", "hunter_r_poison", "hunter_r_viper_master"),
                k("hunter_ks_mark_reaper", "影狩の処刑人", "デバフ対象へのスキル与ダメ+35% / 反応+20%", "デバフ無しの敵への与ダメ-12%", "狩人の印 / 炸裂矢", "hunter_r_acid_net", "hunter_r_viper_master")));

        addJobBranch(n, j, "爆裂・矢雨", "#38BDF8", 35.0, List.of(
                m("hunter_r_soul1", "魂の奔流", "ソウル上限+20 / 属性ダメ+8%", "全スキル", core),
                m("hunter_r_blast1", "火薬矢じり", "炸裂矢・範囲ダメ+10%", "炸裂矢", "hunter_r_soul1"),
                m("hunter_r_rain1", "驟雨の矢筒", "スキル範囲+0.6m", "ボルトの雨", "hunter_r_blast1"),
                m("hunter_r_regen1", "狩人の瞑想", "ソウル自然回復+1.2/s", "連射 / 斉射", "hunter_r_blast1"),
                m("hunter_r_fuse", "遅延信管", "属性ダメ+12% / 範囲+0.6m", "炸裂矢", "hunter_r_rain1", "hunter_r_hunt_mark"),
                m("hunter_r_quiver1", "無限矢尻", "攻撃時ソウル+2", "連射", "hunter_r_regen1"),
                n("hunter_r_beast", "百獣の牙", "スキル与ダメ+14% / 重撃+15%", "炸裂矢 / 百獣の斉射", "hunter_r_fuse"),
                n("hunter_r_cluster", "散弾炸裂", "範囲+1.2m / 属性反応+16%", "炸裂矢 / ボルトの雨", "hunter_r_fuse", "hunter_r_quiver1"),
                n("hunter_r_spirit_bow", "霊弓の導き", "ソウル自然回復+1.8/s / 消費ソウル-10%", "全スキル", "hunter_r_quiver1"),
                n("hunter_r_thunder_rain", "雷雨の斉射", "必殺ダメ+18% / CD短縮+8%", "百獣の斉射 / ボルトの雨", "hunter_r_beast", "hunter_r_cluster", "hunter_r_spirit_bow"),
                k("hunter_ks_blast_artisan", "爆裂矢匠", "炸裂矢・百獣の斉射ダメ+42% / 範囲+2.0m", "連射・通常攻撃ダメ-18%", "炸裂矢 / 百獣の斉射", "hunter_r_beast", "hunter_r_thunder_rain"),
                k("hunter_ks_soul_quiver", "魂矢の無限筒", "攻撃時ソウル+3＆自然回復+3.0/s＆消費-15%", "会心ダメージ-20%", "連射 / ボルトの雨 / 百獣の斉射", "hunter_r_spirit_bow", "hunter_r_thunder_rain")));

        addJobBranch(n, j, "野性機動", "#EF4444", 145.0, List.of(
                m("hunter_r_agil1", "猟師の脚", "移動+8% / 回避CD-12%", "バックステップ", core),
                m("hunter_r_step1", "疾風離脱", "回避無敵+50ms", "バックステップ", "hunter_r_agil1"),
                m("hunter_r_wild1", "野性の牙", "全与ダメージ+8%", "全攻撃", "hunter_r_step1"),
                m("hunter_r_wind1", "森駆けの脚", "移動速度+8%", "機動力", "hunter_r_step1"),
                m("hunter_r_counter1", "跳弾返し", "ジャスト回避反撃+25%", "回避反撃", "hunter_r_wild1"),
                m("hunter_r_leap1", "瞬歩の構え", "回避CD-10% / 詠唱+8%", "バックステップ", "hunter_r_wind1", "hunter_r_arrow1"),
                n("hunter_r_evade", "影踏み", "ジャスト回避反撃+30% / 移動+6%", "バックステップ / 回避", "hunter_r_counter1"),
                n("hunter_r_predator_eye", "捕食者の嗅覚", "会心率+7% / ボスダメ+12%", "ボス戦", "hunter_r_counter1", "hunter_r_leap1"),
                n("hunter_r_gale_step", "疾風バックステップ", "回避無敵+80ms / CD短縮+8%", "バックステップ", "hunter_r_leap1"),
                n("hunter_r_apex_hunt", "孤狼の疾走", "移動+10% / スキル与ダメ+12%", "全スキル", "hunter_r_evade", "hunter_r_predator_eye", "hunter_r_gale_step"),
                k("hunter_ks_beast_roar", "野獣の咆哮", "バックステップ・炸裂矢・斉射ダメ+40% / 回避CD-20%", "被ダメージ+15%", "バックステップ / 炸裂矢 / 百獣の斉射", "hunter_r_evade", "hunter_r_apex_hunt"),
                k("hunter_ks_shadow_stalker", "影潜の猟犬", "ジャスト回避反撃+50% / 移動+14% / 無敵+100ms", "最大HP-18%", "バックステップ / 連射", "hunter_r_gale_step", "hunter_r_apex_hunt")));

        n.add(jobNode("hunter_c_apex", j, "狩人の極", "#F59E0B", NodeTier.NOTABLE, "万象の狩王", "スキル与ダメ+18% / 会心率+8% / 移動+8%", "", "ハンター全スキル", 2, 380, -90.0, List.of("hunter_r_focus1", "hunter_r_barbed")));
        return n;
    }

    private static List<RuneNode> buildWarriorNodes() {
        CombatJob j = CombatJob.WARRIOR;
        String core = jobCoreId(j);
        List<RuneNode> n = new ArrayList<>(50);
        n.add(jobNode(core, j, "戦士の核", "#EF4444", NodeTier.CORE, "ウォーリアーの核", "ウォーリアー専用ルーンの起点", "", "ウォーリアー全スキル", 0, 0, 0.0, List.of()));

        addJobBranch(n, j, "狂戦・烈火", "#EF4444", -145.0, List.of(
                m("warrior_r_atk1", "覇者の剛腕", "全与ダメージ+10%", "豪剣薙ぎ / 大地粉砕", core),
                m("warrior_r_heavy1", "砕岩の一撃", "重撃ダメ+16% / 通常3段目+12%", "重撃コンボ", "warrior_r_atk1"),
                m("warrior_r_burn1", "業火の刃", "属性ダメージ+10%", "豪剣薙ぎ / 大地粉砕", "warrior_r_heavy1"),
                m("warrior_r_rage1", "血気の鼓動", "通常攻撃+8% / 吸血+2%", "近接連撃", "warrior_r_heavy1"),
                m("warrior_r_slam_p1", "震天の槌", "スキル範囲+0.7m", "大地粉砕", "warrior_r_burn1"),
                m("warrior_r_crit_w1", "豪傑の会心", "会心率+5% / 会心ダメ+14%", "重撃", "warrior_r_rage1"),
                n("warrior_r_flame", "烈火の闘気", "属性ダメ+16% / 豪剣・粉砕ダメ+15%", "豪剣薙ぎ / 大地粉砕", "warrior_r_slam_p1"),
                n("warrior_r_frenzy", "血戦の渇望", "会心ダメ+22% / 吸血+3%", "旋風乱舞 / 重撃", "warrior_r_slam_p1", "warrior_r_crit_w1"),
                n("warrior_r_blazing_arc", "紅蓮斬波", "スキル与ダメ+14% / 反応ダメ+16%", "豪剣薙ぎ", "warrior_r_crit_w1"),
                n("warrior_r_inferno_heart", "燃え盛る闘魂", "全与ダメ+14% / 吸血+3%", "全攻撃", "warrior_r_flame", "warrior_r_frenzy", "warrior_r_blazing_arc"),
                k("warrior_ks_blood_berserk", "狂戦士の血潮", "HP60%以下で与ダメ+40% / 吸血+6%", "被ダメ+18% / シールド強度-25%", "豪剣薙ぎ / 旋風乱舞 / 天裂・覇王断", "warrior_r_flame", "warrior_r_inferno_heart"),
                k("warrior_ks_flame_breaker", "烈火破砕", "豪剣薙ぎ・大地粉砕・カウンターダメ+38% / 範囲+1.5m", "対象スキルCD延長(+1.5s)", "豪剣薙ぎ / 大地粉砕 / 破岩のカウンター", "warrior_r_blazing_arc", "warrior_r_inferno_heart")));

        addJobBranch(n, j, "鉄壁・号令", "#F59E0B", -35.0, List.of(
                m("warrior_r_hp1", "鋼の体躯", "最大HP+12%", "耐久", core),
                m("warrior_r_dr1", "不退転", "被ダメ軽減+8% / CC耐性+15%", "鉄壁の構え", "warrior_r_hp1"),
                m("warrior_r_guard1", "大盾の構え", "シールド強度+14%", "鉄壁の構え", "warrior_r_dr1"),
                m("warrior_r_shout1", "戦場の鼓舞", "CD短縮+6%", "覇者の咆哮", "warrior_r_dr1"),
                m("warrior_r_iron_skin", "鉄肌の護り", "最大HP+10% / 被ダメ軽減+5%", "耐久", "warrior_r_guard1"),
                m("warrior_r_command1", "将軍の威光", "スキル範囲+0.8m / 回復+10%", "覇者の咆哮", "warrior_r_shout1"),
                n("warrior_r_fort", "城壁の加護", "シールド強度+25% / 回復+12%", "鉄壁の構え / 破岩のカウンター", "warrior_r_iron_skin"),
                n("warrior_r_warcry", "戦意高揚", "CD短縮+10% / 範囲+1.0m", "覇者の咆哮 / 突撃突破", "warrior_r_iron_skin", "warrior_r_command1"),
                n("warrior_r_stalwart", "不動明王", "CC耐性+25% / 最大HP+14%", "前衛タンク", "warrior_r_command1"),
                n("warrior_r_bulwark", "金城湯池", "被ダメ軽減+10% / シールド強度+20%", "鉄壁の構え", "warrior_r_fort", "warrior_r_warcry", "warrior_r_stalwart"),
                k("warrior_ks_iron_fortress", "不動の要塞", "最大HP+30% / 被ダメ-24% / シールド+35%", "移動速度-15% / 回避CD+30%", "鉄壁の構え / 破岩のカウンター", "warrior_r_fort", "warrior_r_bulwark"),
                k("warrior_ks_war_banner", "戦神の号令", "覇者の咆哮・突撃・必殺ダメ+22%＆CD短縮", "通常攻撃ダメージ-15%", "覇者の咆哮 / 突撃突破 / 天裂・覇王断", "warrior_r_stalwart", "warrior_r_bulwark")));

        addJobBranch(n, j, "嵐刃・突撃", "#38BDF8", 35.0, List.of(
                m("warrior_r_spd1", "迅雷の歩法", "移動+8% / CD短縮+6%", "突撃突破", core),
                m("warrior_r_elem1", "闘気循環", "属性ダメ+10% / ソウル獲得+12%", "旋風乱舞", "warrior_r_spd1"),
                m("warrior_r_rush1", "疾風突進", "移動速度+8% / 詠唱+6%", "突撃突破", "warrior_r_elem1"),
                m("warrior_r_spark1", "雷纏の刃", "攻撃時ソウル+1 / 属性ダメ+8%", "旋風乱舞", "warrior_r_elem1"),
                m("warrior_r_gale1", "旋風加速", "CD短縮+8%", "旋風乱舞", "warrior_r_rush1", "warrior_r_command1"),
                m("warrior_r_surge1", "戦気充満", "ソウル自然回復+1.2/s", "全スキル", "warrior_r_spark1"),
                n("warrior_r_whirl", "嵐刃の舞", "旋風乱舞・突撃突破ダメ+20%", "旋風乱舞 / 突撃突破", "warrior_r_gale1"),
                n("warrior_r_bolt_dash", "迅雷の軌跡", "攻撃時ソウル+2 / 移動+8%", "突撃突破", "warrior_r_gale1", "warrior_r_surge1"),
                n("warrior_r_tempest", "雷嵐連撃", "スキル与ダメ+14% / CD短縮+8%", "旋風乱舞", "warrior_r_surge1"),
                n("warrior_r_sky_rend", "天翔の嵐剣", "属性ダメ+14% / 移動+10% / ソウル獲得+14%", "突撃突破 / 旋風乱舞", "warrior_r_whirl", "warrior_r_bolt_dash", "warrior_r_tempest"),
                k("warrior_ks_storm_blade", "嵐刃の闘神", "旋風乱舞・突撃突破・覇王断ダメ+35% / 移動+12%", "スキル消費ソウル+20%", "旋風乱舞 / 突撃突破 / 天裂・覇王断", "warrior_r_whirl", "warrior_r_sky_rend"),
                k("warrior_ks_thunder_charger", "雷迅突撃兵", "突撃突破・旋風乱舞CD-2.0s＆攻撃時ソウル+3", "鉄壁・カウンターダメ-20%", "突撃突破 / 旋風乱舞", "warrior_r_tempest", "warrior_r_sky_rend")));

        addJobBranch(n, j, "剛剣・覇王", "#A855F7", 145.0, List.of(
                m("warrior_r_parry1", "見切りの太刀", "回避無敵+40ms / 反撃+15%", "破岩のカウンター", core),
                m("warrior_r_might1", "覇王の片鱗", "必殺技与ダメ+12%", "天裂・覇王断", "warrior_r_parry1"),
                m("warrior_r_counter1", "岩砕きの返し", "ジャスト回避反撃+20%", "破岩のカウンター", "warrior_r_might1"),
                m("warrior_r_heavy2", "大剣の重み", "重撃ダメージ+14%", "重撃", "warrior_r_might1"),
                m("warrior_r_riposte", "鋼鉄の反撃", "シールド強度+15% / 反撃+20%", "破岩のカウンター", "warrior_r_counter1"),
                m("warrior_r_titan_grip", "両手覇剣", "リーチ+0.4m / 与ダメ+8%", "豪剣薙ぎ", "warrior_r_heavy2", "warrior_r_slam_p1"),
                n("warrior_r_ult", "覇王の器", "スキル与ダメ+15% / ソウル上限+25", "天裂・覇王断", "warrior_r_riposte"),
                n("warrior_r_counter_pro", "泰山カウンター", "シールド強度+20% / 被ダメ軽減+8%", "破岩のカウンター / 鉄壁の構え", "warrior_r_riposte", "warrior_r_titan_grip"),
                n("warrior_r_overlord", "覇王断の極意", "必殺ダメ+22% / 会心ダメ+16%", "天裂・覇王断", "warrior_r_titan_grip"),
                n("warrior_r_crown", "王者の威厳", "全与ダメ+14% / ボスダメ+15%", "全攻撃 / 必殺", "warrior_r_ult", "warrior_r_counter_pro", "warrior_r_overlord"),
                k("warrior_ks_counter_titan", "反撃の巨象", "破岩のカウンターダメ+55% / シールド+30%", "移動速度-12%", "破岩のカウンター / 鉄壁の構え", "warrior_r_ult", "warrior_r_crown"),
                k("warrior_ks_supreme_cleaver", "覇王一刀両断", "天裂・覇王断・重撃与ダメ+45% / 必殺+30%", "スキル消費ソウル+25%", "天裂・覇王断 / 豪剣薙ぎ", "warrior_r_overlord", "warrior_r_crown")));

        n.add(jobNode("warrior_c_apex", j, "戦士の極", "#EF4444", NodeTier.NOTABLE, "戦神の武威", "全与ダメ+15% / 最大HP+12% / 吸血+3%", "", "ウォーリアー全スキル", 2, 380, -90.0, List.of("warrior_r_crit_w1", "warrior_r_iron_skin")));
        return n;
    }

    private static List<RuneNode> buildMageNodes() {
        CombatJob j = CombatJob.MAGE;
        String core = jobCoreId(j);
        List<RuneNode> n = new ArrayList<>(50);
        n.add(jobNode(core, j, "魔導の核", "#38BDF8", NodeTier.CORE, "メイジの核", "メイジ専用ルーンの起点", "", "メイジ全スキル", 0, 0, 0.0, List.of()));

        addJobBranch(n, j, "元素・星辰", "#38BDF8", -145.0, List.of(
                m("mage_r_elem1", "魔力純化", "属性ダメージ+12%", "紅蓮火球 / 連鎖雷撃", core),
                m("mage_r_react1", "元素増幅", "属性反応ダメージ+18%", "属性反応", "mage_r_elem1"),
                m("mage_r_orb1", "星屑の追尾", "スキル与ダメ+8%", "魔力追尾弾", "mage_r_react1"),
                m("mage_r_flare1", "元素共鳴陣", "属性反応ダメ+14%", "属性反応", "mage_r_react1"),
                m("mage_r_star1", "星辰の詠唱", "詠唱速度+10% / 射程+1.0m", "魔力追尾弾 / 星墜", "mage_r_orb1"),
                m("mage_r_focus1", "魔力収束", "属性ダメ+10% / 消費ソウル-6%", "全スキル", "mage_r_flare1"),
                n("mage_r_reactor", "炉心起動", "火球・連鎖雷撃ダメ+20% / 範囲+1.0m", "紅蓮火球 / 連鎖雷撃", "mage_r_star1"),
                n("mage_r_astral", "星辰の導き", "スキルダメ+16% / 詠唱速度+14%", "星墜・メテオストーム", "mage_r_star1", "mage_r_focus1"),
                n("mage_r_comet", "流星群の印", "必殺ダメ+20% / 会心率+6%", "星墜・メテオストーム", "mage_r_focus1"),
                n("mage_r_celestial", "天体魔導", "属性ダメ+14% / 反応ダメ+20%", "全スキル", "mage_r_reactor", "mage_r_astral", "mage_r_comet"),
                k("mage_ks_elem_reactor", "元素収束炉", "属性反応+55% / 火球・雷撃・重力ダメ+28%", "通常攻撃-25% / 消費ソウル+15%", "紅蓮火球 / 連鎖雷撃 / 重力崩壊", "mage_r_reactor", "mage_r_celestial"),
                k("mage_ks_astral_destroyer", "星辰の破壊者", "追尾弾・メテオストームダメ+42% / ソウル上限+35", "最大HP-20%", "魔力追尾弾 / 星墜・メテオストーム", "mage_r_comet", "mage_r_celestial")));

        addJobBranch(n, j, "聖域・氷雷", "#22C55E", -35.0, List.of(
                m("mage_r_heal1", "賢者の癒やし", "回復効果+14% / 最大HP+8%", "聖域の結界", core),
                m("mage_r_soul1", "大魔泉", "ソウル上限+25 / ソウル獲得+12%", "全スキル", "mage_r_heal1"),
                m("mage_r_ward1", "結界の障壁", "シールド強度+14%", "聖域の結界", "mage_r_soul1"),
                m("mage_r_chill1", "凍雷の息吹", "CD短縮+6% / 属性ダメ+8%", "氷結ノヴァ / 連鎖雷撃", "mage_r_soul1"),
                m("mage_r_bloom1", "聖なる泉脈", "回復効果+14% / ソウル自然回復+1.0/s", "聖域の結界", "mage_r_ward1"),
                m("mage_r_spark2", "雷氷の共振", "属性反応ダメ+16%", "氷結ノヴァ / 連鎖雷撃", "mage_r_chill1"),
                n("mage_r_sanc", "結界拡張", "回復効果+25% / シールド強度+18%", "聖域の結界", "mage_r_bloom1"),
                n("mage_r_frost", "氷雷調和", "CD短縮+10% / CC耐性+20%", "氷結ノヴァ / 連鎖雷撃", "mage_r_bloom1", "mage_r_spark2"),
                n("mage_r_lightning_arc", "双雷連鎖", "連鎖雷撃・氷結範囲+1.2m", "連鎖雷撃 / 氷結ノヴァ", "mage_r_spark2"),
                n("mage_r_aurora", "極光の賢者", "回復+18% / 属性反応+18% / 最大HP+10%", "聖域 / 氷結 / 雷撃", "mage_r_sanc", "mage_r_frost", "mage_r_lightning_arc"),
                k("mage_ks_grand_sanctuary", "大聖域の賢者", "回復+40% / 範囲+2.0m / シールド+25%", "スキル攻撃与ダメ-18%", "聖域の結界 / 氷結ノヴァ", "mage_r_sanc", "mage_r_aurora"),
                k("mage_ks_frost_thunder", "氷雷の術士", "氷結ノヴァ・連鎖雷撃ダメ+36%＆CD大幅短縮", "火球・重力崩壊ダメ-18%", "氷結ノヴァ / 連鎖雷撃", "mage_r_lightning_arc", "mage_r_aurora")));

        addJobBranch(n, j, "空間・詠唱", "#A855F7", 35.0, List.of(
                m("mage_r_cd1", "瞬刻詠唱", "スキルCD短縮+8%", "空間転移", core),
                m("mage_r_range1", "遠隔術式", "スキル射程+1.5m / 移動+6%", "空間転移 / 重力崩壊", "mage_r_cd1"),
                m("mage_r_mana_flow", "魔力の環流", "ソウル自然回復+1.2/s", "全スキル", "mage_r_range1"),
                m("mage_r_haste1", "高速展開", "詠唱速度+12%", "魔力追尾弾", "mage_r_range1"),
                m("mage_r_warp1", "亜空間歩法", "回避CD-12% / 移動+6%", "空間転移", "mage_r_mana_flow", "mage_r_spark2"),
                m("mage_r_echo1", "反響する呪文", "消費ソウル-10% / 攻撃時ソウル+1", "魔力追尾弾", "mage_r_haste1"),
                n("mage_r_blink", "次元跳躍", "詠唱速度+12% / CD短縮+8%", "空間転移 / 重力崩壊", "mage_r_warp1"),
                n("mage_r_void", "深淵重力", "属性ダメ+16% / 回避CD-12%", "重力崩壊", "mage_r_warp1", "mage_r_echo1"),
                n("mage_r_mana_well", "無限詠唱", "ソウル自然回復+1.8/s / ソウル上限+25", "魔力追尾弾", "mage_r_echo1"),
                n("mage_r_chrono", "時空魔導", "CD短縮+10% / 詠唱+14% / 射程+1.5m", "空間転移 / 追尾弾", "mage_r_blink", "mage_r_void", "mage_r_mana_well"),
                k("mage_ks_void_walker", "空間魔導師", "空間転移・重力崩壊CD大幅短縮＆範囲+2.0m / 回避CD-20%", "被ダメージ+16%", "空間転移 / 重力崩壊", "mage_r_blink", "mage_r_chrono"),
                k("mage_ks_arcane_font", "大魔力の泉", "ソウル自然回復+4.0/s＆詠唱+25%＆追尾弾+35%", "最大HP-22%", "魔力追尾弾 / 空間転移", "mage_r_mana_well", "mage_r_chrono")));

        addJobBranch(n, j, "紅蓮・重力", "#EF4444", 145.0, List.of(
                m("mage_r_fire1", "紅蓮の種火", "属性ダメージ+10%", "紅蓮火球", core),
                m("mage_r_grav1", "重圧の術式", "スキル範囲+0.7m", "重力崩壊", "mage_r_fire1"),
                m("mage_r_blast1", "爆炎拡大", "反応範囲+0.8m", "紅蓮火球", "mage_r_grav1"),
                m("mage_r_sing1", "事象の地平", "スキル与ダメ+10%", "重力崩壊", "mage_r_grav1"),
                m("mage_r_pyre1", "業火連爆", "会心ダメージ+16%", "紅蓮火球 / メテオ", "mage_r_blast1"),
                m("mage_r_crush1", "重力圧縮", "反応ICD短縮+70ms / 反応時ソウル+2", "重力崩壊 / 連鎖雷撃", "mage_r_sing1", "mage_r_star1"),
                n("mage_r_inferno", "紅蓮獄炎", "スキル与ダメ+16% / 属性ダメ+12%", "紅蓮火球 / メテオ", "mage_r_pyre1"),
                n("mage_r_collapse", "ブラックホール", "範囲+1.4m / 反応ダメ+18%", "重力崩壊", "mage_r_pyre1", "mage_r_crush1"),
                n("mage_r_apocalypse", "終末の星", "必殺ダメ+22% / 詠唱+10%", "星墜・メテオストーム", "mage_r_crush1"),
                n("mage_r_cataclysm", "天地崩壊", "属性ダメ+16% / 範囲+1.2m / 反応+20%", "火球 / 重力 / メテオ", "mage_r_inferno", "mage_r_collapse", "mage_r_apocalypse"),
                k("mage_ks_crimson_inferno", "紅蓮業火の賢者", "紅蓮火球・メテオストームダメ+42%＆範囲+1.8m", "氷結ノヴァ・聖域CD+2.0s", "紅蓮火球 / 星墜・メテオストーム", "mage_r_inferno", "mage_r_cataclysm"),
                k("mage_ks_singularity", "特異点の支配者", "重力崩壊ダメ+50%＆CD-2.0s＆反応ICD-180ms", "通常攻撃・追尾弾ダメ-20%", "重力崩壊 / 連鎖雷撃", "mage_r_apocalypse", "mage_r_cataclysm")));

        n.add(jobNode("mage_c_apex", j, "魔導の極", "#38BDF8", NodeTier.NOTABLE, "真理の魔導書", "属性ダメ+16% / スキルダメ+14% / CD短縮+8%", "", "メイジ全スキル", 2, 380, -90.0, List.of("mage_r_focus1", "mage_r_bloom1")));
        return n;
    }

    private static List<RuneNode> buildAssassinNodes() {
        CombatJob j = CombatJob.ASSASSIN;
        String core = jobCoreId(j);
        List<RuneNode> n = new ArrayList<>(50);
        n.add(jobNode(core, j, "影刃の核", "#A855F7", NodeTier.CORE, "アサシンの核", "アサシン専用ルーンの起点", "", "アサシン全スキル", 0, 0, 0.0, List.of()));

        addJobBranch(n, j, "劇毒・処刑", "#22C55E", -145.0, List.of(
                m("assassin_r_tox1", "毒腺調合", "属性ダメージ+12%", "猛毒の刃 / 毒刃起爆", core),
                m("assassin_r_crit1", "必殺の勘", "会心率+7% / 会心ダメ+14%", "処刑の一閃", "assassin_r_tox1"),
                m("assassin_r_bleed1", "腐食の刃", "属性反応ダメ+14%", "猛毒の刃 / 毒刃起爆", "assassin_r_crit1"),
                m("assassin_r_fin1", "とどめの一太刀", "会心ダメージ+16%", "処刑の一閃", "assassin_r_crit1"),
                m("assassin_r_toxin2", "致死毒液", "反応ICD短縮+60ms / 反応ダメ+12%", "毒刃起爆", "assassin_r_bleed1"),
                m("assassin_r_vital1", "急所穿ち", "会心率+6% / 通常攻撃+8%", "処刑の一閃", "assassin_r_fin1"),
                n("assassin_r_venom", "猛毒触媒", "毒刃・起爆ダメ+24% / 属性反応+20%", "猛毒の刃 / 毒刃起爆", "assassin_r_toxin2"),
                n("assassin_r_cull", "首狩の刃", "処刑・影歩ダメ+22% / 会心ダメ+18%", "処刑の一閃 / 無影・幻影斬", "assassin_r_toxin2", "assassin_r_vital1"),
                n("assassin_r_plague_edge", "毒爆連鎖", "範囲+1.0m / 反応時ソウル+3", "毒刃起爆", "assassin_r_vital1"),
                n("assassin_r_reaper_mark", "死神の宣告", "会心率+8% / 会心ダメ+22% / 反応+18%", "猛毒 / 処刑", "assassin_r_venom", "assassin_r_cull", "assassin_r_plague_edge"),
                k("assassin_ks_venom_alchemist", "劇毒の錬金術師", "猛毒の刃・毒刃起爆ダメ+45% / 反応+40%", "通常攻撃・会心ダメ-20%", "猛毒の刃 / 毒刃起爆", "assassin_r_venom", "assassin_r_reaper_mark"),
                k("assassin_ks_one_shot_shadow", "一撃必殺の影", "処刑の一閃・無影幻影斬ダメ+40% / 会心ダメ+35%", "通常スキルCD延長(+1.5s)", "処刑の一閃 / 無影・幻影斬", "assassin_r_plague_edge", "assassin_r_reaper_mark")));

        addJobBranch(n, j, "千刃・霧隠", "#38BDF8", -35.0, List.of(
                m("assassin_r_spd1", "疾風連撃", "移動+9% / 通常3段目+12%", "千刃乱舞", core),
                m("assassin_r_dodge1", "影隠れ", "回避CD-12% / 回避無敵+50ms", "煙幕隠身", "assassin_r_spd1"),
                m("assassin_r_combo1", "音速斬り", "通常3段目+14% / 詠唱+8%", "千刃乱舞", "assassin_r_dodge1"),
                m("assassin_r_smoke1", "濃霧の帳", "回避CD-10% / 移動+6%", "煙幕隠身", "assassin_r_dodge1"),
                m("assassin_r_volt1", "帯電の刃", "属性ダメ+12% / 攻撃時ソウル+1", "千刃乱舞", "assassin_r_combo1"),
                m("assassin_r_veil1", "幻影歩法", "回避無敵+60ms / 消費ソウル-8%", "煙幕隠身", "assassin_r_smoke1"),
                n("assassin_r_flurry", "雷閃連刃", "千刃乱舞・手裏剣ダメ+20% / CD短縮+10%", "千刃乱舞 / 影手裏剣", "assassin_r_volt1"),
                n("assassin_r_mist", "濃霧幻歩", "ジャスト回避無敵+80ms / ソウル獲得+15%", "煙幕隠身 / 無影・幻影斬", "assassin_r_volt1", "assassin_r_veil1"),
                n("assassin_r_lightning_cut", "迅雷斬", "移動+10% / CD短縮+8%", "千刃乱舞", "assassin_r_veil1"),
                n("assassin_r_phantom_step", "無影疾走", "回避CD-14% / ジャスト回避反撃+30%", "煙幕隠身 / 幻影斬", "assassin_r_flurry", "assassin_r_mist", "assassin_r_lightning_cut"),
                k("assassin_ks_thousand_thunder", "千刃雷光", "千刃乱舞・影手裏剣ダメ+38% / CD短縮+14%", "処刑・重撃ダメ-15%", "千刃乱舞 / 影手裏剣", "assassin_r_flurry", "assassin_r_phantom_step"),
                k("assassin_ks_mist_phantom", "霧隠の幻影", "煙幕・幻影斬CD大幅短縮 / 回避CD-28% / 移動+12%", "最大HP-22%", "煙幕隠身 / 無影・幻影斬", "assassin_r_lightning_cut", "assassin_r_phantom_step")));

        addJobBranch(n, j, "手裏剣・疾風", "#F97316", 35.0, List.of(
                m("assassin_r_star1", "影手裏剣術", "スキル射程+1.5m", "影手裏剣", core),
                m("assassin_r_fan1", "扇状投擲", "スキル与ダメ+10%", "影手裏剣", "assassin_r_star1"),
                m("assassin_r_kunai1", "連投の手捌き", "詠唱速度+10% / CD短縮+5%", "影手裏剣", "assassin_r_fan1"),
                m("assassin_r_ult_s1", "幻影の芽", "必殺ダメ+14%", "無影・幻影斬", "assassin_r_fan1"),
                m("assassin_r_ricochet", "跳躍影刃", "範囲+1.0m / 会心率+5%", "影手裏剣 / 千刃乱舞", "assassin_r_kunai1", "assassin_r_veil1"),
                m("assassin_r_mirage1", "残像の太刀", "回避無敵+50ms / 攻撃時ソウル+2", "無影・幻影斬", "assassin_r_ult_s1"),
                n("assassin_r_shuriken_pro", "万華鏡手裏剣", "スキル与ダメ+16% / 射程+2.0m", "影手裏剣", "assassin_r_ricochet"),
                n("assassin_r_gale_blade", "疾風連閃", "CD短縮+10% / 移動+8%", "千刃乱舞 / 影手裏剣", "assassin_r_ricochet", "assassin_r_mirage1"),
                n("assassin_r_ult_edge", "夢幻の極み", "必殺ダメ+20% / ソウル上限+25", "無影・幻影斬", "assassin_r_mirage1"),
                n("assassin_r_eclipse", "月食の刃", "会心ダメ+22% / スキル与ダメ+14%", "影手裏剣 / 無影・幻影斬", "assassin_r_shuriken_pro", "assassin_r_gale_blade", "assassin_r_ult_edge"),
                k("assassin_ks_shuriken_storm", "万刃手裏剣", "影手裏剣ダメ+55%＆CD-1.8s＆範囲+1.5m", "処刑の一閃ダメ-20%", "影手裏剣 / 千刃乱舞", "assassin_r_shuriken_pro", "assassin_r_eclipse"),
                k("assassin_ks_phantom_blade", "無影幻剣", "無影・幻影斬ダメ+45%＆必殺+25%＆無敵+100ms", "スキル消費ソウル+20%", "無影・幻影斬 / 煙幕隠身", "assassin_r_ult_edge", "assassin_r_eclipse")));

        addJobBranch(n, j, "深淵・背後", "#A855F7", 145.0, List.of(
                m("assassin_r_dark1", "深淵の闇", "属性ダメ+12%", "影歩・背後襲撃", core),
                m("assassin_r_back1", "背刺の極意", "背後攻撃ダメージ+16%", "影歩・背後襲撃", "assassin_r_dark1"),
                m("assassin_r_stalk1", "暗闇の歩み", "背後攻撃+14%", "影歩・背後襲撃", "assassin_r_back1"),
                m("assassin_r_drain1", "血吸う影", "吸血+2.5%", "影歩・背後襲撃", "assassin_r_back1"),
                m("assassin_r_soul_b1", "影魂の収穫", "攻撃時ソウル+2 / ソウル獲得+10%", "千刃乱舞", "assassin_r_stalk1"),
                m("assassin_r_night1", "夜陰の暗殺", "夜間・アンデッドダメ+14% / 会心率+5%", "影歩・背後襲撃", "assassin_r_drain1", "assassin_r_bleed1"),
                n("assassin_r_shadow", "影渡り", "影歩・背後襲撃ダメ+22% / 消費ソウル-12%", "影歩・背後襲撃", "assassin_r_soul_b1"),
                n("assassin_r_ambush", "夜襲の牙", "背後攻撃+20% / 吸血+4%", "影歩 / 処刑の一閃", "assassin_r_soul_b1", "assassin_r_night1"),
                n("assassin_r_abyss_soul", "深淵の渇望", "ソウル自然回復+1.6/s / 会心率+6%", "影歩・背後襲撃", "assassin_r_night1"),
                n("assassin_r_executioner", "闇夜の死神", "背後攻撃+22% / ボスダメ+15%", "影歩 / 処刑の一閃", "assassin_r_shadow", "assassin_r_ambush", "assassin_r_abyss_soul"),
                k("assassin_ks_abyss_backstab", "深淵の暗殺者", "影歩・処刑ダメ+45% / 背後攻撃+35%", "正面通常攻撃・基礎ダメ-15%", "影歩・背後襲撃 / 処刑の一閃", "assassin_r_shadow", "assassin_r_executioner"),
                k("assassin_ks_soul_reaver", "魂刈りの暗殺者", "攻撃時ソウル+3＆背後攻撃+30%＆会心率+10%", "被ダメージ+15%", "影歩・背後襲撃 / 千刃乱舞", "assassin_r_abyss_soul", "assassin_r_executioner")));

        n.add(jobNode("assassin_c_apex", j, "影刃の極", "#A855F7", NodeTier.NOTABLE, "夜天の極刃", "会心率+8% / 会心ダメ+22% / 移動+10%", "", "アサシン全スキル", 2, 380, -90.0, List.of("assassin_r_vital1", "assassin_r_volt1")));
        return n;
    }

    private static List<RuneNode> buildPriestNodes() {
        CombatJob j = CombatJob.PRIEST;
        String core = jobCoreId(j);
        List<RuneNode> n = new ArrayList<>(50);
        n.add(jobNode(core, j, "聖光の核", "#F59E0B", NodeTier.CORE, "プリーストの核", "プリースト専用ルーンの起点", "", "プリースト全スキル", 0, 0, 0.0, List.of()));

        addJobBranch(n, j, "審判・天啓", "#F59E0B", -145.0, List.of(
                m("priest_r_smite1", "断罪の光", "属性ダメージ+12%", "天罰の閃光 / 聖槍", core),
                m("priest_r_cd1", "祈りの詠唱", "CD短縮+8% / 詠唱速度+10%", "戦女神の祝福", "priest_r_smite1"),
                m("priest_r_radiance", "光の裁き", "スキル与ダメ+10%", "天罰の閃光", "priest_r_cd1"),
                m("priest_r_holy_crit", "審判の閃き", "会心率+5% / 会心ダメ+12%", "聖槍ジャッジメント", "priest_r_cd1"),
                m("priest_r_undead1", "退魔の聖光", "夜間・アンデッドダメ+16%", "天罰の閃光", "priest_r_radiance"),
                m("priest_r_reach_p1", "天光照射", "スキル射程+1.5m", "聖槍ジャッジメント", "priest_r_holy_crit"),
                n("priest_r_judge", "聖罰の槍", "閃光・聖槍ダメ+22% / 会心率+6%", "天罰の閃光 / 聖槍ジャッジメント", "priest_r_undead1"),
                n("priest_r_conduit", "天光伝導", "ソウル上限+25 / スキル射程+1.5m", "戦女神の祝福 / 浄化の波動", "priest_r_undead1", "priest_r_reach_p1"),
                n("priest_r_wrath", "聖罰の雷", "属性ダメ+15% / 反応ダメ+16%", "天罰の閃光", "priest_r_reach_p1"),
                n("priest_r_zealot", "異端審問の誓", "スキル与ダメ+16% / 会心ダメ+18%", "閃光 / 聖槍 / セラフィム", "priest_r_judge", "priest_r_conduit", "priest_r_wrath"),
                k("priest_ks_inquisitor", "審判の異端審問官", "閃光・聖槍・セラフィム与ダメ+45% / 会心率+10%", "回復効果-35%", "天罰の閃光 / 聖槍ジャッジメント / 天光・セラフィム降臨", "priest_r_judge", "priest_r_zealot"),
                k("priest_ks_divine_conduit", "天啓の導き手", "祝福・浄化CD大幅短縮＆範囲+2.5m / 詠唱+20%", "スキル消費ソウル+20%", "戦女神の祝福 / 浄化の波動", "priest_r_wrath", "priest_r_zealot")));

        addJobBranch(n, j, "慈愛・生命", "#22C55E", -35.0, List.of(
                m("priest_r_heal1", "慈悲の手", "回復効果+14%", "癒やしの光", core),
                m("priest_r_bloom1", "聖泉の湧出", "ソウル獲得+14% / 回復効果+8%", "生命の祈り", "priest_r_heal1"),
                m("priest_r_grace1", "慈愛の息吹", "回復効果+12%", "癒やしの光", "priest_r_bloom1"),
                m("priest_r_vital1", "生命の鼓動", "最大HP+10%", "生命の祈り", "priest_r_bloom1"),
                m("priest_r_pure1", "清浄なる祈り", "CC耐性+18% / 回復+10%", "浄化の波動", "priest_r_grace1"),
                m("priest_r_spring1", "癒やしの泉", "ソウル自然回復+1.2/s", "生命の祈り", "priest_r_vital1"),
                n("priest_r_mercy", "聖母の祝福", "回復効果+22% / シールド強度+15%", "癒やしの光 / 天光・セラフィム降臨", "priest_r_pure1"),
                n("priest_r_life", "生命の樹", "最大HP+10% / 回復+15% / CC耐性+15%", "生命の祈り / 浄化の波動", "priest_r_pure1", "priest_r_spring1"),
                n("priest_r_sanctum", "祝福の輪", "範囲+1.4m / CD短縮+8%", "生命の祈り / 癒やしの光", "priest_r_spring1"),
                n("priest_r_saint_heart", "聖女の祈願", "回復効果+22% / シールド+18% / CC耐性+15%", "全回復スキル", "priest_r_mercy", "priest_r_life", "priest_r_sanctum"),
                k("priest_ks_absolute_mercy", "慈愛の絶対守護", "回復効果+45% / シールド強度+30%", "攻撃与ダメ-25%", "癒やしの光 / 聖盾イージス / 天光・セラフィム降臨", "priest_r_mercy", "priest_r_saint_heart"),
                k("priest_ks_life_saint", "生命の聖女", "生命の祈り・癒やしCD大幅短縮 / 回復+30% / CC耐性+30%", "移動速度-10%", "生命の祈り / 癒やしの光", "priest_r_sanctum", "priest_r_saint_heart")));

        addJobBranch(n, j, "聖光・賛歌", "#A855F7", 35.0, List.of(
                m("priest_r_hymn1", "聖歌の響き", "ソウル自然回復+1.2/s", "戦女神の祝福", core),
                m("priest_r_wave1", "清めの光波", "範囲+0.8m / 詠唱+8%", "浄化の波動", "priest_r_hymn1"),
                m("priest_r_choir1", "天上の合唱", "必殺ダメ+14%", "天光・セラフィム降臨", "priest_r_wave1"),
                m("priest_r_holy_flame", "浄化の炎", "属性ダメ+12%", "浄化の波動 / 天罰の閃光", "priest_r_wave1"),
                m("priest_r_mana_p1", "聖なる泉", "消費ソウル-12% / ソウル上限+15", "全スキル", "priest_r_choir1", "priest_r_spring1"),
                m("priest_r_flare_p1", "破邪の聖炎", "属性反応ダメ+18%", "浄化の波動", "priest_r_holy_flame"),
                n("priest_r_seraph1", "熾天使の羽", "必殺ダメ+20% / 回復+14%", "天光・セラフィム降臨", "priest_r_mana_p1"),
                n("priest_r_purify_pro", "聖炎の波動", "スキル与ダメ+16% / CD短縮+10%", "浄化の波動 / 天罰の閃光", "priest_r_mana_p1", "priest_r_flare_p1"),
                n("priest_r_divine_song", "神聖賛歌", "ソウル自然回復+1.8/s / 詠唱+14%", "戦女神の祝福", "priest_r_flare_p1"),
                n("priest_r_ascension", "天光降臨", "必殺ダメ+18% / ソウル獲得+15%", "天光・セラフィム降臨", "priest_r_seraph1", "priest_r_purify_pro", "priest_r_divine_song"),
                k("priest_ks_seraph_choir", "熾天使の聖歌", "ソウル自然回復+4.0/s＆必殺ダメ+40%", "通常攻撃ダメージ-20%", "天光・セラフィム降臨 / 戦女神の祝福", "priest_r_seraph1", "priest_r_ascension"),
                k("priest_ks_purifying_flame", "浄化の聖炎", "浄化の波動・天罰の閃光ダメ+48%＆CD-2.0s", "シールド強度-25%", "浄化の波動 / 天罰の閃光", "priest_r_divine_song", "priest_r_ascension")));

        addJobBranch(n, j, "聖盾・守護", "#38BDF8", 145.0, List.of(
                m("priest_r_hp1", "聖騎士の誓い", "最大HP+10% / 被ダメ軽減+6%", "聖盾イージス", core),
                m("priest_r_aegis1", "光壁展開", "シールド強度+15% / CC耐性+15%", "聖盾イージス", "priest_r_hp1"),
                m("priest_r_bastion1", "聖なる盾", "シールド強度+14%", "聖盾イージス", "priest_r_aegis1"),
                m("priest_r_guard_p1", "重装の祈り", "被ダメージ軽減+6%", "聖盾イージス", "priest_r_aegis1"),
                m("priest_r_lance1", "守護者の槍", "スキル与ダメ+10%", "聖槍ジャッジメント", "priest_r_bastion1"),
                m("priest_r_vanguard1", "不屈の信仰", "最大HP+12% / 回復+10%", "聖盾イージス", "priest_r_guard_p1", "priest_r_radiance"),
                n("priest_r_shield", "イージス強化", "シールド強度+20% / 被ダメ軽減+8%", "聖盾イージス / 浄化の波動", "priest_r_lance1"),
                n("priest_r_knight", "聖槍の護衛", "最大HP+14% / 聖槍ダメ+15%", "聖槍ジャッジメント", "priest_r_lance1", "priest_r_vanguard1"),
                n("priest_r_templar", "神殿騎士の壁", "CC耐性+22% / ノックバック耐性", "聖盾イージス", "priest_r_vanguard1"),
                n("priest_r_fortress_p", "暁光の城壁", "最大HP+16% / シールド強度+22% / 被ダメ-6%", "聖盾イージス / 浄化の波動", "priest_r_shield", "priest_r_knight", "priest_r_templar"),
                k("priest_ks_aegis_knight", "聖盾の守護騎士", "イージス強度+40% / 被ダメ-18% / 聖槍ダメ+25%", "移動速度-12% / 回避CD+25%", "聖盾イージス / 聖槍ジャッジメント", "priest_r_shield", "priest_r_fortress_p"),
                k("priest_ks_dawn_warden", "暁光の守護者", "聖盾イージス・浄化強化＆最大HP+25%＆回復+20%", "スキル攻撃与ダメ-20%", "聖盾イージス / 浄化の波動", "priest_r_templar", "priest_r_fortress_p")));

        n.add(jobNode("priest_c_apex", j, "聖光の極", "#F59E0B", NodeTier.NOTABLE, "聖光の頂点", "回復効果+18% / CD短縮+10% / ソウル上限+25", "", "プリースト全スキル", 2, 380, -90.0, List.of("priest_r_reach_p1", "priest_r_pure1")));
        return n;
    }

    private static List<RuneNode> buildNecromancerNodes() {
        CombatJob j = CombatJob.NECROMANCER;
        String core = jobCoreId(j);
        List<RuneNode> n = new ArrayList<>(50);
        n.add(jobNode(core, j, "冥界の核", "#A855F7", NodeTier.CORE, "ネクロマンサーの核", "ネクロマンサー専用ルーンの起点", "", "ネクロマンサー全スキル", 0, 0, 0.0, List.of()));

        addJobBranch(n, j, "死霊軍団・魂喰", "#A855F7", -145.0, List.of(
                m("necro_r_minion1", "冥界の統率", "スキル与ダメ+10% / ミニオン連携強化", "死霊召喚 / 冥界・死霊王降臨", core),
                m("necro_r_soul1", "魂魄の器", "ソウル上限+25 / ソウル獲得+15%", "魂魄吸収", "necro_r_minion1"),
                m("necro_r_march1", "亡者の行進", "CD短縮+6% / スキルダメ+8%", "死霊召喚", "necro_r_soul1"),
                m("necro_r_siphon1", "生気吸収", "回復効果+12%", "魂魄吸収", "necro_r_soul1"),
                m("necro_r_horde1", "死霊の軍勢", "スキル与ダメ+12%", "死霊召喚 / 死霊王", "necro_r_march1"),
                m("necro_r_feast1", "魂の饗宴", "攻撃時ソウル+2 / 吸血+2.5%", "魂魄吸収", "necro_r_siphon1"),
                n("necro_r_legion", "死霊行進", "死霊王・召喚ダメ+20% / CD短縮+12%", "死霊召喚 / 冥界・死霊王降臨", "necro_r_horde1"),
                n("necro_r_devour", "魂の捕食", "魂魄吸収ダメ+16% / 回復+22%", "魂魄吸収", "necro_r_horde1", "necro_r_feast1"),
                n("necro_r_soul_pact", "冥界の契約", "ソウル上限+30 / 消費ソウル-10%", "冥界・死霊王降臨", "necro_r_feast1"),
                n("necro_r_lich_king", "不死王の玉座", "必殺ダメ+20% / ソウル獲得+15%", "冥界・死霊王降臨", "necro_r_legion", "necro_r_devour", "necro_r_soul_pact"),
                kx("necromancer_ks_legion_lord", "死霊軍団の覇王", "召喚上限4→6体 / 死霊起爆時ミニオン温存", "自身の単体攻撃・通常ダメ-20%", "死霊召喚 / 死霊起爆 / 冥界・死霊王降臨", "necro_summon_doctrine", "necro_r_legion", "necro_r_lich_king"),
                k("necromancer_ks_soul_devourer", "魂喰いの不死王", "魂魄吸収・死霊王ダメ+35% / 吸血+6% / ソウル上限+40", "自然/ポーション回復-40%", "魂魄吸収 / 冥府の霊衣 / 冥界・死霊王降臨", "necro_r_soul_pact", "necro_r_lich_king")));

        addJobBranch(n, j, "氷獄・疫病", "#38BDF8", -35.0, List.of(
                m("necro_r_frost1", "凍冥の魔力", "属性ダメージ+12%", "氷獄の大鎌 / 骨の檻", core),
                m("necro_r_curse1", "呪詛拡散", "属性反応ダメージ+15%", "衰弱の呪印", "necro_r_frost1"),
                m("necro_r_rime1", "氷結の刃", "会心ダメージ+14%", "氷獄の大鎌", "necro_r_curse1"),
                m("necro_r_blight1", "疫病の霧", "属性反応ダメ+16%", "衰弱の呪印", "necro_r_curse1"),
                m("necro_r_chill_edge", "死神の冷気", "スキル与ダメ+10% / 射程+1.0m", "氷獄の大鎌", "necro_r_rime1"),
                m("necro_r_miasma", "瘴気蔓延", "反応範囲+0.8m / ICD短縮+60ms", "衰弱の呪印", "necro_r_blight1"),
                n("necro_r_scythe", "死神の鎌刃", "氷獄の大鎌・骨の檻ダメ+24% / 会心ダメ+15%", "氷獄の大鎌 / 骨の檻", "necro_r_chill_edge"),
                n("necro_r_plague", "疫病の蔓延", "属性反応+25% / スキル範囲+1.2m", "衰弱の呪印 / 死霊起爆", "necro_r_chill_edge", "necro_r_miasma"),
                n("necro_r_glacial_curse", "凍呪の牢獄", "属性ダメ+14% / CD短縮+8%", "骨の檻 / 氷獄の大鎌", "necro_r_miasma"),
                n("necro_r_winter_reaper", "永劫の冬", "属性ダメ+16% / 属性反応+20% / 会心率+6%", "氷獄の大鎌 / 衰弱の呪印", "necro_r_scythe", "necro_r_plague", "necro_r_glacial_curse"),
                kx("necromancer_ks_frost_reaper", "氷獄の死神", "守護者1体特化 / 氷獄の大鎌・骨の檻・氷闇ダメ+50%", "召喚上限が1体に制限", "氷獄の大鎌 / 骨の檻 / 死霊召喚", "necro_summon_doctrine", "necro_r_scythe", "necro_r_winter_reaper"),
                k("necromancer_ks_plague_warlock", "疫病の黒魔術師", "衰弱の呪印・骨の檻ダメ+35% / 属性反応+45%", "最大HP-18%", "衰弱の呪印 / 骨の檻 / 死霊起爆", "necro_r_glacial_curse", "necro_r_winter_reaper")));

        addJobBranch(n, j, "黄泉・呪術", "#22C55E", 35.0, List.of(
                m("necro_r_bone1", "骨牢の術式", "範囲+0.7m", "骨の檻", core),
                m("necro_r_well1", "黄泉の湧水", "ソウル自然回復+1.2/s", "全スキル", "necro_r_bone1"),
                m("necro_r_cage1", "氷骨の棘", "スキル与ダメ+10%", "骨の檻", "necro_r_well1"),
                m("necro_r_harvest1", "魂刈りの鎌", "攻撃時ソウル+2", "魂魄吸収", "necro_r_well1"),
                m("necro_r_ritual1", "黄泉の儀式", "詠唱速度+12% / CD短縮+6%", "骨の檻 / 死霊召喚", "necro_r_cage1", "necro_r_miasma"),
                m("necro_r_reap_s1", "魂の回収", "反応時ソウル+3 / ソウル獲得+10%", "冥界・死霊王降臨", "necro_r_harvest1"),
                n("necro_r_bone_lord", "骸骨陣形", "範囲+1.2m / CD短縮+10%", "骨の檻 / 死霊召喚", "necro_r_ritual1"),
                n("necro_r_nether_flow", "冥界環流", "ソウル自然回復+1.8/s / 消費-10%", "全スキル", "necro_r_ritual1", "necro_r_reap_s1"),
                n("necro_r_ult_nether", "冥王の凱旋", "必殺ダメ+20% / 属性ダメ+10%", "冥界・死霊王降臨", "necro_r_reap_s1"),
                n("necro_r_underworld", "黄泉の門", "スキル与ダメ+14% / ソウル上限+25", "骨の檻 / 死霊王", "necro_r_bone_lord", "necro_r_nether_flow", "necro_r_ult_nether"),
                k("necromancer_ks_bone_sovereign", "骸骨玉座の君主", "骨の檻・死霊召喚CD-2.0s＆ダメ+40%＆範囲+1.5m", "自身の通常攻撃-20%", "骨の檻 / 死霊召喚", "necro_r_bone_lord", "necro_r_underworld"),
                k("necromancer_ks_soul_harvester", "魂刈りの冥王", "ソウル自然回復+4.0/s＆攻撃時+3＆死霊王ダメ+38%", "最大HP-20%", "冥界・死霊王降臨 / 魂魄吸収", "necro_r_ult_nether", "necro_r_underworld")));

        addJobBranch(n, j, "深淵起爆", "#EF4444", 145.0, List.of(
                m("necro_r_burst1", "死霊爆砕", "スキル与ダメ+10% / 範囲+0.5m", "死霊起爆", core),
                m("necro_r_armor1", "冥府の護り", "最大HP+10% / 被ダメ軽減+6%", "冥府の霊衣", "necro_r_burst1"),
                m("necro_r_blast_n1", "怨念の破裂", "反応ダメ+15%", "死霊起爆", "necro_r_armor1"),
                m("necro_r_shroud1", "霊衣の加護", "シールド強度+14%", "冥府の霊衣", "necro_r_armor1"),
                m("necro_r_chain_b1", "誘爆の呪文", "範囲+1.0m / 詠唱+8%", "死霊起爆", "necro_r_blast_n1"),
                m("necro_r_immortal1", "不滅の霊核", "最大HP+12% / CC耐性+18%", "冥府の霊衣", "necro_r_shroud1", "necro_r_march1"),
                n("necro_r_detonate", "連鎖起爆", "死霊起爆ダメ+24% / CD短縮+10%", "死霊起爆", "necro_r_chain_b1"),
                n("necro_r_wraith", "怨霊の鎧", "シールド強度+22% / 詠唱+12%", "冥府の霊衣", "necro_r_chain_b1", "necro_r_immortal1"),
                n("necro_r_blood_shroud", "血吸の霊衣", "吸血+4% / 被ダメ軽減+8%", "冥府の霊衣 / 魂魄吸収", "necro_r_immortal1"),
                n("necro_r_abyss_core", "深淵の核", "範囲+1.2m / シールド+20% / スキルダメ+12%", "死霊起爆 / 霊衣", "necro_r_detonate", "necro_r_wraith", "necro_r_blood_shroud"),
                k("necromancer_ks_abyss_detonator", "深淵の起爆者", "死霊起爆・死霊王与ダメ+45% / 爆発範囲+2.0m", "スキル消費ソウル+22%", "死霊起爆 / 冥府の霊衣 / 冥界・死霊王降臨", "necro_r_detonate", "necro_r_abyss_core"),
                k("necromancer_ks_wraith_immortal", "不滅の冥衣", "最大HP+28%＆シールド強度+40%＆吸血+5%", "移動速度-12%", "冥府の霊衣 / 魂魄吸収", "necro_r_blood_shroud", "necro_r_abyss_core")));

        n.add(jobNode("necromancer_c_apex", j, "冥界の極", "#A855F7", NodeTier.NOTABLE, "冥府の真理", "属性ダメ+14% / 反応ダメ+20% / ソウル上限+30", "", "ネクロマンサー全スキル", 2, 380, -90.0, List.of("necro_r_feast1", "necro_r_chill_edge")));
        return n;
    }
}
