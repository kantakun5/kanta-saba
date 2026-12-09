package dev.fugu.companion.client.raid;

import java.util.List;
import java.util.Objects;

/**
 * Authoritative Pure-Java catalog of all 31 Fugu Raid items featuring custom 16x16 B-198 resource
 * pack textures under {@code fugu_raid:*} (25 appraised artifacts across T1-T5 + 5 tactical
 * consumables + 1 raid key).
 */
public final class RaidCodexCatalog {
    public enum Category {
        ARTIFACT,
        TACTICAL,
        KEY
    }

    public record CodexEntry(
            String id,
            Category category,
            int tier,
            String displayName,
            String vanillaMaterial,
            String modelKey,
            String valueOrEffect,
            String flavorText) {
        public CodexEntry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(vanillaMaterial, "vanillaMaterial");
            Objects.requireNonNull(modelKey, "modelKey");
            Objects.requireNonNull(valueOrEffect, "valueOrEffect");
            Objects.requireNonNull(flavorText, "flavorText");
        }
    }

    private static final List<CodexEntry> ARTIFACTS =
            List.of(
                    // Tier 1
                    new CodexEntry(
                            "t1_brass_gyro",
                            Category.ARTIFACT,
                            1,
                            "旧式ジャイロ機構",
                            "clock",
                            "t1_brass_gyro",
                            "550〜950 コイン",
                            "施設初期型の安定制御器"),
                    new CodexEntry(
                            "t1_facility_ledger",
                            Category.ARTIFACT,
                            1,
                            "暗号化配給台帳",
                            "paper",
                            "t1_facility_ledger",
                            "750〜1,150 コイン",
                            "搬入記録が記された羊皮紙"),
                    new CodexEntry(
                            "t1_capacitor_tube",
                            Category.ARTIFACT,
                            1,
                            "劣化した蓄電管",
                            "lightning_rod",
                            "t1_capacitor_tube",
                            "950〜1,450 コイン",
                            "微弱な電力を帯びた銅管"),
                    new CodexEntry(
                            "t1_warden_badge",
                            Category.ARTIFACT,
                            1,
                            "監督官の真鍮紋章",
                            "gold_nugget",
                            "t1_warden_badge",
                            "1,200〜1,750 コイン",
                            "警備長が携帯していた識別章"),
                    new CodexEntry(
                            "t1_sealed_amber",
                            Category.ARTIFACT,
                            1,
                            "封入された施設琥珀",
                            "raw_gold",
                            "t1_sealed_amber",
                            "1,500〜2,000 コイン",
                            "結晶化したエネルギー樹脂"),
                    // Tier 2
                    new CodexEntry(
                            "t2_cipher_codex",
                            Category.ARTIFACT,
                            2,
                            "古書庫の暗号写本",
                            "book",
                            "t2_cipher_codex",
                            "1,500〜2,200 コイン",
                            "失われた構文が並ぶ写本"),
                    new CodexEntry(
                            "t2_silver_astrolabe",
                            Category.ARTIFACT,
                            2,
                            "銀細工の天体儀",
                            "compass",
                            "t2_silver_astrolabe",
                            "2,000〜2,900 コイン",
                            "地下座標を示す精密羅針盤"),
                    new CodexEntry(
                            "t2_ritual_chalice",
                            Category.ARTIFACT,
                            2,
                            "忘却の儀式杯",
                            "bell",
                            "t2_ritual_chalice",
                            "2,500〜3,400 コイン",
                            "微かな共鳴音を放つ儀式器"),
                    new CodexEntry(
                            "t2_lich_phylactery",
                            Category.ARTIFACT,
                            2,
                            "欠けた司書長の魂匣",
                            "ender_eye",
                            "t2_lich_phylactery",
                            "3,000〜4,000 コイン",
                            "魔力が凝縮された遺物匣"),
                    new CodexEntry(
                            "t2_chrono_prism",
                            Category.ARTIFACT,
                            2,
                            "時の屈折プリズム",
                            "prismarine_crystals",
                            "t2_chrono_prism",
                            "3,500〜4,500 コイン",
                            "光を七色に曲げる古水晶"),
                    // Tier 3
                    new CodexEntry(
                            "t3_vault_bullion",
                            Category.ARTIFACT,
                            3,
                            "刻印入り金庫インゴット",
                            "gold_ingot",
                            "t3_vault_bullion",
                            "4,000〜5,500 コイン",
                            "深層金庫の純金延べ棒"),
                    new CodexEntry(
                            "t3_resonant_shard",
                            Category.ARTIFACT,
                            3,
                            "深層共鳴の欠片",
                            "echo_shard",
                            "t3_resonant_shard",
                            "5,200〜7,000 コイン",
                            "反響エネルギーの結晶片"),
                    new CodexEntry(
                            "t3_abyssal_pearl",
                            Category.ARTIFACT,
                            3,
                            "深淵の真珠コア",
                            "heart_of_the_sea",
                            "t3_abyssal_pearl",
                            "6,500〜8,200 コイン",
                            "深海由来の古代動力核"),
                    new CodexEntry(
                            "t3_obsidian_tablet",
                            Category.ARTIFACT,
                            3,
                            "黒曜石の封印板",
                            "amethyst_shard",
                            "t3_obsidian_tablet",
                            "7,500〜9,200 コイン",
                            "ルーンが刻まれた黒石板"),
                    new CodexEntry(
                            "t3_vault_crown",
                            Category.ARTIFACT,
                            3,
                            "金庫守護者の宝冠",
                            "raw_gold_block",
                            "t3_vault_crown",
                            "8,200〜10,000 コイン",
                            "金庫守護者に捧げられた黄金冠"),
                    // Tier 4
                    new CodexEntry(
                            "t4_titan_slag",
                            Category.ARTIFACT,
                            4,
                            "炉心王の精錬スラグ",
                            "netherite_scrap",
                            "t4_titan_slag",
                            "8,000〜11,500 コイン",
                            "極熱炉心で精製された重金属"),
                    new CodexEntry(
                            "t4_forge_igniter",
                            Category.ARTIFACT,
                            4,
                            "永遠燃焼の種火",
                            "blaze_powder",
                            "t4_forge_igniter",
                            "10,000〜13,500 コイン",
                            "消えることのない炉の火種"),
                    new CodexEntry(
                            "t4_astral_star",
                            Category.ARTIFACT,
                            4,
                            "星砕きの残光",
                            "nether_star",
                            "t4_astral_star",
                            "12,000〜16,000 コイン",
                            "炉心最深部に封印された星片"),
                    new CodexEntry(
                            "t4_dragon_reliquary",
                            Category.ARTIFACT,
                            4,
                            "古竜の聖遺瓶",
                            "dragon_breath",
                            "t4_dragon_reliquary",
                            "14,500〜18,000 コイン",
                            "古竜の息吹を封じた聖遺物"),
                    new CodexEntry(
                            "t4_core_heart",
                            Category.ARTIFACT,
                            4,
                            "鍛冶炉心の結晶心臓",
                            "netherite_ingot",
                            "t4_core_heart",
                            "16,500〜20,000 コイン",
                            "炉心最深部の至宝"),
                    // Tier 5
                    new CodexEntry(
                            "t5_abyssal_lens",
                            Category.ARTIFACT,
                            5,
                            "深淵の観測レンズ",
                            "ender_eye",
                            "t5_abyssal_lens",
                            "22,000〜26,000 コイン",
                            "虚空の向こう側を覗き込む深淵器"),
                    new CodexEntry(
                            "t5_void_prism",
                            Category.ARTIFACT,
                            5,
                            "虚空の結晶プリズム",
                            "amethyst_cluster",
                            "t5_void_prism",
                            "25,000〜29,000 コイン",
                            "紫光を歪める深淵聖域の結晶"),
                    new CodexEntry(
                            "t5_sculk_chronicle",
                            Category.ARTIFACT,
                            5,
                            "スカルクの終焉碑文",
                            "disc_fragment_5",
                            "t5_sculk_chronicle",
                            "28,000〜32,000 コイン",
                            "古の監視者が刻んだ終末記録"),
                    new CodexEntry(
                            "t5_sovereign_signet",
                            Category.ARTIFACT,
                            5,
                            "監視者の虚空印璽",
                            "nether_star",
                            "t5_sovereign_signet",
                            "31,000〜35,000 コイン",
                            "ヴォイド・ソヴリンの権威を示す印璽"),
                    new CodexEntry(
                            "t5_singularity_core",
                            Category.ARTIFACT,
                            5,
                            "深淵特異点の核",
                            "conduit",
                            "t5_singularity_core",
                            "34,000〜38,000 コイン",
                            "深淵最奥で脈動する至高の遺物"));

    private static final List<CodexEntry> UTILITIES =
            List.of(
                    new CodexEntry(
                            "tactical_medkit",
                            Category.TACTICAL,
                            1,
                            "応急回復キット",
                            "glistering_melon_slice",
                            "tactical_medkit",
                            "HP +8.0 回復 & 毒/衰弱/鈍化を解除 (CD 5秒)",
                            "レイド内専用・右クリックで即座に発動"),
                    new CodexEntry(
                            "tactical_extract_flare",
                            Category.TACTICAL,
                            2,
                            "脱出フレア",
                            "blaze_powder",
                            "tactical_extract_flare",
                            "全階層の予備脱出ポイントを遠隔開放する",
                            "レイド内専用・右クリックで打ち上げ"),
                    new CodexEntry(
                            "tactical_smoke_bomb",
                            Category.TACTICAL,
                            2,
                            "スモークボム",
                            "gunpowder",
                            "tactical_smoke_bomb",
                            "8秒間 透明化＋移動速度II＆12m以内の敵のタゲを解除 (CD 15秒)",
                            "レイド内専用・右クリックで煙幕を展開"),
                    new CodexEntry(
                            "tactical_sonar_compass",
                            Category.TACTICAL,
                            2,
                            "探知ソナー",
                            "recovery_compass",
                            "tactical_sonar_compass",
                            "最寄りの宝箱/ギミック/遭遇イベント/脱出への方角と距離を表示 (CD 3秒)",
                            "レイド内専用・右クリックで同階層の目標を探知 (残り3回)"),
                    new CodexEntry(
                            "tactical_revive_syringe",
                            Category.TACTICAL,
                            3,
                            "蘇生注射器",
                            "ghast_tear",
                            "tactical_revive_syringe",
                            "即座にHP 60%＆3秒間無敵で蘇生する (1回使い切り)",
                            "レイド内専用・ダウン中の味方の4m以内で右クリック"),
                    new CodexEntry(
                            "raid_key",
                            Category.KEY,
                            1,
                            "レイド鍵",
                            "tripwire_hook",
                            "raid_key",
                            "施錠金庫または予備脱出を解錠する",
                            "持参して対象を右クリックで 1 本消費"));

    private static final List<CodexEntry> ALL = buildAll();

    private RaidCodexCatalog() {}

    private static List<CodexEntry> buildAll() {
        java.util.ArrayList<CodexEntry> list = new java.util.ArrayList<>(ARTIFACTS.size() + UTILITIES.size());
        list.addAll(ARTIFACTS);
        list.addAll(UTILITIES);
        return List.copyOf(list);
    }

    public static List<CodexEntry> all() {
        return ALL;
    }

    public static List<CodexEntry> artifacts() {
        return ARTIFACTS;
    }

    public static List<CodexEntry> utilities() {
        return UTILITIES;
    }

    public static List<CodexEntry> byFilter(int filterIndex) {
        return switch (filterIndex) {
            case 1 -> ARTIFACTS;
            case 2 -> UTILITIES;
            default -> ALL;
        };
    }

    public static CodexEntry findById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (CodexEntry entry : ALL) {
            if (entry.id().equalsIgnoreCase(id.trim())) {
                return entry;
            }
        }
        return null;
    }
}
