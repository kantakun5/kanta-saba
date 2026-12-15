package dev.fugu.blocks.verify;

import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.Sha256;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Core schema verifier (B-233b design 1.2/6.2): checks the REAL Core schema
 * (migrations V1..V14, 31 tables) and the INIT_EMPTY layer-A/layer-B seed
 * template -- 7 seed tables carrying their regular initial rows,
 * {@code balance_projections} carrying exactly the two zero-balance system
 * rows real {@code FuguCore.open()} seeds, and the remaining 23 business
 * tables at zero rows, with {@code fugu-blocks:*} operations/postings at
 * zero (layer B, checked separately from layer A).
 *
 * <p>Path-based entry points accept ONLY approved read-only routes:
 * a {@link SqliteReadOnlyOpener.QuiescenceProof} (immutable=1, clean quiescent
 * original) or an approved same-generation
 * {@link SqliteReadOnlyOpener.InspectionCopySet}. A direct WAL connection to
 * the running {@code fugu-core.db} original is refused by construction.
 * Connection-based overloads are for callers holding an already-approved
 * read-only (or test-only) connection.
 */
public final class CoreSchemaVerifier {
    private CoreSchemaVerifier() {}

    /** All 31 Core tables in migration order (V1..V14). */
    public static final List<String> CORE_TABLES = List.of(
            // V1
            "schema_history", "control_contract", "currencies", "accounts",
            "operations", "postings", "balance_projections", "entitlements", "claim_attempts",
            // V2
            "holds",
            // V3
            "price_oracle_catalog", "price_oracle_apply_log",
            // V4
            "login_reward_eligible", "login_reward_claims",
            // V5
            "login_reward_milestones",
            // V6
            "online_bonus_state", "online_bonus_day",
            // V7
            "daily_shared_assignment", "daily_personal_assignment",
            "daily_progress", "daily_claims",
            // V8
            "server_day_state",
            // V9
            "item_trade_log",
            // V10
            "item_holdings",
            // V11
            "jobs_daily_income",
            // V12
            "price_oracle_control", "price_oracle_dirty",
            // V13
            "trader_player_state", "trader_purchase_count",
            // V14
            "trader_player_unlock", "trader_global_stock");

    /** The 7 tables carrying regular initial seed rows. */
    public static final List<String> SEED_TABLES = List.of(
            "schema_history", "control_contract", "currencies", "accounts",
            "server_day_state", "price_oracle_control", "price_oracle_catalog");

    /** Exact declared columns (cid order) for every Core table. */
    public static final Map<String, List<String>> EXPECTED_COLUMNS = buildColumns();

    /** Migration descriptions recorded in schema_history (MigrationRunner). */
    public static final List<String> EXPECTED_SCHEMA_HISTORY = List.of(
            "V1__init", "V2__trade_holds", "V3__price_oracle", "V4__login_reward_claims",
            "V5__login_reward_milestones", "V6__online_bonus", "V7__daily_challenge",
            "V8__server_day", "V9__item_trade_log", "V10__item_holdings",
            "V11__jobs_daily_income", "V12__price_oracle_jev", "V13__trader_player_state",
            "V14__trader_unlock_and_stock");

    /**
     * Expected INIT_EMPTY {@code price_oracle_catalog} seed prices as
     * {@code targetId=price} entries separated by ';': the union of
     * {@code PriceOracleCore.BASE_TABLE} (which takes precedence on overlap)
     * and {@code /prices/oracle-base.csv}, exactly as
     * {@code PriceOracleCore.ensureSeedCatalog()} seeds them
     * (version=0, last_proposal_id='seed', updated_by='core-seed'). Frozen with
     * the INIT_EMPTY template: a seed change in Core must update this data in
     * the same reviewed change.
     */
    private static final String EXPECTED_CATALOG_DATA = """
minecraft:diamond=375.0;minecraft:iron_ingot=10.0;minecraft:gold_ingot=25.0;minecraft:copper_ingot=3.0;minecraft:coal=2.0;minecraft:charcoal=2.0;
minecraft:redstone=3.0;minecraft:lapis_lazuli=4.0;minecraft:emerald=80.0;minecraft:quartz=6.0;minecraft:netherite_scrap=2500.0;minecraft:oak_log=4.0;
minecraft:spruce_log=4.0;minecraft:oak_planks=1.0;minecraft:cobblestone=0.5;minecraft:stone=0.8;minecraft:dirt=0.2;minecraft:sand=0.4;
minecraft:gravel=0.4;minecraft:glass=1.2;minecraft:netherrack=0.3;minecraft:end_stone=2.0;minecraft:bread=3.0;minecraft:wheat=1.5;
minecraft:carrot=1.2;minecraft:potato=1.2;minecraft:sugar_cane=1.5;minecraft:pumpkin=5.0;minecraft:melon_slice=0.8;minecraft:beef=4.0;
minecraft:porkchop=4.0;minecraft:chicken=3.0;minecraft:string=2.5;minecraft:leather=6.0;minecraft:bone=2.0;minecraft:gunpowder=8.0;
minecraft:rotten_flesh=0.8;minecraft:ender_pearl=125.0;minecraft:blaze_rod=250.0;minecraft:slime_ball=40.0;minecraft:feather=1.0;minecraft:spider_eye=3.0;
minecraft:elytra=15000.0;minecraft:netherite_ingot=10000.0;minecraft:mace=8750.0;minecraft:heavy_core=7500.0;minecraft:nether_star=6250.0;minecraft:enchanted_golden_apple=5000.0;
minecraft:conduit=4000.0;minecraft:netherite_upgrade_smithing_template=3125.0;minecraft:ancient_debris=2400.0;minecraft:trident=1875.0;minecraft:wither_skeleton_skull=1750.0;minecraft:heart_of_the_sea=1250.0;
minecraft:shulker_shell=1000.0;minecraft:totem_of_undying=625.0;minecraft:ghast_tear=625.0;minecraft:echo_shard=625.0;minecraft:sponge=625.0;minecraft:wet_sponge=625.0;
minecraft:golden_apple=250.0;minecraft:nautilus_shell=250.0;minecraft:phantom_membrane=250.0;minecraft:ender_eye=250.0;minecraft:breeze_rod=250.0;minecraft:dragon_breath=125.0;
minecraft:rabbit_foot=40.0;minecraft:prismarine_crystals=40.0;minecraft:prismarine_shard=15.0;minecraft:honey_bottle=15.0;minecraft:honeycomb=10.0;minecraft:amethyst_shard=10.0;
minecraft:acacia_boat=7.20;minecraft:acacia_button=1.44;minecraft:acacia_chest_boat=20.16;minecraft:acacia_door=2.88;minecraft:acacia_fence=2.40;minecraft:acacia_fence_gate=5.76;
minecraft:acacia_hanging_sign=10.00;minecraft:acacia_leaves=0.30;minecraft:acacia_log=4.00;minecraft:acacia_planks=1.20;minecraft:acacia_pressure_plate=2.88;minecraft:acacia_sapling=0.50;
minecraft:acacia_shelf=10.00;minecraft:acacia_sign=3.12;minecraft:acacia_slab=0.72;minecraft:acacia_stairs=2.16;minecraft:acacia_trapdoor=4.32;minecraft:acacia_wood=4.00;
minecraft:activator_rail=13.10;minecraft:allium=0.50;minecraft:amethyst_block=40.00;minecraft:amethyst_cluster=40.00;minecraft:andesite=4.98;minecraft:andesite_slab=2.99;
minecraft:andesite_stairs=5.98;minecraft:andesite_wall=5.98;minecraft:angler_pottery_sherd=100.00;minecraft:anvil=436.80;minecraft:apple=10.00;minecraft:archer_pottery_sherd=100.00;
minecraft:armadillo_scute=50.00;minecraft:armor_stand=5.02;minecraft:arms_up_pottery_sherd=100.00;minecraft:arrow=1.08;minecraft:axolotl_bucket=100.00;minecraft:azalea=0.50;
minecraft:azalea_leaves=0.30;minecraft:azure_bluet=0.50;minecraft:baked_potato=1.44;minecraft:bamboo=1.00;minecraft:bamboo_block=3.00;minecraft:bamboo_button=2.16;
minecraft:bamboo_chest_raft=24.48;minecraft:bamboo_door=4.32;minecraft:bamboo_fence=3.36;minecraft:bamboo_fence_gate=7.20;minecraft:bamboo_hanging_sign=2.00;minecraft:bamboo_mosaic=2.59;
minecraft:bamboo_mosaic_slab=1.55;minecraft:bamboo_mosaic_stairs=4.66;minecraft:bamboo_planks=1.80;minecraft:bamboo_pressure_plate=4.32;minecraft:bamboo_raft=10.80;minecraft:bamboo_shelf=2.00;
minecraft:bamboo_sign=4.56;minecraft:bamboo_slab=1.08;minecraft:bamboo_stairs=3.24;minecraft:bamboo_trapdoor=6.48;minecraft:barrel=8.64;minecraft:basalt=2.00;
minecraft:beacon=7525.20;minecraft:bee_nest=50.00;minecraft:beehive=43.20;minecraft:beetroot=1.20;minecraft:beetroot_seeds=1.00;minecraft:beetroot_soup=9.84;
minecraft:bell=20.00;minecraft:big_dripleaf=0.50;minecraft:birch_boat=7.20;minecraft:birch_button=1.44;minecraft:birch_chest_boat=20.16;minecraft:birch_door=2.88;
minecraft:birch_fence=2.40;minecraft:birch_fence_gate=5.76;minecraft:birch_hanging_sign=10.00;minecraft:birch_leaves=0.30;minecraft:birch_log=4.00;minecraft:birch_planks=1.20;
minecraft:birch_pressure_plate=2.88;minecraft:birch_sapling=0.50;minecraft:birch_shelf=10.00;minecraft:birch_sign=3.12;minecraft:birch_slab=0.72;minecraft:birch_stairs=2.16;
minecraft:birch_trapdoor=4.32;minecraft:birch_wood=4.00;minecraft:black_banner=108.00;minecraft:black_bed=59.04;minecraft:black_bundle=12.00;minecraft:black_candle=18.48;
minecraft:black_carpet=12.00;minecraft:black_concrete=0.64;minecraft:black_concrete_powder=0.54;minecraft:black_dye=0.40;minecraft:black_glazed_terracotta=8.72;minecraft:black_harness=42.48;
minecraft:black_shulker_box=2411.52;minecraft:black_stained_glass=1.50;minecraft:black_stained_glass_pane=0.67;minecraft:black_terracotta=7.27;minecraft:black_wool=15.00;minecraft:blackstone=2.00;
minecraft:blackstone_slab=1.00;minecraft:blackstone_stairs=2.00;minecraft:blackstone_wall=2.00;minecraft:blade_pottery_sherd=100.00;minecraft:blast_furnace=69.22;minecraft:blaze_powder=100.00;
minecraft:blue_banner=108.00;minecraft:blue_bed=61.92;minecraft:blue_bundle=12.00;minecraft:blue_candle=18.48;minecraft:blue_carpet=12.00;minecraft:blue_concrete=0.64;
minecraft:blue_concrete_powder=0.54;minecraft:blue_dye=0.40;minecraft:blue_egg=50.00;minecraft:blue_glazed_terracotta=9.16;minecraft:blue_harness=42.48;minecraft:blue_ice=20.00;
minecraft:blue_orchid=0.50;minecraft:blue_shulker_box=2411.52;minecraft:blue_stained_glass=1.50;minecraft:blue_stained_glass_pane=0.67;minecraft:blue_terracotta=7.63;minecraft:blue_wool=15.00;
minecraft:bolt_armor_trim_smithing_template=2000.00;minecraft:bone_block=10.80;minecraft:bone_meal=1.00;minecraft:book=5.00;minecraft:bookshelf=25.20;minecraft:bordure_indented_banner_pattern=250.00;
minecraft:bow=11.16;minecraft:bowl=1.00;minecraft:brain_coral=20.00;minecraft:brain_coral_block=20.00;minecraft:brain_coral_fan=20.00;minecraft:brewer_pottery_sherd=100.00;
minecraft:brewing_stand=301.80;minecraft:brick=2.00;minecraft:brick_slab=5.76;minecraft:brick_stairs=11.52;minecraft:brick_wall=11.52;minecraft:bricks=9.60;
minecraft:brown_banner=108.00;minecraft:brown_bed=59.04;minecraft:brown_bundle=12.00;minecraft:brown_candle=18.48;minecraft:brown_carpet=12.00;minecraft:brown_concrete=0.64;
minecraft:brown_concrete_powder=0.54;minecraft:brown_dye=0.40;minecraft:brown_egg=50.00;minecraft:brown_glazed_terracotta=8.72;minecraft:brown_harness=42.48;minecraft:brown_mushroom=5.00;
minecraft:brown_mushroom_block=2.00;minecraft:brown_shulker_box=2411.52;minecraft:brown_stained_glass=1.50;minecraft:brown_stained_glass_pane=0.67;minecraft:brown_terracotta=7.27;minecraft:brown_wool=15.00;
minecraft:brush=5.52;minecraft:bubble_coral=20.00;minecraft:bubble_coral_block=20.00;minecraft:bubble_coral_fan=20.00;minecraft:bucket=36.00;minecraft:budding_amethyst=10000.00;
minecraft:bundle=10.20;minecraft:burn_pottery_sherd=100.00;minecraft:bush=0.30;minecraft:cactus=2.00;minecraft:cactus_flower=0.50;minecraft:cake=369.00;
minecraft:calcite=10.00;minecraft:calibrated_sculk_sensor=300.00;minecraft:campfire=18.96;minecraft:candle=15.00;minecraft:carrot_on_a_stick=11.23;minecraft:cartography_table=9.60;
minecraft:carved_pumpkin=5.00;minecraft:cauldron=84.00;minecraft:chainmail_boots=500.00;minecraft:chainmail_chestplate=800.00;minecraft:chainmail_helmet=500.00;minecraft:chainmail_leggings=700.00;
minecraft:cherry_boat=7.20;minecraft:cherry_button=1.44;minecraft:cherry_chest_boat=20.16;minecraft:cherry_door=2.88;minecraft:cherry_fence=2.40;minecraft:cherry_fence_gate=5.76;
minecraft:cherry_hanging_sign=10.00;minecraft:cherry_leaves=0.30;minecraft:cherry_log=4.00;minecraft:cherry_planks=1.20;minecraft:cherry_pressure_plate=2.88;minecraft:cherry_sapling=0.50;
minecraft:cherry_shelf=10.00;minecraft:cherry_sign=3.12;minecraft:cherry_slab=0.72;minecraft:cherry_stairs=2.16;minecraft:cherry_trapdoor=4.32;minecraft:cherry_wood=4.00;
minecraft:chest=9.60;minecraft:chest_minecart=83.52;minecraft:chipped_anvil=300.00;minecraft:chiseled_bookshelf=9.36;minecraft:chiseled_cinnabar=10.00;minecraft:chiseled_copper=9.72;
minecraft:chiseled_deepslate=1.20;minecraft:chiseled_nether_bricks=11.52;minecraft:chiseled_polished_blackstone=2.00;minecraft:chiseled_quartz_block=34.56;minecraft:chiseled_red_sandstone=10.00;minecraft:chiseled_resin_bricks=2.00;
minecraft:chiseled_sandstone=2.30;minecraft:chiseled_stone_bricks=0.96;minecraft:chiseled_sulfur=10.00;minecraft:chiseled_tuff=1.50;minecraft:chiseled_tuff_bricks=1.50;minecraft:chorus_flower=50.00;
minecraft:chorus_fruit=10.00;minecraft:chorus_plant=10.00;minecraft:cinnabar=10.00;minecraft:cinnabar_brick_slab=1.00;minecraft:cinnabar_brick_stairs=2.00;minecraft:cinnabar_brick_wall=2.00;
minecraft:cinnabar_bricks=2.00;minecraft:cinnabar_slab=2.00;minecraft:cinnabar_stairs=2.00;minecraft:cinnabar_wall=2.00;minecraft:clay=4.80;minecraft:clay_ball=1.00;
minecraft:clock=123.60;minecraft:closed_eyeblossom=0.50;minecraft:coal_block=21.60;minecraft:coal_ore=2.00;minecraft:coarse_dirt=0.36;minecraft:coast_armor_trim_smithing_template=2000.00;
minecraft:cobbled_deepslate=1.00;minecraft:cobbled_deepslate_slab=0.60;minecraft:cobbled_deepslate_stairs=1.20;minecraft:cobbled_deepslate_wall=1.20;minecraft:cobblestone_slab=0.30;minecraft:cobblestone_stairs=0.60;
minecraft:cobblestone_wall=0.60;minecraft:cobweb=10.00;minecraft:cocoa_beans=2.00;minecraft:cod=10.00;minecraft:cod_bucket=100.00;minecraft:comparator=25.63;
minecraft:compass=51.60;minecraft:composter=5.04;minecraft:cooked_beef=4.80;minecraft:cooked_chicken=3.60;minecraft:cooked_cod=20.00;minecraft:cooked_mutton=4.00;
minecraft:cooked_porkchop=4.80;minecraft:cooked_rabbit=4.00;minecraft:cooked_salmon=20.00;minecraft:cookie=0.75;minecraft:copper_axe=12.24;minecraft:copper_bars=1.35;
minecraft:copper_block=32.40;minecraft:copper_boots=14.40;minecraft:copper_bulb=105.06;minecraft:copper_chain=4.56;minecraft:copper_chest=40.32;minecraft:copper_chestplate=28.80;
minecraft:copper_door=7.20;minecraft:copper_golem_statue=33.00;minecraft:copper_grate=9.72;minecraft:copper_helmet=18.00;minecraft:copper_hoe=8.64;minecraft:copper_horse_armor=1000.00;
minecraft:copper_lantern=4.92;minecraft:copper_leggings=25.20;minecraft:copper_nautilus_armor=200.00;minecraft:copper_nugget=0.40;minecraft:copper_ore=2.00;minecraft:copper_pickaxe=12.24;
minecraft:copper_shovel=5.04;minecraft:copper_spear=5.04;minecraft:copper_sword=7.92;minecraft:copper_torch=0.90;minecraft:copper_trapdoor=14.40;minecraft:cornflower=0.50;
minecraft:cracked_deepslate_bricks=1.44;minecraft:cracked_deepslate_tiles=1.44;minecraft:cracked_nether_bricks=11.52;minecraft:cracked_polished_blackstone_bricks=2.00;minecraft:cracked_stone_bricks=1.15;minecraft:crafter=82.32;
minecraft:crafting_table=4.80;minecraft:creaking_heart=1000.00;minecraft:creeper_banner_pattern=250.00;minecraft:creeper_head=500.00;minecraft:crimson_button=1.44;minecraft:crimson_door=2.88;
minecraft:crimson_fence=2.40;minecraft:crimson_fence_gate=5.76;minecraft:crimson_fungus=5.00;minecraft:crimson_hanging_sign=10.00;minecraft:crimson_hyphae=4.00;minecraft:crimson_nylium=0.50;
minecraft:crimson_planks=1.20;minecraft:crimson_pressure_plate=2.88;minecraft:crimson_roots=0.40;minecraft:crimson_shelf=10.00;minecraft:crimson_sign=3.12;minecraft:crimson_slab=0.72;
minecraft:crimson_stairs=2.16;minecraft:crimson_stem=4.00;minecraft:crimson_trapdoor=4.32;minecraft:crossbow=28.51;minecraft:crying_obsidian=10.00;minecraft:cut_copper=9.72;
minecraft:cut_copper_slab=4.86;minecraft:cut_copper_stairs=9.72;minecraft:cut_red_sandstone=10.00;minecraft:cut_red_sandstone_slab=2.00;minecraft:cut_sandstone=2.30;minecraft:cut_sandstone_slab=1.15;
minecraft:cyan_banner=108.00;minecraft:cyan_bed=61.34;minecraft:cyan_bundle=12.00;minecraft:cyan_candle=18.48;minecraft:cyan_carpet=12.00;minecraft:cyan_concrete=0.64;
minecraft:cyan_concrete_powder=0.54;minecraft:cyan_dye=0.40;minecraft:cyan_glazed_terracotta=9.07;minecraft:cyan_harness=42.48;minecraft:cyan_shulker_box=2411.52;minecraft:cyan_stained_glass=1.50;
minecraft:cyan_stained_glass_pane=0.67;minecraft:cyan_terracotta=7.56;minecraft:cyan_wool=15.00;minecraft:damaged_anvil=200.00;minecraft:dandelion=0.50;minecraft:danger_pottery_sherd=100.00;
minecraft:dark_oak_boat=7.20;minecraft:dark_oak_button=1.44;minecraft:dark_oak_chest_boat=20.16;minecraft:dark_oak_door=2.88;minecraft:dark_oak_fence=2.40;minecraft:dark_oak_fence_gate=5.76;
minecraft:dark_oak_hanging_sign=10.00;minecraft:dark_oak_leaves=0.30;minecraft:dark_oak_log=4.00;minecraft:dark_oak_planks=1.20;minecraft:dark_oak_pressure_plate=2.88;minecraft:dark_oak_sapling=0.50;
minecraft:dark_oak_shelf=10.00;minecraft:dark_oak_sign=3.12;minecraft:dark_oak_slab=0.72;minecraft:dark_oak_stairs=2.16;minecraft:dark_oak_trapdoor=4.32;minecraft:dark_oak_wood=4.00;
minecraft:dark_prismarine=12.00;minecraft:dark_prismarine_slab=7.20;minecraft:dark_prismarine_stairs=14.40;minecraft:daylight_detector=28.08;minecraft:dead_brain_coral=20.00;minecraft:dead_brain_coral_block=20.00;
minecraft:dead_brain_coral_fan=20.00;minecraft:dead_bubble_coral=20.00;minecraft:dead_bubble_coral_block=20.00;minecraft:dead_bubble_coral_fan=20.00;minecraft:dead_bush=0.30;minecraft:dead_fire_coral=20.00;
minecraft:dead_fire_coral_block=20.00;minecraft:dead_fire_coral_fan=20.00;minecraft:dead_horn_coral=20.00;minecraft:dead_horn_coral_block=20.00;minecraft:dead_horn_coral_fan=20.00;minecraft:dead_tube_coral=20.00;
minecraft:dead_tube_coral_block=20.00;minecraft:dead_tube_coral_fan=20.00;minecraft:decorated_pot=9.60;minecraft:deepslate=1.00;minecraft:deepslate_brick_slab=0.60;minecraft:deepslate_brick_stairs=1.20;
minecraft:deepslate_brick_wall=1.20;minecraft:deepslate_bricks=1.20;minecraft:deepslate_coal_ore=2.00;minecraft:deepslate_copper_ore=2.00;minecraft:deepslate_diamond_ore=375.00;minecraft:deepslate_emerald_ore=80.00;
minecraft:deepslate_gold_ore=20.00;minecraft:deepslate_iron_ore=8.00;minecraft:deepslate_lapis_ore=4.00;minecraft:deepslate_redstone_ore=3.00;minecraft:deepslate_tile_slab=0.60;minecraft:deepslate_tile_stairs=1.20;
minecraft:deepslate_tile_wall=1.20;minecraft:deepslate_tiles=1.20;minecraft:detector_rail=12.98;minecraft:diamond_axe=1351.44;minecraft:diamond_block=4050.00;minecraft:diamond_boots=1800.00;
minecraft:diamond_chestplate=3600.00;minecraft:diamond_helmet=2250.00;minecraft:diamond_hoe=901.44;minecraft:diamond_horse_armor=1000.00;minecraft:diamond_leggings=3150.00;minecraft:diamond_nautilus_armor=2000.00;
minecraft:diamond_ore=375.00;minecraft:diamond_pickaxe=1351.44;minecraft:diamond_shovel=451.44;minecraft:diamond_spear=451.44;minecraft:diamond_sword=900.72;minecraft:diorite=7.80;
minecraft:diorite_slab=4.68;minecraft:diorite_stairs=9.36;minecraft:diorite_wall=9.36;minecraft:dirt_path=0.20;minecraft:disc_fragment_5=100.00;minecraft:dispenser=21.19;
minecraft:dragon_egg=5000.00;minecraft:dragon_head=5000.00;minecraft:dried_ghast=100.00;minecraft:dried_kelp=1.50;minecraft:dried_kelp_block=16.20;minecraft:dripstone_block=2.00;
minecraft:dropper=7.80;minecraft:dune_armor_trim_smithing_template=2000.00;minecraft:egg=1.00;minecraft:emerald_block=864.00;minecraft:emerald_ore=80.00;minecraft:enchanted_book=10.00;
minecraft:enchanting_table=930.00;minecraft:end_crystal=1060.08;minecraft:end_rod=78.00;minecraft:end_stone_brick_slab=1.20;minecraft:end_stone_brick_stairs=2.40;minecraft:end_stone_brick_wall=2.40;
minecraft:end_stone_bricks=2.40;minecraft:ender_chest=348.00;minecraft:experience_bottle=50.00;minecraft:explorer_pottery_sherd=100.00;minecraft:exposed_chiseled_copper=8.25;minecraft:exposed_copper=33.00;
minecraft:exposed_copper_bars=33.00;minecraft:exposed_copper_bulb=33.00;minecraft:exposed_copper_chain=33.00;minecraft:exposed_copper_chest=33.00;minecraft:exposed_copper_door=2.00;minecraft:exposed_copper_golem_statue=33.00;
minecraft:exposed_copper_grate=8.25;minecraft:exposed_copper_lantern=33.00;minecraft:exposed_copper_trapdoor=2.00;minecraft:exposed_cut_copper=8.25;minecraft:exposed_cut_copper_slab=2.00;minecraft:exposed_cut_copper_stairs=2.00;
minecraft:exposed_lightning_rod=33.00;minecraft:eye_armor_trim_smithing_template=2000.00;minecraft:farmland=0.20;minecraft:fermented_spider_eye=10.00;minecraft:fern=0.30;minecraft:field_masoned_banner_pattern=13.92;
minecraft:filled_map=50.00;minecraft:fire_charge=44.00;minecraft:fire_coral=20.00;minecraft:fire_coral_block=20.00;minecraft:fire_coral_fan=20.00;minecraft:firefly_bush=0.50;
minecraft:firework_rocket=4.00;minecraft:firework_star=10.00;minecraft:fishing_rod=8.16;minecraft:fletching_table=9.60;minecraft:flint=2.00;minecraft:flint_and_steel=14.40;
minecraft:flow_armor_trim_smithing_template=2000.00;minecraft:flow_banner_pattern=250.00;minecraft:flow_pottery_sherd=100.00;minecraft:flower_banner_pattern=250.00;minecraft:flower_pot=7.20;minecraft:flowering_azalea=0.50;
minecraft:flowering_azalea_leaves=0.30;minecraft:friend_pottery_sherd=100.00;minecraft:frogspawn=20.00;minecraft:furnace=4.80;minecraft:furnace_minecart=77.76;minecraft:gilded_blackstone=2.00;
minecraft:glass_bottle=2.00;minecraft:glass_pane=0.54;minecraft:glistering_melon_slice=27.84;minecraft:globe_banner_pattern=250.00;minecraft:glow_berries=2.00;minecraft:glow_ink_sac=4.00;
minecraft:glow_item_frame=20.35;minecraft:glow_lichen=0.50;minecraft:glowstone=16.00;minecraft:glowstone_dust=4.00;minecraft:goat_horn=100.00;minecraft:gold_block=270.00;
minecraft:gold_nugget=2.80;minecraft:gold_ore=20.00;minecraft:golden_axe=91.44;minecraft:golden_boots=120.00;minecraft:golden_carrot=28.32;minecraft:golden_chestplate=240.00;
minecraft:golden_dandelion=100.00;minecraft:golden_helmet=150.00;minecraft:golden_hoe=61.44;minecraft:golden_horse_armor=1000.00;minecraft:golden_leggings=210.00;minecraft:golden_nautilus_armor=800.00;
minecraft:golden_pickaxe=91.44;minecraft:golden_shovel=31.44;minecraft:golden_spear=31.44;minecraft:golden_sword=60.72;minecraft:granite=16.56;minecraft:granite_slab=9.94;
minecraft:granite_stairs=19.87;minecraft:granite_wall=19.87;minecraft:grass_block=2.00;minecraft:gray_banner=108.00;minecraft:gray_bed=58.75;minecraft:gray_bundle=12.00;
minecraft:gray_candle=18.48;minecraft:gray_carpet=12.00;minecraft:gray_concrete=0.64;minecraft:gray_concrete_powder=0.54;minecraft:gray_dye=0.40;minecraft:gray_glazed_terracotta=8.69;
minecraft:gray_harness=42.48;minecraft:gray_shulker_box=2411.52;minecraft:gray_stained_glass=1.50;minecraft:gray_stained_glass_pane=0.67;minecraft:gray_terracotta=7.24;minecraft:gray_wool=15.00;
minecraft:green_banner=108.00;minecraft:green_bed=59.04;minecraft:green_bundle=12.00;minecraft:green_candle=18.48;minecraft:green_carpet=12.00;minecraft:green_concrete=0.64;
minecraft:green_concrete_powder=0.54;minecraft:green_dye=0.40;minecraft:green_glazed_terracotta=8.72;minecraft:green_harness=42.48;minecraft:green_shulker_box=2411.52;minecraft:green_stained_glass=1.50;
minecraft:green_stained_glass_pane=0.67;minecraft:green_terracotta=7.27;minecraft:green_wool=15.00;minecraft:grindstone=4.42;minecraft:guster_banner_pattern=250.00;minecraft:guster_pottery_sherd=100.00;
minecraft:hanging_roots=0.30;minecraft:hay_block=16.20;minecraft:heart_pottery_sherd=100.00;minecraft:heartbreak_pottery_sherd=100.00;minecraft:heavy_weighted_pressure_plate=24.00;minecraft:honey_block=72.00;
minecraft:honeycomb_block=48.00;minecraft:hopper=71.52;minecraft:hopper_minecart=157.82;minecraft:horn_coral=20.00;minecraft:horn_coral_block=20.00;minecraft:horn_coral_fan=20.00;
minecraft:host_armor_trim_smithing_template=2000.00;minecraft:howl_pottery_sherd=100.00;minecraft:ice=0.20;minecraft:infested_chiseled_stone_bricks=2.00;minecraft:infested_cobblestone=0.50;minecraft:infested_cracked_stone_bricks=2.00;
minecraft:infested_deepslate=1.50;minecraft:infested_mossy_stone_bricks=2.00;minecraft:infested_stone=0.80;minecraft:infested_stone_bricks=2.00;minecraft:ink_sac=2.00;minecraft:iron_axe=37.44;
minecraft:iron_bars=4.50;minecraft:iron_block=108.00;minecraft:iron_boots=48.00;minecraft:iron_chain=14.64;minecraft:iron_chestplate=96.00;minecraft:iron_door=24.00;
minecraft:iron_helmet=60.00;minecraft:iron_hoe=25.44;minecraft:iron_horse_armor=1000.00;minecraft:iron_leggings=84.00;minecraft:iron_nautilus_armor=500.00;minecraft:iron_nugget=1.10;
minecraft:iron_ore=8.00;minecraft:iron_pickaxe=37.44;minecraft:iron_shovel=13.44;minecraft:iron_spear=13.44;minecraft:iron_sword=24.72;minecraft:iron_trapdoor=48.00;
minecraft:item_frame=12.96;minecraft:jack_o_lantern=5.80;minecraft:jukebox=459.60;minecraft:jungle_boat=7.20;minecraft:jungle_button=1.44;minecraft:jungle_chest_boat=20.16;
minecraft:jungle_door=2.88;minecraft:jungle_fence=2.40;minecraft:jungle_fence_gate=5.76;minecraft:jungle_hanging_sign=10.00;minecraft:jungle_leaves=0.30;minecraft:jungle_log=4.00;
minecraft:jungle_planks=1.20;minecraft:jungle_pressure_plate=2.88;minecraft:jungle_sapling=0.50;minecraft:jungle_shelf=10.00;minecraft:jungle_sign=3.12;minecraft:jungle_slab=0.72;
minecraft:jungle_stairs=2.16;minecraft:jungle_trapdoor=4.32;minecraft:jungle_wood=4.00;minecraft:kelp=1.00;minecraft:ladder=1.68;minecraft:lantern=11.50;
minecraft:lapis_block=43.20;minecraft:lapis_ore=4.00;minecraft:large_amethyst_bud=40.00;minecraft:large_fern=0.40;minecraft:lava_bucket=100.00;minecraft:lead=7.50;
minecraft:leaf_litter=0.30;minecraft:leather_boots=28.80;minecraft:leather_chestplate=57.60;minecraft:leather_helmet=36.00;minecraft:leather_horse_armor=50.40;minecraft:leather_leggings=50.40;
minecraft:lectern=33.12;minecraft:lever=1.32;minecraft:light_blue_banner=108.00;minecraft:light_blue_bed=60.48;minecraft:light_blue_bundle=12.00;minecraft:light_blue_candle=18.48;
minecraft:light_blue_carpet=12.00;minecraft:light_blue_concrete=0.64;minecraft:light_blue_concrete_powder=0.54;minecraft:light_blue_dye=0.40;minecraft:light_blue_glazed_terracotta=8.94;minecraft:light_blue_harness=42.48;
minecraft:light_blue_shulker_box=2411.52;minecraft:light_blue_stained_glass=1.50;minecraft:light_blue_stained_glass_pane=0.67;minecraft:light_blue_terracotta=7.45;minecraft:light_blue_wool=15.00;minecraft:light_gray_banner=108.00;
minecraft:light_gray_bed=58.46;minecraft:light_gray_bundle=12.00;minecraft:light_gray_candle=18.48;minecraft:light_gray_carpet=12.00;minecraft:light_gray_concrete=0.64;minecraft:light_gray_concrete_powder=0.54;
minecraft:light_gray_dye=0.40;minecraft:light_gray_glazed_terracotta=8.64;minecraft:light_gray_harness=42.48;minecraft:light_gray_shulker_box=2411.52;minecraft:light_gray_stained_glass=1.50;minecraft:light_gray_stained_glass_pane=0.67;
minecraft:light_gray_terracotta=7.20;minecraft:light_gray_wool=15.00;minecraft:light_weighted_pressure_plate=60.00;minecraft:lightning_rod=10.80;minecraft:lilac=0.80;minecraft:lily_of_the_valley=0.50;
minecraft:lily_pad=0.50;minecraft:lime_banner=108.00;minecraft:lime_bed=58.75;minecraft:lime_bundle=12.00;minecraft:lime_candle=18.48;minecraft:lime_carpet=12.00;
minecraft:lime_concrete=0.64;minecraft:lime_concrete_powder=0.54;minecraft:lime_dye=0.40;minecraft:lime_glazed_terracotta=8.69;minecraft:lime_harness=42.48;minecraft:lime_shulker_box=2411.52;
minecraft:lime_stained_glass=1.50;minecraft:lime_stained_glass_pane=0.67;minecraft:lime_terracotta=7.24;minecraft:lime_wool=15.00;minecraft:lingering_potion=100.00;minecraft:lodestone=21.22;
minecraft:loom=8.40;minecraft:magenta_banner=108.00;minecraft:magenta_bed=59.35;minecraft:magenta_bundle=12.00;minecraft:magenta_candle=18.48;minecraft:magenta_carpet=12.00;
minecraft:magenta_concrete=0.64;minecraft:magenta_concrete_powder=0.54;minecraft:magenta_dye=0.40;minecraft:magenta_glazed_terracotta=8.77;minecraft:magenta_harness=42.48;minecraft:magenta_shulker_box=2411.52;
minecraft:magenta_stained_glass=1.50;minecraft:magenta_stained_glass_pane=0.67;minecraft:magenta_terracotta=7.31;minecraft:magenta_wool=15.00;minecraft:magma_block=240.00;minecraft:magma_cream=50.00;
minecraft:mangrove_boat=7.20;minecraft:mangrove_button=1.44;minecraft:mangrove_chest_boat=20.16;minecraft:mangrove_door=2.88;minecraft:mangrove_fence=2.40;minecraft:mangrove_fence_gate=5.76;
minecraft:mangrove_hanging_sign=10.00;minecraft:mangrove_leaves=0.30;minecraft:mangrove_log=4.00;minecraft:mangrove_planks=1.20;minecraft:mangrove_pressure_plate=2.88;minecraft:mangrove_propagule=0.50;
minecraft:mangrove_roots=0.50;minecraft:mangrove_shelf=10.00;minecraft:mangrove_sign=3.12;minecraft:mangrove_slab=0.72;minecraft:mangrove_stairs=2.16;minecraft:mangrove_trapdoor=4.32;
minecraft:mangrove_wood=4.00;minecraft:map=81.12;minecraft:medium_amethyst_bud=40.00;minecraft:melon=5.00;minecraft:melon_seeds=1.00;minecraft:milk_bucket=100.00;
minecraft:minecart=60.00;minecraft:miner_pottery_sherd=100.00;minecraft:mojang_banner_pattern=6002.40;minecraft:moss_block=2.00;minecraft:moss_carpet=1.00;minecraft:mossy_cobblestone=2.00;
minecraft:mossy_cobblestone_slab=1.00;minecraft:mossy_cobblestone_stairs=2.00;minecraft:mossy_cobblestone_wall=2.00;minecraft:mossy_stone_brick_slab=1.00;minecraft:mossy_stone_brick_stairs=2.00;minecraft:mossy_stone_brick_wall=2.00;
minecraft:mossy_stone_bricks=2.00;minecraft:mourner_pottery_sherd=100.00;minecraft:mud=2.00;minecraft:mud_brick_slab=1.00;minecraft:mud_brick_stairs=2.00;minecraft:mud_brick_wall=2.00;
minecraft:mud_bricks=2.00;minecraft:muddy_mangrove_roots=2.00;minecraft:mushroom_stem=4.00;minecraft:mushroom_stew=10.00;minecraft:music_disc_11=1000.00;minecraft:music_disc_13=1000.00;
minecraft:music_disc_5=1000.00;minecraft:music_disc_blocks=1000.00;minecraft:music_disc_bounce=1000.00;minecraft:music_disc_cat=1000.00;minecraft:music_disc_chirp=1000.00;minecraft:music_disc_creator=1000.00;
minecraft:music_disc_creator_music_box=1000.00;minecraft:music_disc_far=1000.00;minecraft:music_disc_lava_chicken=1000.00;minecraft:music_disc_mall=1000.00;minecraft:music_disc_mellohi=1000.00;minecraft:music_disc_otherside=1000.00;
minecraft:music_disc_pigstep=1000.00;minecraft:music_disc_precipice=1000.00;minecraft:music_disc_relic=1000.00;minecraft:music_disc_stal=1000.00;minecraft:music_disc_strad=1000.00;minecraft:music_disc_tears=1000.00;
minecraft:music_disc_wait=1000.00;minecraft:music_disc_ward=1000.00;minecraft:mutton=10.00;minecraft:mycelium=10.00;minecraft:name_tag=2.88;minecraft:nether_brick=2.00;
minecraft:nether_brick_fence=8.48;minecraft:nether_brick_slab=5.76;minecraft:nether_brick_stairs=11.52;minecraft:nether_brick_wall=11.52;minecraft:nether_bricks=9.60;minecraft:nether_gold_ore=20.00;
minecraft:nether_quartz_ore=6.00;minecraft:nether_sprouts=0.30;minecraft:nether_wart=3.00;minecraft:nether_wart_block=32.40;minecraft:netherite_axe=17371.73;minecraft:netherite_block=108000.00;
minecraft:netherite_boots=17910.00;minecraft:netherite_chestplate=20070.00;minecraft:netherite_helmet=18450.00;minecraft:netherite_hoe=16831.73;minecraft:netherite_horse_armor=1000.00;minecraft:netherite_leggings=19530.00;
minecraft:netherite_nautilus_armor=15000.00;minecraft:netherite_pickaxe=17371.73;minecraft:netherite_shovel=16291.73;minecraft:netherite_spear=16291.73;minecraft:netherite_sword=16830.86;minecraft:note_block=13.20;
minecraft:oak_boat=6.00;minecraft:oak_button=1.20;minecraft:oak_chest_boat=18.72;minecraft:oak_door=2.40;minecraft:oak_fence=2.08;minecraft:oak_fence_gate=5.28;
minecraft:oak_hanging_sign=10.00;minecraft:oak_leaves=0.30;minecraft:oak_pressure_plate=2.40;minecraft:oak_sapling=0.50;minecraft:oak_shelf=10.00;minecraft:oak_sign=2.64;
minecraft:oak_slab=0.60;minecraft:oak_stairs=1.80;minecraft:oak_trapdoor=3.60;minecraft:oak_wood=4.00;minecraft:observer=18.00;minecraft:obsidian=5.00;
minecraft:ochre_froglight=500.00;minecraft:ominous_bottle=500.00;minecraft:ominous_trial_key=500.00;minecraft:open_eyeblossom=0.50;minecraft:orange_banner=108.00;minecraft:orange_bed=50.00;
minecraft:orange_bundle=12.00;minecraft:orange_candle=18.48;minecraft:orange_carpet=12.00;minecraft:orange_concrete=0.64;minecraft:orange_concrete_powder=0.54;minecraft:orange_dye=0.40;
minecraft:orange_glazed_terracotta=2.00;minecraft:orange_harness=42.48;minecraft:orange_shulker_box=2411.52;minecraft:orange_stained_glass=1.50;minecraft:orange_stained_glass_pane=0.67;minecraft:orange_terracotta=2.00;
minecraft:orange_tulip=0.50;minecraft:orange_wool=15.00;minecraft:oxeye_daisy=0.50;minecraft:oxidized_chiseled_copper=8.25;minecraft:oxidized_copper=33.00;minecraft:oxidized_copper_bars=33.00;
minecraft:oxidized_copper_bulb=33.00;minecraft:oxidized_copper_chain=33.00;minecraft:oxidized_copper_chest=33.00;minecraft:oxidized_copper_door=2.00;minecraft:oxidized_copper_golem_statue=33.00;minecraft:oxidized_copper_grate=8.25;
minecraft:oxidized_copper_lantern=33.00;minecraft:oxidized_copper_trapdoor=2.00;minecraft:oxidized_cut_copper=8.25;minecraft:oxidized_cut_copper_slab=2.00;minecraft:oxidized_cut_copper_stairs=2.00;minecraft:oxidized_lightning_rod=33.00;
minecraft:packed_ice=2.00;minecraft:packed_mud=2.00;minecraft:painting=20.16;minecraft:pale_hanging_moss=2.00;minecraft:pale_moss_block=2.00;minecraft:pale_moss_carpet=1.00;
minecraft:pale_oak_boat=7.20;minecraft:pale_oak_button=1.44;minecraft:pale_oak_chest_boat=20.16;minecraft:pale_oak_door=2.88;minecraft:pale_oak_fence=2.40;minecraft:pale_oak_fence_gate=5.76;
minecraft:pale_oak_hanging_sign=10.00;minecraft:pale_oak_leaves=0.30;minecraft:pale_oak_log=4.00;minecraft:pale_oak_planks=1.20;minecraft:pale_oak_pressure_plate=2.88;minecraft:pale_oak_sapling=0.50;
minecraft:pale_oak_shelf=10.00;minecraft:pale_oak_sign=3.12;minecraft:pale_oak_slab=0.72;minecraft:pale_oak_stairs=2.16;minecraft:pale_oak_trapdoor=4.32;minecraft:pale_oak_wood=4.00;
minecraft:paper=2.00;minecraft:pearlescent_froglight=500.00;minecraft:peony=0.80;minecraft:piglin_banner_pattern=250.00;minecraft:piglin_head=500.00;minecraft:pink_banner=108.00;
minecraft:pink_bed=58.06;minecraft:pink_bundle=12.00;minecraft:pink_candle=18.48;minecraft:pink_carpet=12.00;minecraft:pink_concrete=0.64;minecraft:pink_concrete_powder=0.54;
minecraft:pink_dye=0.40;minecraft:pink_glazed_terracotta=8.58;minecraft:pink_harness=42.48;minecraft:pink_petals=0.50;minecraft:pink_shulker_box=2411.52;minecraft:pink_stained_glass=1.50;
minecraft:pink_stained_glass_pane=0.67;minecraft:pink_terracotta=7.15;minecraft:pink_tulip=0.50;minecraft:pink_wool=15.00;minecraft:piston=21.60;minecraft:pitcher_plant=50.00;
minecraft:pitcher_pod=50.00;minecraft:player_head=500.00;minecraft:plenty_pottery_sherd=100.00;minecraft:podzol=0.50;minecraft:pointed_dripstone=10.00;minecraft:poisonous_potato=0.50;
minecraft:polished_andesite=5.98;minecraft:polished_andesite_slab=2.99;minecraft:polished_andesite_stairs=5.98;minecraft:polished_basalt=2.00;minecraft:polished_blackstone=2.00;minecraft:polished_blackstone_brick_slab=1.00;
minecraft:polished_blackstone_brick_stairs=2.00;minecraft:polished_blackstone_brick_wall=2.00;minecraft:polished_blackstone_bricks=2.00;minecraft:polished_blackstone_button=2.00;minecraft:polished_blackstone_pressure_plate=2.00;minecraft:polished_blackstone_slab=1.00;
minecraft:polished_blackstone_stairs=2.00;minecraft:polished_blackstone_wall=2.00;minecraft:polished_cinnabar=10.00;minecraft:polished_cinnabar_slab=2.00;minecraft:polished_cinnabar_stairs=2.00;minecraft:polished_cinnabar_wall=2.00;
minecraft:polished_deepslate=1.20;minecraft:polished_deepslate_slab=0.60;minecraft:polished_deepslate_stairs=1.20;minecraft:polished_deepslate_wall=1.20;minecraft:polished_diorite=9.36;minecraft:polished_diorite_slab=4.68;
minecraft:polished_diorite_stairs=9.36;minecraft:polished_granite=19.87;minecraft:polished_granite_slab=9.94;minecraft:polished_granite_stairs=19.87;minecraft:polished_sulfur=10.00;minecraft:polished_sulfur_slab=2.00;
minecraft:polished_sulfur_stairs=2.00;minecraft:polished_sulfur_wall=2.00;minecraft:polished_tuff=1.50;minecraft:polished_tuff_slab=0.80;minecraft:polished_tuff_stairs=2.00;minecraft:polished_tuff_wall=2.00;
minecraft:popped_chorus_fruit=10.00;minecraft:poppy=0.50;minecraft:potent_sulfur=10.00;minecraft:potion=100.00;minecraft:powder_snow_bucket=100.00;minecraft:powered_rail=30.72;
minecraft:prismarine=8.00;minecraft:prismarine_brick_slab=7.20;minecraft:prismarine_brick_stairs=14.40;minecraft:prismarine_bricks=12.00;minecraft:prismarine_slab=4.80;minecraft:prismarine_stairs=9.60;
minecraft:prismarine_wall=9.60;minecraft:prize_pottery_sherd=100.00;minecraft:pufferfish=10.00;minecraft:pufferfish_bucket=100.00;minecraft:pumpkin_pie=8.40;minecraft:pumpkin_seeds=1.00;
minecraft:purple_banner=108.00;minecraft:purple_bed=60.65;minecraft:purple_bundle=12.00;minecraft:purple_candle=18.48;minecraft:purple_carpet=12.00;minecraft:purple_concrete=0.64;
minecraft:purple_concrete_powder=0.54;minecraft:purple_dye=0.40;minecraft:purple_glazed_terracotta=8.96;minecraft:purple_harness=42.48;minecraft:purple_shulker_box=2411.52;minecraft:purple_stained_glass=1.50;
minecraft:purple_stained_glass_pane=0.67;minecraft:purple_terracotta=7.47;minecraft:purple_wool=15.00;minecraft:purpur_block=12.00;minecraft:purpur_pillar=14.40;minecraft:purpur_slab=7.20;
minecraft:purpur_stairs=14.40;minecraft:quartz_block=28.80;minecraft:quartz_bricks=34.56;minecraft:quartz_pillar=34.56;minecraft:quartz_slab=17.28;minecraft:quartz_stairs=34.56;
minecraft:rabbit=10.00;minecraft:rabbit_hide=2.00;minecraft:rabbit_stew=10.00;minecraft:rail=4.54;minecraft:raiser_armor_trim_smithing_template=2000.00;minecraft:raw_copper=2.00;
minecraft:raw_copper_block=21.60;minecraft:raw_gold=20.00;minecraft:raw_gold_block=216.00;minecraft:raw_iron=8.00;minecraft:raw_iron_block=86.40;minecraft:recovery_compass=6061.92;
minecraft:red_banner=108.00;minecraft:red_bed=57.89;minecraft:red_bundle=12.00;minecraft:red_candle=18.48;minecraft:red_carpet=12.00;minecraft:red_concrete=0.64;
minecraft:red_concrete_powder=0.54;minecraft:red_dye=0.40;minecraft:red_glazed_terracotta=8.56;minecraft:red_harness=42.48;minecraft:red_mushroom=5.00;minecraft:red_mushroom_block=2.00;
minecraft:red_nether_brick_slab=7.20;minecraft:red_nether_brick_stairs=14.40;minecraft:red_nether_brick_wall=14.40;minecraft:red_nether_bricks=12.00;minecraft:red_sand=10.00;minecraft:red_sandstone=10.00;
minecraft:red_sandstone_slab=2.00;minecraft:red_sandstone_stairs=2.00;minecraft:red_sandstone_wall=2.00;minecraft:red_shulker_box=2411.52;minecraft:red_stained_glass=1.50;minecraft:red_stained_glass_pane=0.67;
minecraft:red_terracotta=7.13;minecraft:red_tulip=0.50;minecraft:red_wool=15.00;minecraft:redstone_block=32.40;minecraft:redstone_lamp=33.60;minecraft:redstone_ore=3.00;
minecraft:redstone_torch=4.32;minecraft:reinforced_deepslate=5000.00;minecraft:repeater=16.85;minecraft:resin_block=2.00;minecraft:resin_brick=0.40;minecraft:resin_brick_slab=1.00;
minecraft:resin_brick_stairs=2.00;minecraft:resin_brick_wall=2.00;minecraft:resin_bricks=2.00;minecraft:resin_clump=0.20;minecraft:respawn_anchor=129.60;minecraft:rib_armor_trim_smithing_template=2000.00;
minecraft:rooted_dirt=0.30;minecraft:rose_bush=0.80;minecraft:saddle=33.60;minecraft:salmon=10.00;minecraft:salmon_bucket=100.00;minecraft:sandstone=1.92;
minecraft:sandstone_slab=1.15;minecraft:sandstone_stairs=2.30;minecraft:sandstone_wall=2.30;minecraft:scaffolding=1.70;minecraft:scrape_pottery_sherd=100.00;minecraft:sculk=5.00;
minecraft:sculk_catalyst=500.00;minecraft:sculk_sensor=200.00;minecraft:sculk_shrieker=500.00;minecraft:sculk_vein=5.00;minecraft:sea_lantern=20.00;minecraft:sea_pickle=5.00;
minecraft:seagrass=0.30;minecraft:sentry_armor_trim_smithing_template=2000.00;minecraft:shaper_armor_trim_smithing_template=2000.00;minecraft:sheaf_pottery_sherd=100.00;minecraft:shears=24.00;minecraft:shelter_pottery_sherd=100.00;
minecraft:shield=19.20;minecraft:short_dry_grass=0.30;minecraft:short_grass=0.30;minecraft:shroomlight=10.00;minecraft:shulker_box=2411.52;minecraft:silence_armor_trim_smithing_template=2000.00;
minecraft:skeleton_skull=500.00;minecraft:skull_banner_pattern=2102.40;minecraft:skull_pottery_sherd=100.00;minecraft:slime_block=432.00;minecraft:small_amethyst_bud=40.00;minecraft:small_dripleaf=0.50;
minecraft:smithing_table=28.80;minecraft:smoker=24.96;minecraft:smooth_basalt=2.00;minecraft:smooth_quartz=34.56;minecraft:smooth_quartz_slab=20.74;minecraft:smooth_quartz_stairs=41.47;
minecraft:smooth_red_sandstone=10.00;minecraft:smooth_red_sandstone_slab=2.00;minecraft:smooth_red_sandstone_stairs=2.00;minecraft:smooth_sandstone=2.30;minecraft:smooth_sandstone_slab=1.38;minecraft:smooth_sandstone_stairs=2.76;
minecraft:smooth_stone=0.96;minecraft:smooth_stone_slab=0.58;minecraft:sniffer_egg=500.00;minecraft:snort_pottery_sherd=100.00;minecraft:snout_armor_trim_smithing_template=2000.00;minecraft:snow=0.20;
minecraft:snow_block=2.00;minecraft:snowball=0.40;minecraft:soul_campfire=2.00;minecraft:soul_lantern=2.00;minecraft:soul_sand=2.00;minecraft:soul_soil=2.00;
minecraft:soul_torch=2.00;minecraft:spawner=5000.00;minecraft:spectral_arrow=10.25;minecraft:spire_armor_trim_smithing_template=2000.00;minecraft:splash_potion=100.00;minecraft:spore_blossom=50.00;
minecraft:spruce_boat=7.20;minecraft:spruce_button=1.44;minecraft:spruce_chest_boat=20.16;minecraft:spruce_door=2.88;minecraft:spruce_fence=2.40;minecraft:spruce_fence_gate=5.76;
minecraft:spruce_hanging_sign=10.00;minecraft:spruce_leaves=0.30;minecraft:spruce_planks=1.20;minecraft:spruce_pressure_plate=2.88;minecraft:spruce_sapling=0.50;minecraft:spruce_shelf=10.00;
minecraft:spruce_sign=3.12;minecraft:spruce_slab=0.72;minecraft:spruce_stairs=2.16;minecraft:spruce_trapdoor=4.32;minecraft:spruce_wood=6.40;minecraft:spyglass=19.20;
minecraft:stick=0.60;minecraft:sticky_piston=73.92;minecraft:stone_axe=3.24;minecraft:stone_brick_slab=0.48;minecraft:stone_brick_stairs=0.96;minecraft:stone_brick_wall=0.96;
minecraft:stone_bricks=0.96;minecraft:stone_button=0.96;minecraft:stone_hoe=2.64;minecraft:stone_pickaxe=3.24;minecraft:stone_pressure_plate=1.92;minecraft:stone_shovel=2.04;
minecraft:stone_slab=0.48;minecraft:stone_spear=2.04;minecraft:stone_stairs=0.96;minecraft:stone_sword=1.92;minecraft:stonecutter=14.88;minecraft:stripped_acacia_log=4.00;
minecraft:stripped_acacia_wood=4.00;minecraft:stripped_bamboo_block=2.00;minecraft:stripped_birch_log=4.00;minecraft:stripped_birch_wood=4.00;minecraft:stripped_cherry_log=4.00;minecraft:stripped_cherry_wood=4.00;
minecraft:stripped_crimson_hyphae=4.00;minecraft:stripped_crimson_stem=4.00;minecraft:stripped_dark_oak_log=4.00;minecraft:stripped_dark_oak_wood=4.00;minecraft:stripped_jungle_log=4.00;minecraft:stripped_jungle_wood=4.00;
minecraft:stripped_mangrove_log=4.00;minecraft:stripped_mangrove_wood=4.00;minecraft:stripped_oak_log=4.00;minecraft:stripped_oak_wood=4.00;minecraft:stripped_pale_oak_log=4.00;minecraft:stripped_pale_oak_wood=4.00;
minecraft:stripped_spruce_log=4.00;minecraft:stripped_spruce_wood=4.00;minecraft:stripped_warped_hyphae=4.00;minecraft:stripped_warped_stem=4.00;minecraft:sugar=1.00;minecraft:sulfur=10.00;
minecraft:sulfur_brick_slab=1.00;minecraft:sulfur_brick_stairs=2.00;minecraft:sulfur_brick_wall=2.00;minecraft:sulfur_bricks=2.00;minecraft:sulfur_cube_bucket=100.00;minecraft:sulfur_slab=2.00;
minecraft:sulfur_spike=10.00;minecraft:sulfur_stairs=2.00;minecraft:sulfur_wall=2.00;minecraft:sunflower=0.80;minecraft:suspicious_gravel=20.00;minecraft:suspicious_sand=20.00;
minecraft:suspicious_stew=50.00;minecraft:sweet_berries=2.00;minecraft:tadpole_bucket=100.00;minecraft:tall_dry_grass=0.40;minecraft:tall_grass=0.40;minecraft:target=33.84;
minecraft:terracotta=5.76;minecraft:test_block=10000.00;minecraft:test_instance_block=10000.00;minecraft:tide_armor_trim_smithing_template=2000.00;minecraft:tinted_glass=24.72;minecraft:tipped_arrow=100.00;
minecraft:tnt=49.92;minecraft:tnt_minecart=131.90;minecraft:torch=0.78;minecraft:torchflower=50.00;minecraft:torchflower_seeds=1.00;minecraft:trapped_chest=19.87;
minecraft:trial_key=500.00;minecraft:trial_spawner=5000.00;minecraft:tripwire_hook=6.96;minecraft:tropical_fish=20.00;minecraft:tropical_fish_bucket=100.00;minecraft:tube_coral=20.00;
minecraft:tube_coral_block=20.00;minecraft:tube_coral_fan=20.00;minecraft:tuff=1.50;minecraft:tuff_brick_slab=0.80;minecraft:tuff_brick_stairs=2.00;minecraft:tuff_brick_wall=2.00;
minecraft:tuff_bricks=1.50;minecraft:tuff_slab=0.80;minecraft:tuff_stairs=2.00;minecraft:tuff_wall=2.00;minecraft:turtle_egg=50.00;minecraft:turtle_helmet=300.00;
minecraft:turtle_scute=50.00;minecraft:twisting_vines=0.50;minecraft:vault=5000.00;minecraft:verdant_froglight=500.00;minecraft:vex_armor_trim_smithing_template=2000.00;minecraft:vine=0.40;
minecraft:ward_armor_trim_smithing_template=2000.00;minecraft:warped_button=1.44;minecraft:warped_door=2.88;minecraft:warped_fence=2.40;minecraft:warped_fence_gate=5.76;minecraft:warped_fungus=5.00;
minecraft:warped_fungus_on_a_stick=10.00;minecraft:warped_hanging_sign=10.00;minecraft:warped_hyphae=4.00;minecraft:warped_nylium=0.50;minecraft:warped_planks=1.20;minecraft:warped_pressure_plate=2.88;
minecraft:warped_roots=0.40;minecraft:warped_shelf=10.00;minecraft:warped_sign=3.12;minecraft:warped_slab=0.72;minecraft:warped_stairs=2.16;minecraft:warped_stem=4.00;
minecraft:warped_trapdoor=4.32;minecraft:warped_wart_block=2.00;minecraft:water_bucket=100.00;minecraft:waxed_chiseled_copper=15.26;minecraft:waxed_copper_bars=13.62;minecraft:waxed_copper_block=50.88;
minecraft:waxed_copper_bulb=121.69;minecraft:waxed_copper_chain=17.47;minecraft:waxed_copper_chest=60.38;minecraft:waxed_copper_door=20.64;minecraft:waxed_copper_golem_statue=33.00;minecraft:waxed_copper_grate=15.26;
minecraft:waxed_copper_lantern=17.90;minecraft:waxed_copper_trapdoor=29.28;minecraft:waxed_cut_copper=15.26;minecraft:waxed_cut_copper_slab=7.63;minecraft:waxed_cut_copper_stairs=15.26;minecraft:waxed_exposed_chiseled_copper=8.25;
minecraft:waxed_exposed_copper=33.00;minecraft:waxed_exposed_copper_bars=33.00;minecraft:waxed_exposed_copper_bulb=33.00;minecraft:waxed_exposed_copper_chain=33.00;minecraft:waxed_exposed_copper_chest=33.00;minecraft:waxed_exposed_copper_door=2.00;
minecraft:waxed_exposed_copper_golem_statue=33.00;minecraft:waxed_exposed_copper_grate=8.25;minecraft:waxed_exposed_copper_lantern=33.00;minecraft:waxed_exposed_copper_trapdoor=2.00;minecraft:waxed_exposed_cut_copper=8.25;minecraft:waxed_exposed_cut_copper_slab=2.00;
minecraft:waxed_exposed_cut_copper_stairs=2.00;minecraft:waxed_exposed_lightning_rod=33.00;minecraft:waxed_lightning_rod=24.96;minecraft:waxed_oxidized_chiseled_copper=8.25;minecraft:waxed_oxidized_copper=33.00;minecraft:waxed_oxidized_copper_bars=33.00;
minecraft:waxed_oxidized_copper_bulb=33.00;minecraft:waxed_oxidized_copper_chain=33.00;minecraft:waxed_oxidized_copper_chest=33.00;minecraft:waxed_oxidized_copper_door=2.00;minecraft:waxed_oxidized_copper_golem_statue=33.00;minecraft:waxed_oxidized_copper_grate=8.25;
minecraft:waxed_oxidized_copper_lantern=33.00;minecraft:waxed_oxidized_copper_trapdoor=2.00;minecraft:waxed_oxidized_cut_copper=8.25;minecraft:waxed_oxidized_cut_copper_slab=2.00;minecraft:waxed_oxidized_cut_copper_stairs=2.00;minecraft:waxed_oxidized_lightning_rod=33.00;
minecraft:waxed_weathered_chiseled_copper=8.25;minecraft:waxed_weathered_copper=33.00;minecraft:waxed_weathered_copper_bars=33.00;minecraft:waxed_weathered_copper_bulb=33.00;minecraft:waxed_weathered_copper_chain=33.00;minecraft:waxed_weathered_copper_chest=33.00;
minecraft:waxed_weathered_copper_door=2.00;minecraft:waxed_weathered_copper_golem_statue=33.00;minecraft:waxed_weathered_copper_grate=8.25;minecraft:waxed_weathered_copper_lantern=33.00;minecraft:waxed_weathered_copper_trapdoor=2.00;minecraft:waxed_weathered_cut_copper=8.25;
minecraft:waxed_weathered_cut_copper_slab=2.00;minecraft:waxed_weathered_cut_copper_stairs=2.00;minecraft:waxed_weathered_lightning_rod=33.00;minecraft:wayfinder_armor_trim_smithing_template=2000.00;minecraft:weathered_chiseled_copper=8.25;minecraft:weathered_copper=33.00;
minecraft:weathered_copper_bars=33.00;minecraft:weathered_copper_bulb=33.00;minecraft:weathered_copper_chain=33.00;minecraft:weathered_copper_chest=33.00;minecraft:weathered_copper_door=2.00;minecraft:weathered_copper_golem_statue=33.00;
minecraft:weathered_copper_grate=8.25;minecraft:weathered_copper_lantern=33.00;minecraft:weathered_copper_trapdoor=2.00;minecraft:weathered_cut_copper=8.25;minecraft:weathered_cut_copper_slab=2.00;minecraft:weathered_cut_copper_stairs=2.00;
minecraft:weathered_lightning_rod=33.00;minecraft:weeping_vines=0.50;minecraft:wheat_seeds=0.50;minecraft:white_banner=87.12;minecraft:white_bed=46.80;minecraft:white_bundle=12.00;
minecraft:white_candle=18.48;minecraft:white_carpet=9.60;minecraft:white_concrete=0.64;minecraft:white_concrete_powder=0.54;minecraft:white_dye=0.40;minecraft:white_glazed_terracotta=8.51;
minecraft:white_harness=38.88;minecraft:white_shulker_box=2411.52;minecraft:white_stained_glass=1.50;minecraft:white_stained_glass_pane=0.67;minecraft:white_terracotta=7.09;minecraft:white_tulip=0.50;
minecraft:white_wool=12.00;minecraft:wild_armor_trim_smithing_template=2000.00;minecraft:wildflowers=0.50;minecraft:wind_charge=75.00;minecraft:wither_rose=100.00;minecraft:wolf_armor=360.00;
minecraft:wooden_axe=5.04;minecraft:wooden_hoe=3.84;minecraft:wooden_pickaxe=5.04;minecraft:wooden_shovel=2.64;minecraft:wooden_spear=2.64;minecraft:wooden_sword=3.12;
minecraft:writable_book=9.60;minecraft:written_book=10.00;minecraft:yellow_banner=108.00;minecraft:yellow_bed=50.00;minecraft:yellow_bundle=12.00;minecraft:yellow_candle=18.48;
minecraft:yellow_carpet=12.00;minecraft:yellow_concrete=0.64;minecraft:yellow_concrete_powder=0.54;minecraft:yellow_dye=0.40;minecraft:yellow_glazed_terracotta=2.00;minecraft:yellow_harness=42.48;
minecraft:yellow_shulker_box=2411.52;minecraft:yellow_stained_glass=1.50;minecraft:yellow_stained_glass_pane=0.67;minecraft:yellow_terracotta=2.00;minecraft:yellow_wool=15.00;minecraft:zombie_head=500.00;
""";

    /** Exact expected seed set (target -> price) for INIT_EMPTY layer A. */
    public static final Map<String, Double> EXPECTED_PRICE_ORACLE_SEED_PRICES = buildExpectedCatalog();

    private static Map<String, Double> buildExpectedCatalog() {
        Map<String, Double> catalog = new LinkedHashMap<>();
        for (String entry : EXPECTED_CATALOG_DATA.split(";", -1)) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                throw new ExceptionInInitializerError("bad expected catalog entry: " + trimmed);
            }
            String target = trimmed.substring(0, eq).trim();
            double price = Double.parseDouble(trimmed.substring(eq + 1).trim());
            if (catalog.put(target, price) != null) {
                throw new ExceptionInInitializerError("duplicate expected catalog target: " + target);
            }
        }
        if (catalog.isEmpty()) {
            throw new ExceptionInInitializerError("expected catalog must not be empty");
        }
        return Map.copyOf(catalog);
    }

    private static Map<String, List<String>> buildColumns() {
        Map<String, List<String>> columns = new LinkedHashMap<>();
        columns.put("schema_history", List.of("version", "description", "applied_at_utc"));
        columns.put("control_contract", List.of(
                "id", "deployment_id", "control_epoch", "core_local_state", "updated_at_utc"));
        columns.put("currencies", List.of("currency_id", "scale", "amount_contract_version"));
        columns.put("accounts", List.of("account_id", "player_id", "account_kind", "currency_id"));
        columns.put("operations", List.of(
                "operation_id", "idempotency_key", "payload_hash", "status",
                "deployment_id", "control_epoch", "player_id", "created_at_utc"));
        columns.put("postings", List.of(
                "posting_id", "operation_id", "account_id", "currency_id", "amount_minor", "leg_kind"));
        columns.put("balance_projections", List.of("account_id", "currency_id", "balance_minor"));
        columns.put("entitlements", List.of(
                "entitlement_id", "operation_id", "player_id", "entitlement_type",
                "payload_json", "status", "created_at_utc"));
        columns.put("claim_attempts", List.of(
                "claim_attempt_id", "entitlement_id", "player_id", "status",
                "deployment_id", "control_epoch", "created_at_utc", "updated_at_utc"));
        columns.put("holds", List.of(
                "operation_id", "buyer_player_id", "seller_player_id",
                "buyer_account_id", "seller_account_id", "escrow_account_id",
                "currency_id", "amount_minor", "status", "quote_id", "reason",
                "settlement_idempotency_key", "created_at_utc", "updated_at_utc"));
        columns.put("price_oracle_catalog", List.of(
                "target_id", "price", "version", "updated_epoch_sec",
                "last_proposal_id", "updated_by"));
        columns.put("price_oracle_apply_log", List.of(
                "apply_id", "proposal_id", "deployment_id", "applied_epoch_sec", "detail_json"));
        columns.put("login_reward_eligible", List.of("player_id", "period_id", "opened_at_utc"));
        columns.put("login_reward_claims", List.of(
                "player_id", "period_id", "idempotency_key", "amount_minor",
                "definition_id", "definition_version", "claimed_at_utc"));
        columns.put("login_reward_milestones", List.of(
                "player_id", "milestone_days", "period_id", "idempotency_key", "claimed_at_utc"));
        columns.put("online_bonus_state", List.of(
                "player_id", "cumulative_online_ms", "pending_15", "pending_60"));
        columns.put("online_bonus_day", List.of("player_id", "period_id", "claimed_15", "claimed_60"));
        columns.put("daily_shared_assignment", List.of(
                "period_id", "objective_key", "target_n", "assigned_at_utc"));
        columns.put("daily_personal_assignment", List.of(
                "period_id", "player_id", "slot_index", "objective_key", "target_n", "assigned_at_utc"));
        columns.put("daily_progress", List.of(
                "period_id", "player_id", "slot", "progress", "completed_at_utc"));
        columns.put("daily_claims", List.of(
                "period_id", "player_id", "claim_key", "idempotency_key", "claimed_at_utc"));
        columns.put("server_day_state", List.of(
                "id", "cumulative_uptime_ms", "current_day", "updated_at_utc"));
        columns.put("item_trade_log", List.of(
                "id", "target_id", "channel", "direction", "quantity",
                "amount_minor", "created_at_utc"));
        columns.put("item_holdings", List.of(
                "holder_kind", "holder_key", "target_id", "quantity", "updated_at_utc"));
        columns.put("jobs_daily_income", List.of(
                "player_id", "day_key", "gross_minor", "tax_minor", "updated_at_utc"));
        columns.put("price_oracle_control", List.of("id", "jev_paused_until_epoch_sec"));
        columns.put("price_oracle_dirty", List.of("target_id", "marked_epoch_sec"));
        columns.put("trader_player_state", List.of(
                "player_id", "trader_id", "reputation", "delivery_period",
                "delivery_key", "delivery_completed_at_utc", "updated_at_utc"));
        columns.put("trader_purchase_count", List.of(
                "period_id", "player_id", "trader_id", "item_key", "count", "updated_at_utc"));
        columns.put("trader_player_unlock", List.of("player_id", "trader_id", "unlocked_at_utc"));
        columns.put("trader_global_stock", List.of(
                "period_id", "trader_id", "item_key", "used", "updated_at_utc"));
        if (columns.size() != 31 || !List.copyOf(columns.keySet()).equals(CORE_TABLES)) {
            throw new ExceptionInInitializerError("EXPECTED_COLUMNS must cover all 31 Core tables in order");
        }
        return Map.copyOf(columns);
    }

    /** Expected control contract values (nullable fields skip that comparison). */
    public record ExpectedControl(String deploymentId, Long controlEpoch) {}

    public record VerificationResult(
            boolean passed, List<String> problems, Map<String, Long> tableCounts) {

        public VerificationResult {
            problems = List.copyOf(problems);
            tableCounts = Map.copyOf(new LinkedHashMap<>(tableCounts));
        }

        public void requirePass() {
            if (!passed) {
                throw new IllegalStateException("Core verification failed: " + problems);
            }
        }
    }

    // ------------------------------------------------------------ schema only

    /** Schema existence + exact real columns for all 31 tables (no seed checks). */
    public static VerificationResult verifySchema(Connection connection) {
        Objects.requireNonNull(connection, "connection");
        List<String> problems = new ArrayList<>();
        Map<String, Long> counts = new LinkedHashMap<>();
        try {
            Set<String> present = new TreeSet<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
                while (rs.next()) {
                    present.add(rs.getString(1));
                }
            }
            for (String table : CORE_TABLES) {
                if (!present.contains(table)) {
                    problems.add("missing-table:" + table);
                }
            }
            for (String table : present) {
                if (!CORE_TABLES.contains(table)) {
                    problems.add("unexpected-table:" + table);
                }
            }
            for (String table : CORE_TABLES) {
                if (!present.contains(table)) {
                    counts.put(table, -1L);
                    continue;
                }
                List<String> actual = tableColumns(connection, table);
                if (!actual.equals(EXPECTED_COLUMNS.get(table))) {
                    problems.add("columns-mismatch:" + table
                            + " expected=" + EXPECTED_COLUMNS.get(table) + " actual=" + actual);
                }
                counts.put(table, countRows(connection, table));
            }
        } catch (SQLException ex) {
            problems.add("schema-read-failed:" + ex.getMessage());
        }
        return new VerificationResult(problems.isEmpty(), problems, counts);
    }

    // ------------------------------------------------------------ INIT_EMPTY

    /**
     * Full INIT_EMPTY template check (layer A seeds + the two system
     * {@code balance_projections} rows + 23 zero business tables, layer B
     * {@code fugu-blocks:*} zero). On an already-approved connection.
     */
    public static VerificationResult verifyInitialEmpty(
            Connection connection, ExpectedControl expectedControl) {
        VerificationResult schema = verifySchema(connection);
        List<String> problems = new ArrayList<>(schema.problems());
        Map<String, Long> counts = new LinkedHashMap<>(schema.tableCounts());
        // If any table is missing, row-level checks would throw; record schema
        // problems only and stop (counts already mark -1).
        if (schema.problems().stream().anyMatch(p -> p.startsWith("missing-table"))) {
            return new VerificationResult(false, problems, counts);
        }
        try {
            // schema_history: exactly V1..V14 with the frozen descriptions.
            List<String> history = new ArrayList<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT description FROM schema_history ORDER BY version ASC")) {
                while (rs.next()) {
                    history.add(rs.getString(1));
                }
            }
            if (!history.equals(EXPECTED_SCHEMA_HISTORY)) {
                problems.add("schema_history-mismatch:expected=" + EXPECTED_SCHEMA_HISTORY
                        + " actual=" + history);
            }
            // control_contract: exactly one row, and it must be id=1 with a
            // structurally valid contract (non-blank deployment, epoch >= 1,
            // core_local_state in {ACTIVE, MAINTENANCE}); when an expectation
            // is supplied its values must match exactly. These checks run even
            // when expectedControl is null (P2-16).
            long controlCount = countRows(connection, "control_contract");
            if (controlCount != 1L) {
                problems.add("control_contract-count:" + controlCount);
            } else {
                try (Statement st = connection.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT deployment_id, control_epoch, core_local_state"
                                        + " FROM control_contract WHERE id = 1")) {
                    if (!rs.next()) {
                        problems.add("control_contract-missing-id-1");
                    } else {
                        String deploymentId = rs.getString(1);
                        long controlEpoch = rs.getLong(2);
                        String coreLocalState = rs.getString(3);
                        if (deploymentId == null || deploymentId.isBlank()) {
                            problems.add("control_contract-template-mismatch:blank-deployment");
                        }
                        if (controlEpoch < 1L) {
                            problems.add("control_contract-template-mismatch:epoch=" + controlEpoch);
                        }
                        if (!"ACTIVE".equals(coreLocalState) && !"MAINTENANCE".equals(coreLocalState)) {
                            problems.add("control_contract-template-mismatch:core_local_state="
                                    + coreLocalState);
                        }
                        if (expectedControl != null) {
                            if (expectedControl.deploymentId() != null
                                    && !expectedControl.deploymentId().equals(deploymentId)) {
                                problems.add("control_contract-deployment-mismatch");
                            }
                            if (expectedControl.controlEpoch() != null
                                    && expectedControl.controlEpoch() != controlEpoch) {
                                problems.add("control_contract-epoch-mismatch");
                            }
                        }
                    }
                }
            }
            // currencies: exactly fugu_coin / scale=2 / amount_contract_version=1.
            if (countRows(connection, "currencies") != 1L) {
                problems.add("currencies-count-not-1");
            } else {
                try (Statement st = connection.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT currency_id, scale, amount_contract_version FROM currencies")) {
                    if (rs.next()
                            && !("fugu_coin".equals(rs.getString(1))
                                    && rs.getLong(2) == 2L && rs.getLong(3) == 1L)) {
                        problems.add("currencies-template-mismatch");
                    }
                }
            }
            // accounts: exactly system:source (SOURCE) + system:sink (SINK).
            if (countRows(connection, "accounts") != 2L) {
                problems.add("accounts-count-not-2");
            } else {
                Set<String> accounts = new TreeSet<>();
                try (Statement st = connection.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT account_id, player_id, account_kind, currency_id FROM accounts")) {
                    while (rs.next()) {
                        accounts.add(rs.getString(1) + "|" + rs.getString(2) + "|"
                                + rs.getString(3) + "|" + rs.getString(4));
                    }
                }
                Set<String> expectedAccounts = Set.of(
                        "system:source|null|SOURCE|fugu_coin",
                        "system:sink|null|SINK|fugu_coin");
                // rs.getString for NULL player_id yields null -> "null" above.
                if (!accounts.equals(expectedAccounts)) {
                    problems.add("accounts-template-mismatch:actual=" + accounts);
                }
            }
            // balance_projections: real FuguCore.open() seeds exactly the two
            // system rows (paired 1:1 with the seed accounts) at balance 0 --
            // any extra/missing row or non-zero balance fails.
            if (countRows(connection, "balance_projections") != 2L) {
                problems.add("balance_projections-count-not-2:"
                        + countRows(connection, "balance_projections"));
            } else {
                Set<String> projections = new TreeSet<>();
                try (Statement st = connection.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT account_id, currency_id, balance_minor FROM balance_projections")) {
                    while (rs.next()) {
                        projections.add(rs.getString(1) + "|" + rs.getString(2) + "|"
                                + rs.getLong(3));
                    }
                }
                Set<String> expectedProjections = Set.of(
                        "system:source|fugu_coin|0",
                        "system:sink|fugu_coin|0");
                if (!projections.equals(expectedProjections)) {
                    problems.add("balance_projections-template-mismatch:actual=" + projections);
                }
            }
            // server_day_state: exactly one row and it must be the V8 seed row
            // id=1 with current_day=1 (P2-16) -- a count-only check would
            // accept a row under any other id. cumulative_uptime_ms may
            // advance past 0 during normal run / stop flush, but never
            // negative.
            if (countRows(connection, "server_day_state") != 1L) {
                problems.add("server_day_state-count-not-1");
            } else {
                try (Statement st = connection.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT cumulative_uptime_ms, current_day FROM server_day_state WHERE id = 1")) {
                    if (!rs.next()) {
                        problems.add("server_day_state-missing-id-1");
                    } else if (rs.getLong(1) < 0L || rs.getLong(2) != 1L) {
                        problems.add("server_day_state-template-mismatch:cumulative_uptime_ms="
                                + rs.getLong(1) + ",current_day=" + rs.getLong(2));
                    }
                }
            }
            // price_oracle_control: one row id=1, jev_paused=0.
            if (countRows(connection, "price_oracle_control") != 1L) {
                problems.add("price_oracle_control-count-not-1");
            } else {
                try (Statement st = connection.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT jev_paused_until_epoch_sec FROM price_oracle_control WHERE id = 1")) {
                    if (!rs.next() || rs.getLong(1) != 0L) {
                        problems.add("price_oracle_control-template-mismatch");
                    }
                }
            }
            // price_oracle_catalog: the exact frozen seed set (BASE_TABLE +
            // oracle-base.csv union) -- same targets, same prices, seed shape
            // (version=0, last_proposal_id='seed', updated_by='core-seed').
            // Missing, extra, duplicated or repriced rows all fail (P2-16).
            {
                Map<String, Double> actualCatalog = new TreeMap<>();
                long nonSeed = 0L;
                long duplicates = 0L;
                try (Statement st = connection.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT target_id, price, version, last_proposal_id, updated_by"
                                        + " FROM price_oracle_catalog")) {
                    while (rs.next()) {
                        String targetId = rs.getString(1);
                        double price = rs.getDouble(2);
                        long version = rs.getLong(3);
                        String proposal = rs.getString(4);
                        String updatedBy = rs.getString(5);
                        if (version != 0L || !"seed".equals(proposal) || !"core-seed".equals(updatedBy)) {
                            nonSeed++;
                        }
                        if (targetId == null || actualCatalog.put(targetId, price) != null) {
                            duplicates++;
                        }
                    }
                }
                if (nonSeed != 0L) {
                    problems.add("price_oracle_catalog-nonseed-rows:" + nonSeed);
                }
                if (duplicates != 0L) {
                    problems.add("price_oracle_catalog-duplicate-rows:" + duplicates);
                }
                List<String> missing = new ArrayList<>();
                List<String> priceMismatch = new ArrayList<>();
                for (Map.Entry<String, Double> expected : EXPECTED_PRICE_ORACLE_SEED_PRICES.entrySet()) {
                    Double actual = actualCatalog.get(expected.getKey());
                    if (actual == null) {
                        missing.add(expected.getKey());
                    } else if (Double.compare(actual.doubleValue(), expected.getValue().doubleValue()) != 0) {
                        priceMismatch.add(expected.getKey() + ":expected=" + expected.getValue()
                                + ",actual=" + actual);
                    }
                }
                List<String> extra = new ArrayList<>();
                for (String target : actualCatalog.keySet()) {
                    if (!EXPECTED_PRICE_ORACLE_SEED_PRICES.containsKey(target)) {
                        extra.add(target);
                    }
                }
                if (!missing.isEmpty() || !extra.isEmpty() || !priceMismatch.isEmpty()) {
                    problems.add("price_oracle_catalog-seed-set-mismatch:"
                            + "missing=" + missing.size() + sampleOf(missing)
                            + ",extra=" + extra.size() + sampleOf(extra)
                            + ",priceMismatch=" + priceMismatch.size() + sampleOf(priceMismatch));
                }
            }
            // Remaining 23 business tables must be empty (layer A).
            // balance_projections is checked separately above (exactly the
            // two seeded system rows) and excluded from this zero-row loop.
            for (String table : CORE_TABLES) {
                if (SEED_TABLES.contains(table) || "balance_projections".equals(table)) {
                    continue;
                }
                long rows = counts.getOrDefault(table, -1L);
                if (rows != 0L) {
                    problems.add("business-table-not-empty:" + table + "=" + rows);
                }
            }
            // Layer B (separate): no fugu-blocks operations/postings at all.
            long blocksOps = countWhere(connection,
                    "SELECT COUNT(*) FROM operations WHERE idempotency_key LIKE 'fugu-blocks:%'");
            if (blocksOps != 0L) {
                problems.add("layerB-blocks-operations-not-zero:" + blocksOps);
            }
            long blocksPostings = countWhere(connection,
                    "SELECT COUNT(*) FROM postings p JOIN operations o "
                            + "ON o.operation_id = p.operation_id "
                            + "WHERE o.idempotency_key LIKE 'fugu-blocks:%'");
            if (blocksPostings != 0L) {
                problems.add("layerB-blocks-postings-not-zero:" + blocksPostings);
            }
        } catch (SQLException ex) {
            problems.add("initial-empty-read-failed:" + ex.getMessage());
        }
        return new VerificationResult(problems.isEmpty(), problems, counts);
    }

    /** Path route: approved inspection copy set only (original never opened). */
    public static VerificationResult verifyInitialEmpty(
            Path dbPath, SqliteReadOnlyOpener.InspectionCopySet copySet, ExpectedControl expected)
            throws SQLException {
        Objects.requireNonNull(copySet, "copySet (inspection copy set is required)");
        try (Connection connection = SqliteReadOnlyOpener.openInspectionCopy(copySet)) {
            return verifyInitialEmpty(connection, expected);
        }
    }

    /** Path route: quiescence-proved immutable original only. */
    public static VerificationResult verifyInitialEmpty(
            Path dbPath, SqliteReadOnlyOpener.QuiescenceProof proof, ExpectedControl expected)
            throws SQLException {
        Objects.requireNonNull(proof, "proof (quiescence proof is required for the immutable route)");
        try (Connection connection = SqliteReadOnlyOpener.openImmutable(dbPath, proof)) {
            return verifyInitialEmpty(connection, expected);
        }
    }

    /**
     * Refused route, kept explicit: verifying a bare DB path (in particular
     * the running {@code fugu-core.db} original) through a direct WAL
     * connection is never accepted.
     */
    public static VerificationResult verifyInitialEmptyDirectPath(Path dbPath) {
        throw new IllegalStateException(
                "direct WAL verification of " + dbPath + " is forbidden: use a QuiescenceProof "
                        + "immutable read or an approved InspectionCopySet");
    }

    // ------------------------------------------------------- payload hash (SINK)

    /**
     * Pre-send {@code expected_core_payload_hash} (design 3.2):
     * {@code SHA256("sink|" + key + "|" + buyer + "|fugu_coin|" + amountMinor + "|" + reason)}
     * with a null reason normalised to {@code ""} (CurrencyCore parity).
     */
    public static String computeExpectedCorePayloadHash(
            String sinkIdempotencyKey, String buyerUuid, long amountMinor, String reasonCode) {
        if (sinkIdempotencyKey == null || sinkIdempotencyKey.isBlank()
                || sinkIdempotencyKey.contains("|")) {
            throw new IllegalArgumentException("sinkIdempotencyKey must be non-blank without '|'");
        }
        if (!CustomBlockContract.isValidCanonicalUuid(buyerUuid)) {
            throw new IllegalArgumentException("buyerUuid must be a canonical lowercase UUID");
        }
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
        String reason = reasonCode == null ? "" : reasonCode;
        return Sha256.hexOfUtf8("sink|" + sinkIdempotencyKey + "|" + buyerUuid
                + "|fugu_coin|" + amountMinor + "|" + reason);
    }

    /** True when {@code expectedHex} equals the recomputed pre-send hash. */
    public static boolean matchesExpectedCorePayloadHash(
            String expectedHex,
            String sinkIdempotencyKey, String buyerUuid, long amountMinor, String reasonCode) {
        if (expectedHex == null) {
            return false;
        }
        try {
            return computeExpectedCorePayloadHash(
                    sinkIdempotencyKey, buyerUuid, amountMinor, reasonCode).equals(expectedHex);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Verifies a COMMITTED SINK operation against an approved read-only Core
     * snapshot: the {@code operations} row (real V1 columns) carries
     * {@code payload_hash == expected} and joins to exactly the two SINK
     * postings legs (player debit leg_kind=SINK amount=-amount, system:sink
     * credit leg_kind=SINK amount=+amount, no orphans).
     */
    public static VerificationResult verifySinkOperation(
            Connection connection,
            String sinkIdempotencyKey,
            String buyerUuid,
            long amountMinor,
            String reasonCode,
            String expectedDeploymentId,
            Long expectedControlEpoch) {
        Objects.requireNonNull(connection, "connection");
        List<String> problems = new ArrayList<>();
        String expectedHash;
        try {
            expectedHash = computeExpectedCorePayloadHash(
                    sinkIdempotencyKey, buyerUuid, amountMinor, reasonCode);
        } catch (IllegalArgumentException ex) {
            return new VerificationResult(false, List.of("invalid-sink-request:" + ex.getMessage()), Map.of());
        }
        try {
            String operationId = null;
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT operation_id, payload_hash, status, deployment_id, control_epoch, player_id "
                            + "FROM operations WHERE idempotency_key = ?")) {
                ps.setString(1, sinkIdempotencyKey);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        problems.add("sink-operation-absent");
                    } else {
                        operationId = rs.getString(1);
                        if (!expectedHash.equals(rs.getString(2))) {
                            problems.add("sink-payload-hash-mismatch");
                        }
                        if (!"COMMITTED".equals(rs.getString(3))) {
                            problems.add("sink-status-not-committed:" + rs.getString(3));
                        }
                        if (expectedDeploymentId != null
                                && !expectedDeploymentId.equals(rs.getString(4))) {
                            problems.add("sink-deployment-mismatch");
                        }
                        if (expectedControlEpoch != null && expectedControlEpoch != rs.getLong(5)) {
                            problems.add("sink-control-epoch-mismatch");
                        }
                        if (!buyerUuid.equals(rs.getString(6))) {
                            problems.add("sink-player-mismatch");
                        }
                    }
                }
            }
            if (operationId != null) {
                long debitLegs = 0;
                long creditLegs = 0;
                long otherLegs = 0;
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT a.account_id, a.player_id, a.account_kind, p.currency_id, "
                                + "p.amount_minor, p.leg_kind "
                                + "FROM postings p JOIN accounts a ON a.account_id = p.account_id "
                                + "WHERE p.operation_id = ?")) {
                    ps.setString(1, operationId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String accountId = rs.getString(1);
                            String playerId = rs.getString(2);
                            String kind = rs.getString(3);
                            String currency = rs.getString(4);
                            long amount = rs.getLong(5);
                            String leg = rs.getString(6);
                            boolean playerDebit = "PLAYER".equals(kind)
                                    && buyerUuid.equals(playerId)
                                    && "fugu_coin".equals(currency)
                                    && amount == -amountMinor
                                    && "SINK".equals(leg);
                            boolean sinkCredit = "system:sink".equals(accountId)
                                    && playerId == null
                                    && "SINK".equals(kind)
                                    && "fugu_coin".equals(currency)
                                    && amount == amountMinor
                                    && "SINK".equals(leg);
                            if (playerDebit) {
                                debitLegs++;
                            } else if (sinkCredit) {
                                creditLegs++;
                            } else {
                                otherLegs++;
                            }
                        }
                    }
                }
                if (debitLegs != 1 || creditLegs != 1 || otherLegs != 0) {
                    problems.add("sink-postings-legs-mismatch:debit=" + debitLegs
                            + ",credit=" + creditLegs + ",other=" + otherLegs);
                }
            }
        } catch (SQLException ex) {
            problems.add("sink-read-failed:" + ex.getMessage());
        }
        return new VerificationResult(problems.isEmpty(), problems, Map.of());
    }

    /** Path route for {@link #verifySinkOperation} via inspection copy set. */
    public static VerificationResult verifySinkOperation(
            SqliteReadOnlyOpener.InspectionCopySet copySet,
            String sinkIdempotencyKey, String buyerUuid, long amountMinor, String reasonCode,
            String expectedDeploymentId, Long expectedControlEpoch) throws SQLException {
        Objects.requireNonNull(copySet, "copySet");
        try (Connection connection = SqliteReadOnlyOpener.openInspectionCopy(copySet)) {
            return verifySinkOperation(connection, sinkIdempotencyKey, buyerUuid,
                    amountMinor, reasonCode, expectedDeploymentId, expectedControlEpoch);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String sampleOf(List<String> values) {
        int limit = Math.min(3, values.size());
        return limit == 0 ? "" : ":[" + String.join(",", values.subList(0, limit)) + "]";
    }

    private static List<String> tableColumns(Connection connection, String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(\"" + table.replace("\"", "\"\"") + "\")")) {
            while (rs.next()) {
                columns.add(rs.getString(2));
            }
        }
        return columns;
    }

    private static long countRows(Connection connection, String table) throws SQLException {
        return countWhere(connection, "SELECT COUNT(*) FROM \"" + table.replace("\"", "\"\"") + "\"");
    }

    private static long countWhere(Connection connection, String sql) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }
}
