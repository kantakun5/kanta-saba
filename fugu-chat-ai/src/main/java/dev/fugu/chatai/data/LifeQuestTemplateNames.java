package dev.fugu.chatai.data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Catalog display names for Life daily template IDs. IDs without a catalog entry are shown
 * as-is (design section 2.3); the catalog itself is verified against FuguLife sources by L3.
 *
 * <p>The 24 production IDs and their (tier, job, goal, reward) tuples are frozen in
 * {@code LifeCompanionUiService.productionCatalog()} (fugu-life, questDefVersion 1); the
 * product code carries no Japanese label for a template ID (the Companion client renders the
 * raw ID), so the Japanese display names below are chat-ai-side catalog entries derived from
 * each ID's own meaning and kept in the same ID order as the production catalog.
 */
public final class LifeQuestTemplateNames {

    private final Map<String, String> catalog;

    public LifeQuestTemplateNames(Map<String, String> catalog) {
        this.catalog = catalog == null ? Map.of() : Map.copyOf(catalog);
    }

    public static LifeQuestTemplateNames productionCatalog() {
        Map<String, String> names = new LinkedHashMap<>();
        // Tier 0 (月次目標 10 / 報酬 100000 minor / 250 XP) — productionCatalog tier 0 rows.
        names.put("b_miner_coal", "石炭の採掘");
        names.put("b_miner_stone", "石の採掘");
        names.put("b_chef_wheat", "小麦の収穫");
        names.put("b_fish_perch", "パーチ釣り");
        names.put("b_smith_coal", "石炭の加工");
        names.put("b_alch_herb", "薬草の調合");
        names.put("b_arch_stone", "石材の調達");
        names.put("b_explore_map", "地図の探索");
        // Tier 1 (目標 5 / 報酬 250000 minor / 600 XP).
        names.put("i_miner_iron", "鉄の採掘");
        names.put("i_chef_feast", "ごちそうの料理");
        names.put("i_fish_koi", "鯉釣り");
        names.put("i_smith_anvil", "金床の製作");
        names.put("i_smith_iron", "鉄の加工");
        names.put("i_smith_repair", "装備の修理");
        names.put("i_alch_elixir", "エリクサーの調合");
        names.put("i_arch_bridge", "橋の架橋");
        names.put("i_explore_relic", "遺跡の探索");
        // Tier 2 (目標 3 / 報酬 400000 minor / 1200 XP).
        names.put("e_miner_diamond", "ダイヤモンドの採掘");
        names.put("e_chef_golden", "黄金の料理");
        names.put("e_fish_leviathan", "リヴァイアサン釣り");
        names.put("e_smith_meteor", "隕石素材の鍛造");
        names.put("e_alch_brew", "秘薬の醸造");
        names.put("e_arch_build", "建造物の建築");
        names.put("e_explore_abyss", "深淵の探索");
        return new LifeQuestTemplateNames(names);
    }

    /** Catalog name when known, otherwise the template ID unchanged. */
    public String displayName(String templateId) {
        if (templateId == null) {
            return "";
        }
        return catalog.getOrDefault(templateId, templateId);
    }

    public boolean contains(String templateId) {
        return templateId != null && catalog.containsKey(templateId);
    }

    public Map<String, String> catalog() {
        return catalog;
    }
}
