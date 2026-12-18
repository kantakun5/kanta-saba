package dev.fugu.raid;

import dev.fugu.raid.RaidRoomTemplate.InteriorSpec;
import dev.fugu.raid.RaidRoomTemplate.LightMode;
import dev.fugu.raid.RaidRoomTemplate.Quadrant;
import dev.fugu.raid.RaidRoomTemplate.QuadrantProp;
import dev.fugu.raid.RaidRoomTemplate.RoomStyle;
import dev.fugu.raid.RaidRoomTemplate.SeDisplay;
import dev.fugu.raid.RaidRoomTemplate.WallProp;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.Material;

/**
 * Pure-Java registry of all 53 P5 themed room templates from {@code B-130-P5-CATALOG.md} sections 2
 * and 5.2.
 *
 * <p>Template selection is strictly deterministic and stateless (SplitMix64 on the per-cell seed),
 * with zero shared {@code Random} state or Bukkit runtime calls.
 *
 * <p>B-230: {@link RaidLootTier#TIER_4_ELITE_VAULT} templates are T4-only elite rooms. The
 * tier-aware overloads ({@link #templatesFor(RaidFloorTheme, RaidModuleType, RaidTier)} and
 * {@link #selectTemplate(RaidFloorTheme, RaidModuleType, long, RaidTier)}) exclude them for
 * {@code TIER_1}/{@code TIER_2} while keeping the legacy (tier-unspecified) selection unchanged
 * for T3/T4 compatibility.
 */
public final class RaidRoomCatalog {
    public static final int CATALOG_SIZE = 53;

    private static final long ROOM_SEED_SALT = 0x517CC1B727220A95L;

    private static final List<RaidRoomTemplate> ALL_TEMPLATES;
    private static final Map<String, RaidRoomTemplate> BY_ID;
    private static final Map<RaidFloorTheme, Map<RaidModuleType, List<RaidRoomTemplate>>> BY_THEME_TYPE;
    private static final Map<RaidFloorTheme, List<RaidRoomTemplate>> BY_THEME;

    static {
        List<RaidRoomTemplate> list = new ArrayList<>(CATALOG_SIZE);

        // ============================================================ FACILITY (13 templates)
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_ENTRANCE_DOCK",
                        "搬入エントランス",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.ENTRANCE,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.F_DOCK,
                        spec(
                                WallProp.NONE,
                                0,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NW, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.POWER_POST,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_ELEVATOR_CONTROL",
                        "制御エレベーター",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.ELEVATOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.F_SECURITY,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.POWER_POST,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_SECONDARY_EXIT",
                        "保守用第二搬出口",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.SECONDARY_EXIT,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.F_DOCK,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_CORRIDOR_CONDUIT",
                        "電線導管通路",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.FACILITY_GUARD_ZOMBIE),
                        false,
                        6,
                        RoomStyle.F_POWER,
                        spec(
                                WallProp.POWER_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_CORRIDOR_FREIGHT",
                        "貨物連絡通路",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.FACILITY_MINER_SKELETON),
                        false,
                        4,
                        RoomStyle.F_STORE,
                        spec(
                                WallProp.BARREL_WALL,
                                2,
                                false,
                                true,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_CORRIDOR_SURVEILLANCE",
                        "監視網通路",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.FACILITY_GUARD_ZOMBIE),
                        false,
                        3,
                        RoomStyle.F_SECURITY,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.POWER_POST,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.CEILING_SEA_LANTERN,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_JUNCTION_SWITCHBOARD",
                        "中央配電盤室",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.FACILITY_GUARD_ZOMBIE,
                                RaidMobArchetype.FACILITY_MINER_SKELETON,
                                RaidMobArchetype.FACILITY_CAVE_SPIDER),
                        false,
                        4,
                        RoomStyle.F_POWER,
                        spec(
                                WallProp.NONE,
                                0,
                                false,
                                false,
                                QuadrantProp.POWER_POST,
                                List.of(Quadrant.NW, Quadrant.NE, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.SEALED_MAGMA,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_JUNCTION_LOADING_BAY",
                        "立体搬入ベイ",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.FACILITY_GUARD_ZOMBIE,
                                RaidMobArchetype.FACILITY_MINER_SKELETON,
                                RaidMobArchetype.FACILITY_CAVE_SPIDER),
                        false,
                        3,
                        RoomStyle.F_STORE,
                        spec(
                                WallProp.BARREL_WALL,
                                3,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NW, Quadrant.NE, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.POWER_POST,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_JUNCTION_SECURITY",
                        "保安検問交差点",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.FACILITY_GUARD_ZOMBIE,
                                RaidMobArchetype.FACILITY_MINER_SKELETON),
                        false,
                        3,
                        RoomStyle.F_SECURITY,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_LOOT_STORAGE",
                        "備品大型倉庫",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_1_FACILITY,
                        2,
                        List.of(RaidMobArchetype.FACILITY_GUARD_ZOMBIE),
                        false,
                        5,
                        RoomStyle.F_STORE,
                        spec(
                                WallProp.BARREL_WALL,
                                2,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.SW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_LOOT_PARTS_CAGE",
                        "資材金網庫",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_1_FACILITY,
                        3,
                        List.of(
                                RaidMobArchetype.FACILITY_GUARD_ZOMBIE,
                                RaidMobArchetype.FACILITY_MINER_SKELETON),
                        false,
                        3,
                        RoomStyle.F_SECURITY,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "FACILITY_LOOT_OFFICE_CACHE",
                        "監督官隠し資金庫",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_1_FACILITY,
                        1,
                        List.of(RaidMobArchetype.FACILITY_GUARD_ZOMBIE),
                        false,
                        2,
                        RoomStyle.F_DOCK,
                        spec(
                                WallProp.BOOK_WALL,
                                1,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NE, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.POWER_POST,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));

        list.add(
                new RaidRoomTemplate(
                        "FACILITY_BOSS_ARENA",
                        "施設中枢ボスアリーナ",
                        RaidFloorTheme.FACILITY,
                        RaidModuleType.BOSS_ARENA,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.F_SECURITY,
                        spec(
                                WallProp.POWER_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));

        // ============================================================ ARCHIVE (13 templates)
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_ELEVATOR_VESTIBULE",
                        "遺跡昇降前室",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.ELEVATOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.A_RUIN,
                        spec(
                                WallProp.BOOK_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                true)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_SECONDARY_EXIT",
                        "地下水路第二出口",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.SECONDARY_EXIT,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.A_WATER,
                        spec(
                                WallProp.WATER_MEMORY,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_CORRIDOR_MOSS",
                        "苔生す埋葬回廊",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.ARCHIVE_HUSK),
                        false,
                        5,
                        RoomStyle.A_RUIN,
                        spec(
                                WallProp.NONE,
                                0,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_S,
                                null,
                                true,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_CORRIDOR_AQUEDUCT",
                        "封じられた地下水路",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.ARCHIVE_STRAY),
                        false,
                        4,
                        RoomStyle.A_WATER,
                        spec(
                                WallProp.WATER_MEMORY,
                                4,
                                false,
                                false,
                                QuadrantProp.IRON_BARS_SCREEN,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_CORRIDOR_COLONNADE",
                        "石彫石柱回廊",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.ARCHIVE_HUSK),
                        false,
                        4,
                        RoomStyle.A_CHAPEL,
                        spec(
                                WallProp.NONE,
                                0,
                                false,
                                false,
                                QuadrantProp.QUARTZ_PILLAR,
                                List.of(Quadrant.NW, Quadrant.NE, Quadrant.SW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_JUNCTION_READING_ROOM",
                        "円環閲覧室",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.ARCHIVE_HUSK,
                                RaidMobArchetype.ARCHIVE_STRAY,
                                RaidMobArchetype.ARCHIVE_PILLAGER),
                        false,
                        4,
                        RoomStyle.A_LIBRARY,
                        spec(
                                WallProp.BOOK_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_JUNCTION_CHAPEL",
                        "礼拝堂十字廊",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.ARCHIVE_HUSK,
                                RaidMobArchetype.ARCHIVE_STRAY,
                                RaidMobArchetype.ARCHIVE_PILLAGER),
                        false,
                        3,
                        RoomStyle.A_CHAPEL,
                        spec(
                                WallProp.NONE,
                                0,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NW, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.QUARTZ_DAIS,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_JUNCTION_CISTERN",
                        "地下貯水槽広間",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.ARCHIVE_HUSK, RaidMobArchetype.ARCHIVE_STRAY),
                        false,
                        3,
                        RoomStyle.A_WATER,
                        spec(
                                WallProp.WATER_MEMORY,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.WATER_CISTERN_MODEL,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_LOOT_SCRIPTORIUM",
                        "写本室の収蔵庫",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_2_ARCHIVE,
                        2,
                        List.of(RaidMobArchetype.ARCHIVE_HUSK),
                        false,
                        4,
                        RoomStyle.A_LIBRARY,
                        spec(
                                WallProp.BOOK_WALL,
                                2,
                                false,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.SW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_LOOT_RELIC_CABINET",
                        "聖遺物陳列室",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_2_ARCHIVE,
                        2,
                        List.of(RaidMobArchetype.ARCHIVE_HUSK, RaidMobArchetype.ARCHIVE_STRAY),
                        false,
                        3,
                        RoomStyle.A_CHAPEL,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.QUARTZ_DAIS,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_LOOT_FLOODED_VAULT",
                        "沈黙した水蔵",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_2_ARCHIVE,
                        3,
                        List.of(RaidMobArchetype.ARCHIVE_HUSK, RaidMobArchetype.ARCHIVE_STRAY),
                        false,
                        3,
                        RoomStyle.A_WATER,
                        spec(
                                WallProp.WATER_MEMORY,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                Material.DARK_PRISMARINE,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_LOOT_CHOIR_TREASURY",
                        "聖歌隊の宝物庫",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_2_ARCHIVE,
                        1,
                        List.of(RaidMobArchetype.ARCHIVE_HUSK),
                        false,
                        2,
                        RoomStyle.A_RUIN,
                        spec(
                                WallProp.BOOK_WALL,
                                2,
                                true,
                                false,
                                QuadrantProp.BENCH,
                                List.of(Quadrant.NE, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.STONE_ALTAR,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));

        list.add(
                new RaidRoomTemplate(
                        "ARCHIVE_BOSS_ARENA",
                        "古書庫大講堂ボスアリーナ",
                        RaidFloorTheme.ARCHIVE,
                        RaidModuleType.BOSS_ARENA,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.A_CHAPEL,
                        spec(
                                WallProp.BOOK_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));

        // ============================================================ VAULT_FORGE (13 templates)
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_ELEVATOR_AIRLOCK",
                        "深層金庫昇降閘",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.ELEVATOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.V_OBSIDIAN,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.GILDED_POST,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_SECONDARY_EXIT",
                        "深層金庫の非常脱出閘",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.SECONDARY_EXIT,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.V_OBSIDIAN,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_EXIT",
                        "王冠の最終抽出室",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.EXIT,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.V_ROYAL,
                        spec(
                                WallProp.GILDED_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ROYAL_DAIS,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_CORRIDOR_OBSIDIAN",
                        "黒曜石封印回廊",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.VAULT_WITHER_SKELETON),
                        false,
                        5,
                        RoomStyle.V_OBSIDIAN,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.GILDED_POST,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_CORRIDOR_FURNACE",
                        "炉心熱風回廊",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.VAULT_VINDICATOR),
                        false,
                        4,
                        RoomStyle.V_FORGE,
                        spec(
                                WallProp.FURNACE_SMOKER_ALT,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_CORRIDOR_ROYAL",
                        "金飾りの王翼廊",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.VAULT_PIGLIN_BRUTE),
                        false,
                        4,
                        RoomStyle.V_ROYAL,
                        spec(
                                WallProp.NONE,
                                0,
                                false,
                                false,
                                QuadrantProp.GILDED_POST,
                                List.of(Quadrant.NW, Quadrant.NE),
                                QuadrantProp.BLACK_BENCH,
                                List.of(Quadrant.SW, Quadrant.NW),
                                SeDisplay.ROYAL_DAIS,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_JUNCTION_CRUCIBLE",
                        "封鎖るつぼ広場",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.VAULT_WITHER_SKELETON,
                                RaidMobArchetype.VAULT_VINDICATOR,
                                RaidMobArchetype.VAULT_PIGLIN_BRUTE),
                        false,
                        4,
                        RoomStyle.V_FORGE,
                        spec(
                                WallProp.FURNACE_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.SEALED_LAVA,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_JUNCTION_GOLD_GALLERY",
                        "王室金塊ギャラリー",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.VAULT_WITHER_SKELETON,
                                RaidMobArchetype.VAULT_VINDICATOR,
                                RaidMobArchetype.VAULT_PIGLIN_BRUTE),
                        false,
                        3,
                        RoomStyle.V_ROYAL,
                        spec(
                                WallProp.NONE,
                                0,
                                false,
                                false,
                                QuadrantProp.GILDED_POST,
                                List.of(Quadrant.NW, Quadrant.NE, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ROYAL_DAIS,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_JUNCTION_DEEPCORE",
                        "深層コア交差室",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.VAULT_WITHER_SKELETON,
                                RaidMobArchetype.VAULT_VINDICATOR),
                        false,
                        3,
                        RoomStyle.V_OBSIDIAN,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.GILDED_POST,
                                List.of(Quadrant.NW, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.SEALED_MAGMA,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_LOOT_BULLION",
                        "深層地金保管庫",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_3_VAULT,
                        2,
                        List.of(
                                RaidMobArchetype.VAULT_WITHER_SKELETON,
                                RaidMobArchetype.VAULT_VINDICATOR),
                        false,
                        4,
                        RoomStyle.V_ROYAL,
                        spec(
                                WallProp.GILDED_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ROYAL_DAIS,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_LOOT_ALCHEMIST",
                        "錬金炉の秘宝室",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_3_VAULT,
                        2,
                        List.of(
                                RaidMobArchetype.VAULT_PIGLIN_BRUTE,
                                RaidMobArchetype.VAULT_WITHER_SKELETON),
                        false,
                        3,
                        RoomStyle.V_ALCHEMY,
                        spec(
                                WallProp.SMOKER_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.SEALED_LAVA,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_LOOT_ROYAL_GUARD",
                        "近衛騎士の王室宝物庫",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_4_ELITE_VAULT,
                        2,
                        List.of(
                                RaidMobArchetype.ELITE_VAULT_KNIGHT,
                                RaidMobArchetype.VAULT_WITHER_SKELETON,
                                RaidMobArchetype.VAULT_VINDICATOR),
                        true,
                        2,
                        RoomStyle.V_ROYAL,
                        spec(
                                WallProp.IRON_SCREEN,
                                2,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ROYAL_DAIS,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_LOOT_DEEPCORE_GUARD",
                        "巨兵護衛の炉心大宝庫",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_4_ELITE_VAULT,
                        2,
                        List.of(
                                RaidMobArchetype.ELITE_FORGE_CHAMPION,
                                RaidMobArchetype.VAULT_PIGLIN_BRUTE,
                                RaidMobArchetype.VAULT_VINDICATOR),
                        true,
                        1,
                        RoomStyle.V_FORGE,
                        spec(
                                WallProp.FURNACE_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.SEALED_MAGMA,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));

        list.add(
                new RaidRoomTemplate(
                        "VAULT_FORGE_BOSS_ARENA",
                        "炉心玉座ボスアリーナ",
                        RaidFloorTheme.VAULT_FORGE,
                        RaidModuleType.BOSS_ARENA,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.V_FORGE,
                        spec(
                                WallProp.GILDED_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_L,
                                null,
                                false,
                                false)));

        // ============================================================ ABYSS_SANCTUM (13 templates)
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_ELEVATOR_RIFT",
                        "深淵リフト転移閘",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.ELEVATOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.A_ABYSS_RIFT,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.ABYSS_POST,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_EXIT_NEXUS",
                        "虚空聖域の最終抽出室",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.EXIT,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.A_ABYSS_THRONE,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ABYSS_DAIS,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_CORRIDOR_VOID",
                        "虚空裂目の黒曜回廊",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.ABYSS_VOID_STALKER),
                        false,
                        5,
                        RoomStyle.A_ABYSS_RIFT,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.ABYSS_POST,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_CORRIDOR_SCULK",
                        "スカルク浸食回廊",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.ABYSS_RIFT_ZEALOT),
                        false,
                        4,
                        RoomStyle.A_ABYSS_SCULK,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.BLACK_BENCH,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_CORRIDOR_CRYSTAL",
                        "紫水晶共鳴回廊",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.CORRIDOR,
                        RaidLootTier.NONE,
                        0,
                        List.of(RaidMobArchetype.ABYSS_SHARD_ARCHER),
                        false,
                        4,
                        RoomStyle.A_ABYSS_CRYSTAL,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.ABYSS_POST,
                                List.of(Quadrant.NW, Quadrant.NE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ABYSS_DAIS,
                                LightMode.CEILING_SEA_LANTERN,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_JUNCTION_SANCTUM",
                        "深淵聖域の中央広間",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.ABYSS_VOID_STALKER,
                                RaidMobArchetype.ABYSS_SHARD_ARCHER,
                                RaidMobArchetype.ABYSS_RIFT_ZEALOT),
                        false,
                        4,
                        RoomStyle.A_ABYSS_THRONE,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.ABYSS_POST,
                                List.of(Quadrant.NW, Quadrant.NE, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ABYSS_DAIS,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_JUNCTION_CHASM",
                        "深淵スカルク交差室",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.ABYSS_VOID_STALKER,
                                RaidMobArchetype.ABYSS_RIFT_ZEALOT,
                                RaidMobArchetype.ABYSS_SHARD_ARCHER),
                        false,
                        3,
                        RoomStyle.A_ABYSS_SCULK,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.BLACK_BENCH,
                                List.of(Quadrant.NW, Quadrant.SW),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.SEALED_MAGMA,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_JUNCTION_PRISM",
                        "結晶プリズム回廊広場",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.JUNCTION,
                        RaidLootTier.NONE,
                        0,
                        List.of(
                                RaidMobArchetype.ABYSS_SHARD_ARCHER,
                                RaidMobArchetype.ABYSS_VOID_STALKER),
                        false,
                        3,
                        RoomStyle.A_ABYSS_CRYSTAL,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.ABYSS_POST,
                                List.of(Quadrant.NW, Quadrant.SE),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ABYSS_DAIS,
                                LightMode.CEILING_SEA_LANTERN,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_LOOT_RELIQUARY",
                        "深淵聖遺物の封印庫",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_3_VAULT,
                        2,
                        List.of(
                                RaidMobArchetype.ABYSS_VOID_STALKER,
                                RaidMobArchetype.ABYSS_SHARD_ARCHER),
                        false,
                        4,
                        RoomStyle.A_ABYSS_CRYSTAL,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ABYSS_DAIS,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_LOOT_VOID_CACHE",
                        "虚空観測者の秘蔵庫",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_3_VAULT,
                        2,
                        List.of(
                                RaidMobArchetype.ABYSS_RIFT_ZEALOT,
                                RaidMobArchetype.ABYSS_VOID_STALKER),
                        false,
                        3,
                        RoomStyle.A_ABYSS_RIFT,
                        spec(
                                WallProp.IRON_SCREEN,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ABYSS_DAIS,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_LOOT_ABYSSAL_GUARD",
                        "刈取騎士の深淵宝物庫",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_4_ELITE_VAULT,
                        2,
                        List.of(
                                RaidMobArchetype.ELITE_ABYSS_REAPER,
                                RaidMobArchetype.ABYSS_VOID_STALKER,
                                RaidMobArchetype.ABYSS_SHARD_ARCHER),
                        true,
                        2,
                        RoomStyle.A_ABYSS_THRONE,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ABYSS_DAIS,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_LOOT_SOVEREIGN_VAULT",
                        "監視者直属の虚空大宝庫",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.LOOT,
                        RaidLootTier.TIER_4_ELITE_VAULT,
                        2,
                        List.of(
                                RaidMobArchetype.ELITE_VOID_SENTINEL,
                                RaidMobArchetype.ABYSS_RIFT_ZEALOT,
                                RaidMobArchetype.ABYSS_VOID_STALKER),
                        true,
                        1,
                        RoomStyle.A_ABYSS_SCULK,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.ABYSS_DAIS,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));
        list.add(
                new RaidRoomTemplate(
                        "ABYSS_BOSS_ARENA",
                        "深淵玉座ボスアリーナ",
                        RaidFloorTheme.ABYSS_SANCTUM,
                        RaidModuleType.BOSS_ARENA,
                        RaidLootTier.NONE,
                        0,
                        List.of(),
                        false,
                        1,
                        RoomStyle.A_ABYSS_THRONE,
                        spec(
                                WallProp.AMETHYST_POST_WALL,
                                4,
                                false,
                                false,
                                QuadrantProp.NONE,
                                List.of(),
                                QuadrantProp.NONE,
                                List.of(),
                                SeDisplay.NONE,
                                LightMode.LIGHT_S,
                                null,
                                false,
                                false)));

        if (list.size() != CATALOG_SIZE) {
            throw new IllegalStateException(
                    "Catalog must contain exactly " + CATALOG_SIZE + " templates, found " + list.size());
        }

        Map<String, RaidRoomTemplate> idMap = new LinkedHashMap<>(list.size() * 2);
        EnumMap<RaidFloorTheme, List<RaidRoomTemplate>> themeLists = new EnumMap<>(RaidFloorTheme.class);
        EnumMap<RaidFloorTheme, EnumMap<RaidModuleType, List<RaidRoomTemplate>>> nested =
                new EnumMap<>(RaidFloorTheme.class);
        for (RaidFloorTheme theme : RaidFloorTheme.values()) {
            themeLists.put(theme, new ArrayList<>(13));
            nested.put(theme, new EnumMap<>(RaidModuleType.class));
        }

        for (RaidRoomTemplate template : list) {
            if (idMap.put(template.id(), template) != null) {
                throw new IllegalStateException("Duplicate template ID: " + template.id());
            }
            themeLists.get(template.theme()).add(template);
            nested.get(template.theme())
                    .computeIfAbsent(template.moduleType(), ignored -> new ArrayList<>())
                    .add(template);
        }

        EnumMap<RaidFloorTheme, List<RaidRoomTemplate>> frozenByTheme =
                new EnumMap<>(RaidFloorTheme.class);
        EnumMap<RaidFloorTheme, Map<RaidModuleType, List<RaidRoomTemplate>>> frozenNested =
                new EnumMap<>(RaidFloorTheme.class);
        for (RaidFloorTheme theme : RaidFloorTheme.values()) {
            List<RaidRoomTemplate> perTheme = List.copyOf(themeLists.get(theme));
            int expectedPerTheme = theme == RaidFloorTheme.VAULT_FORGE ? 14 : 13;
            if (perTheme.size() != expectedPerTheme) {
                throw new IllegalStateException(
                        "Theme "
                                + theme
                                + " must have exactly "
                                + expectedPerTheme
                                + " templates, found "
                                + perTheme.size());
            }
            frozenByTheme.put(theme, perTheme);
            EnumMap<RaidModuleType, List<RaidRoomTemplate>> perType =
                    new EnumMap<>(RaidModuleType.class);
            for (Map.Entry<RaidModuleType, List<RaidRoomTemplate>> entry : nested.get(theme).entrySet()) {
                perType.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
            frozenNested.put(theme, Map.copyOf(perType));
        }

        ALL_TEMPLATES = List.copyOf(list);
        BY_ID = Map.copyOf(idMap);
        BY_THEME = Map.copyOf(frozenByTheme);
        BY_THEME_TYPE = Map.copyOf(frozenNested);
    }

    private RaidRoomCatalog() {}

    /** Returns all 36 registered P5 templates in catalog order (#1..#36). */
    public static List<RaidRoomTemplate> allTemplates() {
        return ALL_TEMPLATES;
    }

    /** Looks up a template by exact catalog ID, or returns {@code null} if unknown. */
    public static RaidRoomTemplate byId(String id) {
        if (id == null) {
            return null;
        }
        return BY_ID.get(id);
    }

    /** Looks up a template by exact catalog ID, throwing if null or unknown (fail-closed). */
    public static RaidRoomTemplate requireById(String id) {
        RaidRoomTemplate template = byId(id);
        if (template == null) {
            throw new IllegalArgumentException("Unknown raid room template ID: " + id);
        }
        return template;
    }

    /** Returns all templates registered for a floor theme in catalog order. */
    public static List<RaidRoomTemplate> templatesForTheme(RaidFloorTheme theme) {
        Objects.requireNonNull(theme, "theme");
        return BY_THEME.getOrDefault(theme, List.of());
    }

    /** Returns all templates matching both {@code theme} and {@code moduleType} in catalog order. */
    public static List<RaidRoomTemplate> templatesFor(
            RaidFloorTheme theme, RaidModuleType moduleType) {
        Objects.requireNonNull(theme, "theme");
        Objects.requireNonNull(moduleType, "moduleType");
        Map<RaidModuleType, List<RaidRoomTemplate>> byType = BY_THEME_TYPE.get(theme);
        if (byType == null) {
            return List.of();
        }
        return byType.getOrDefault(moduleType, List.of());
    }

    /**
     * B-230 tier-aware eligibility: {@code TIER_4_ELITE_VAULT} loot templates are dedicated
     * T4 elite rooms and must never be drawn for {@code TIER_1}/{@code TIER_2} runs (their
     * VAULT_FORGE top floor otherwise leaked T4 elite guards, elite-tier chests and sealed-tome
     * rates into low tiers). A {@code null} tier keeps the legacy unspecified behaviour.
     */
    public static boolean isEligibleForTier(RaidRoomTemplate template, RaidTier tier) {
        Objects.requireNonNull(template, "template");
        if (tier == RaidTier.TIER_1 || tier == RaidTier.TIER_2) {
            return template.lootTier() != RaidLootTier.TIER_4_ELITE_VAULT;
        }
        return true;
    }

    /**
     * Returns the templates for {@code (theme, moduleType)} eligible for {@code tier}
     * (B-230). {@code null} tier returns the full legacy pool; T3/T4 behaviour is unchanged.
     */
    public static List<RaidRoomTemplate> templatesFor(
            RaidFloorTheme theme, RaidModuleType moduleType, RaidTier tier) {
        List<RaidRoomTemplate> all = templatesFor(theme, moduleType);
        if (tier == null || tier == RaidTier.TIER_3 || tier == RaidTier.TIER_4) {
            return all;
        }
        List<RaidRoomTemplate> eligible = new ArrayList<>(all.size());
        for (RaidRoomTemplate template : all) {
            if (isEligibleForTier(template, tier)) {
                eligible.add(template);
            }
        }
        return List.copyOf(eligible);
    }

    /**
     * Deterministically selects one template for {@code (theme, moduleType)} using integer weight
     * normalization and stateless SplitMix64 mixing of {@code roomSeed}.
     */
    public static RaidRoomTemplate selectTemplate(
            RaidFloorTheme theme, RaidModuleType moduleType, long roomSeed) {
        return selectTemplate(theme, moduleType, roomSeed, null);
    }

    /**
     * Tier-aware deterministic selection (B-230). For {@code TIER_1}/{@code TIER_2} the
     * {@code TIER_4_ELITE_VAULT} templates are excluded from the candidate pool (weights are
     * renormalized over the eligible pool only, so no room seed can land on an elite template);
     * for {@code TIER_3}/{@code TIER_4}/{@code null} this is identical to the legacy selection.
     */
    public static RaidRoomTemplate selectTemplate(
            RaidFloorTheme theme, RaidModuleType moduleType, long roomSeed, RaidTier tier) {
        List<RaidRoomTemplate> candidates = templatesFor(theme, moduleType, tier);
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException(
                    "No room template registered for theme=" + theme + " moduleType=" + moduleType);
        }
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        int totalWeight = 0;
        for (RaidRoomTemplate candidate : candidates) {
            totalWeight += candidate.weight();
        }
        int roll = (int) Long.remainderUnsigned(mix64(roomSeed), totalWeight);
        int cumulative = 0;
        for (RaidRoomTemplate candidate : candidates) {
            cumulative += candidate.weight();
            if (roll < cumulative) {
                return candidate;
            }
        }
        return candidates.get(candidates.size() - 1);
    }

    /** Derives an isolated per-cell room seed with no shared Random state across cells. */
    public static long roomSeed(long layoutSeed, int floor, int cellX, int cellZ) {
        long mixed = layoutSeed ^ ROOM_SEED_SALT;
        mixed = mix64(mixed ^ (floor * 0x9E3779B97F4A7C15L));
        mixed = mix64(mixed ^ (cellX * 0xBF58476D1CE4E5B9L));
        mixed = mix64(mixed ^ (cellZ * 0x94D049BB133111EBL));
        return mixed;
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static InteriorSpec spec(
            WallProp wallProp,
            int maxWallFaces,
            boolean preferOppositeWalls,
            boolean smallRoomMaxTwoBarrels,
            QuadrantProp primaryProp,
            List<Quadrant> primaryPropQuadrants,
            QuadrantProp secondaryProp,
            List<Quadrant> secondaryPropQuadrants,
            SeDisplay seDisplay,
            LightMode lightMode,
            Material floorPatternOverride,
            boolean mossFreeFloor,
            boolean chiseledNonDoorPerimeter) {
        return new InteriorSpec(
                wallProp,
                maxWallFaces,
                preferOppositeWalls,
                smallRoomMaxTwoBarrels,
                primaryProp,
                primaryPropQuadrants,
                secondaryProp,
                secondaryPropQuadrants,
                seDisplay,
                lightMode,
                floorPatternOverride,
                mossFreeFloor,
                chiseledNonDoorPerimeter);
    }
}
