package dev.fugu.playerux.plaza;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java deterministic blueprint for the adventure plaza world {@code fugu_hub} (B-304).
 *
 * <p>No Bukkit types are used so every placement/minimum-distance invariant can be unit tested
 * without a server. Material/facing values are plain strings holding {@code Material} enum
 * names / cardinal facing names; the runtime builder (Lane C2) materializes them.
 *
 * <p>Lounge geometry convention (verified against
 * {@code LoungeInstallationManager.place()} / {@code LoungeGeometry}, read-only):
 * <ul>
 *   <li>All south-facing tables here use {@code facing="SOUTH"} (normal +Z, right +X).</li>
 *   <li>3x2 tables (roulette/blackjack/poker/billiards/life-game): {@code origin} is the
 *       north-west footprint corner at {@code floorY+1}; footprint is
 *       {@code origin.x..origin.x+2}, {@code origin.z..origin.z+1}. Support floor is at
 *       {@code origin.y-1} (= plaza floor Y=64).</li>
 *   <li>Card table: 2x2 footprint {@code origin.x..origin.x+1}, {@code origin.z..origin.z+1}.</li>
 *   <li>Darts: {@code origin} is the backing wall block itself; the protected/indexed cells are
 *       backing + front row (3 wide, +normal) + front-centre upper cell.</li>
 * </ul>
 * Lounge {@code footprint} is the bounding box of {@code indexedBlockPositions}
 * (support floor + body), i.e. Y=64..66 for the floor tables and Y=65..66 for darts.
 * The alchemy furnace {@code footprint} is the protected 2x2x3 box
 * (support floor + 2x2 footprint at originY + required air above), originY=65.
 */
public final class PlazaBlueprint {

    public static final String WORLD_NAME = "fugu_hub";
    public static final int BLUEPRINT_GENERATION = 1;
    public static final int FLOOR_Y = 64;
    public static final double SPAWN_X = 0.5;
    public static final double SPAWN_Y = 65.0;
    public static final double SPAWN_Z = 0.5;
    public static final float SPAWN_YAW = 180.0f;
    public static final float SPAWN_PITCH = 0.0f;
    /** Outer barrier wall sits at |x|==56 / |z|==56; usable floor is [-55,+55]. */
    public static final int BOUNDARY_RADIUS = 56;
    public static final int MIN_CHUNK = -4;
    public static final int MAX_CHUNK = 4;

    /** Fishing pond total extent: 9x9, bottom Y=61, water/walls Y=62..64, open air above. */
    public static final int POND_MIN_X = 35;
    public static final int POND_MAX_X = 43;
    public static final int POND_MIN_Z = -20;
    public static final int POND_MAX_Z = -12;
    public static final int POND_BOTTOM_Y = 61;
    public static final int POND_WATER_MIN_Y = 62;
    public static final int POND_WATER_MAX_Y = 64;

    private PlazaBlueprint() {}

    /** Inclusive axis-aligned bounding box; constructor normalizes min/max. */
    public record Aabb(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public Aabb {
            if (minX > maxX) {
                int t = minX;
                minX = maxX;
                maxX = t;
            }
            if (minY > maxY) {
                int t = minY;
                minY = maxY;
                maxY = t;
            }
            if (minZ > maxZ) {
                int t = minZ;
                minZ = maxZ;
                maxZ = t;
            }
        }

        public boolean intersects(Aabb other) {
            Objects.requireNonNull(other, "other");
            return minX <= other.maxX && maxX >= other.minX
                    && minY <= other.maxY && maxY >= other.minY
                    && minZ <= other.maxZ && maxZ >= other.minZ;
        }

        public boolean contains(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }

        /** Horizontal (XZ) gap between this box and {@code other}; 0 when they overlap on XZ. */
        public double horizontalDistanceTo(Aabb other) {
            Objects.requireNonNull(other, "other");
            int dx = Math.max(0, Math.max(minX - other.maxX, other.minX - maxX));
            int dz = Math.max(0, Math.max(minZ - other.maxZ, other.minZ - maxZ));
            return Math.hypot(dx, dz);
        }
    }

    /**
     * One deterministic architectural block. {@code facing} is {@code ""} when irrelevant.
     * For farmland, {@code age} carries the moisture level (7 = fully moist).
     */
    public record BlockSpec(
            int x, int y, int z, String material, int age, int level,
            boolean lit, boolean waterlogged, String facing) {
        public BlockSpec {
            material = Objects.requireNonNull(material, "material");
            facing = facing == null ? "" : facing;
        }
    }

    public enum KioskAction {
        TRIAL_KIT_DISPENSER, MENU_GUIDE, EARNING_GUIDE, LOGIN_REWARD, DAILY_CHALLENGE,
        ACHIEVEMENTS, MAILBOX_CLAIM, RETURN_GATE, SURVIVAL_SPAWN_GATE, RTP_INFO_BOARD,
        AUCTION_COUNTER, MARKET_BOARD, COMBAT_CLASS_BOARD, HUNT_DEPARTURE_BOARD,
        RAID_INFO_BOARD, FORGE_GUIDE, GACHA_ALTAR, COINTOSS_TABLE, JUKEBOX_STAGE
    }

    public record KioskSpec(
            String id, KioskAction action, String title, String subtitle,
            int interactX, int interactY, int interactZ, Aabb footprint) {
        public KioskSpec {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(subtitle, "subtitle");
            Objects.requireNonNull(footprint, "footprint");
        }
    }

    public record TraderStallSpec(
            String traderId, String displayName, double x, double y, double z,
            float yaw, Aabb footprint) {
        public TraderStallSpec {
            Objects.requireNonNull(traderId, "traderId");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(footprint, "footprint");
        }
    }

    /** {@code support} is the pedestal/campfire block at Y=65; footprint reserves Y=65..66. */
    public record CookingStationPlacement(
            String kind, int supportX, int supportY, int supportZ, float yaw, Aabb footprint) {
        public CookingStationPlacement {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(footprint, "footprint");
        }
    }

    /** 2x2 forbidden alchemy furnace; originY is the support-floor+1 level (BARRIER level). */
    public record AlchemyFurnacePlacement(
            int originX, int originY, int originZ, String facing, Aabb footprint) {
        public AlchemyFurnacePlacement {
            Objects.requireNonNull(facing, "facing");
            Objects.requireNonNull(footprint, "footprint");
        }
    }

    /** Lounge table; see class javadoc for the exact origin/footprint convention. */
    public record LoungeTablePlacement(
            String kind, int originX, int originY, int originZ, String facing, Aabb footprint) {
        public LoungeTablePlacement {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(facing, "facing");
            Objects.requireNonNull(footprint, "footprint");
        }
    }

    public record RegenResourceSpot(
            String id, String category, String material, String placeholderMaterial,
            int matureAge, int x, int y, int z) {
        public RegenResourceSpot {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(material, "material");
            Objects.requireNonNull(placeholderMaterial, "placeholderMaterial");
        }
    }

    public record DummyPlacement(
            String id, double x, double y, double z, float yaw, Aabb footprint) {
        public DummyPlacement {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(footprint, "footprint");
        }
    }

    public record RanchSlotSpec(
            String slotId, String species, String enclosureId,
            double spawnX, double spawnY, double spawnZ, Aabb interior, Aabb structure) {
        public RanchSlotSpec {
            Objects.requireNonNull(slotId, "slotId");
            Objects.requireNonNull(species, "species");
            Objects.requireNonNull(enclosureId, "enclosureId");
            Objects.requireNonNull(interior, "interior");
            Objects.requireNonNull(structure, "structure");
        }
    }

    public static Aabb fishingPond() {
        return new Aabb(POND_MIN_X, POND_BOTTOM_Y, POND_MIN_Z,
                POND_MAX_X, POND_WATER_MAX_Y, POND_MAX_Z);
    }

    // ------------------------------------------------------------------ traders (north)

    private static final List<TraderStallSpec> TRADERS = buildTraders();

    private static List<TraderStallSpec> buildTraders() {
        String[] ids = {"weapons", "armor", "food", "potion", "ores",
                "magic", "blocks", "blackmarket", "general"};
        String[] names = {"武器商人", "防具商人", "食料商人", "薬商人", "鉱石商人",
                "魔法商人", "建材商人", "闇商人", "総合商人"};
        int[] centers = {-40, -30, -20, -10, 0, 10, 20, 30, 40};
        List<TraderStallSpec> out = new ArrayList<>(9);
        for (int i = 0; i < ids.length; i++) {
            int cx = centers[i];
            // Villager stands at block z=-44 (feet Y=65), counter south at z=-43, yaw south (0).
            out.add(new TraderStallSpec(ids[i], names[i], cx + 0.5, 65.0, -43.5, 0.0f,
                    new Aabb(cx - 1, 65, -45, cx + 1, 68, -43)));
        }
        return List.copyOf(out);
    }

    public static List<TraderStallSpec> traderStalls() {
        return TRADERS;
    }

    // ------------------------------------------------------------------ cooking (east)

    private static Aabb columnBox(int x, int z) {
        return new Aabb(x, 65, z, x, 66, z);
    }

    private static final List<CookingStationPlacement> COOKING = List.of(
            new CookingStationPlacement("CUTTING_BOARD", 30, 65, 10, 90.0f, columnBox(30, 10)),
            new CookingStationPlacement("STONE_OVEN", 36, 65, 10, 90.0f, columnBox(36, 10)),
            new CookingStationPlacement("CAFE_COUNTER", 42, 65, 10, 90.0f, columnBox(42, 10)),
            new CookingStationPlacement("SMOKER_HEARTH", 48, 65, 10, 90.0f, columnBox(48, 10)),
            new CookingStationPlacement("IRON_SKILLET", 30, 65, 18, 90.0f, columnBox(30, 18)),
            new CookingStationPlacement("CAULDRON", 38, 65, 18, 90.0f, columnBox(38, 18)));

    public static List<CookingStationPlacement> cookingStations() {
        return COOKING;
    }

    public static AlchemyFurnacePlacement alchemyFurnace() {
        return new AlchemyFurnacePlacement(46, 65, -28, "SOUTH",
                new Aabb(46, 64, -28, 47, 66, -27));
    }

    // ------------------------------------------------------------------ lounge (south-west)

    private static final List<LoungeTablePlacement> LOUNGE = List.of(
            new LoungeTablePlacement("ROULETTE_TABLE", -42, 65, 24, "SOUTH",
                    new Aabb(-42, 64, 24, -40, 66, 25)),
            new LoungeTablePlacement("BLACKJACK_TABLE", -34, 65, 24, "SOUTH",
                    new Aabb(-34, 64, 24, -32, 66, 25)),
            new LoungeTablePlacement("CARD_TABLE", -26, 65, 24, "SOUTH",
                    new Aabb(-26, 64, 24, -25, 66, 25)),
            new LoungeTablePlacement("POKER_TABLE", -42, 65, 32, "SOUTH",
                    new Aabb(-42, 64, 32, -40, 66, 33)),
            new LoungeTablePlacement("BILLIARDS", -34, 65, 32, "SOUTH",
                    new Aabb(-34, 64, 32, -32, 66, 33)),
            new LoungeTablePlacement("LIFE_GAME_TABLE", -26, 65, 32, "SOUTH",
                    new Aabb(-26, 64, 32, -24, 66, 33)),
            // Darts: origin is the backing wall block; front row is at z+1 facing SOUTH.
            new LoungeTablePlacement("DARTS", -48, 65, 38, "SOUTH",
                    new Aabb(-49, 65, 38, -47, 66, 39)));

    public static List<LoungeTablePlacement> loungeTables() {
        return LOUNGE;
    }

    // ------------------------------------------------------------------ kiosks (19)

    private static Aabb kioskBox(int x, int z) {
        return new Aabb(x, 65, z, x, 66, z);
    }

    private static final List<KioskSpec> KIOSKS = List.of(
            new KioskSpec("trial_kit", KioskAction.TRIAL_KIT_DISPENSER,
                    "練習キット支給台", "生涯1回の練習キットを受け取る", 4, 65, -4, kioskBox(4, -4)),
            new KioskSpec("menu_guide", KioskAction.MENU_GUIDE,
                    "メニュー案内台", "ふぐメニューを開く", -4, 65, -4, kioskBox(-4, -4)),
            new KioskSpec("earning_guide", KioskAction.EARNING_GUIDE,
                    "総合ガイド書見台", "稼ぎ方ガイドを開く", 0, 65, -8, kioskBox(0, -8)),
            new KioskSpec("login_reward", KioskAction.LOGIN_REWARD,
                    "ログイン報酬台", "ログインボーナスを見る", -8, 65, 2, kioskBox(-8, 2)),
            new KioskSpec("daily_challenge", KioskAction.DAILY_CHALLENGE,
                    "デイリー掲示板", "今日の課題を見る", -4, 65, 8, kioskBox(-4, 8)),
            new KioskSpec("achievements", KioskAction.ACHIEVEMENTS,
                    "実績トロフィー台", "実績と報酬を確認する", 4, 65, 8, kioskBox(4, 8)),
            new KioskSpec("mailbox", KioskAction.MAILBOX_CLAIM,
                    "郵便ポスト", "郵便物を受け取る (/fugu claim)", 8, 65, 2, kioskBox(8, 2)),
            new KioskSpec("return_gate", KioskAction.RETURN_GATE,
                    "帰還ゲート", "来たワールドへ戻る", 0, 65, 12,
                    new Aabb(-1, 65, 12, 1, 67, 12)),
            new KioskSpec("survival_spawn_gate", KioskAction.SURVIVAL_SPAWN_GATE,
                    "初期スポーンゲート", "メインサバイバルの拠点へ出発", 0, 65, -14,
                    new Aabb(-1, 65, -14, 1, 67, -14)),
            new KioskSpec("rtp_info", KioskAction.RTP_INFO_BOARD,
                    "ランダム転送案内板", "/rtp の料金とクールダウンを案内", 6, 65, -14, kioskBox(6, -14)),
            new KioskSpec("auction", KioskAction.AUCTION_COUNTER,
                    "オークションカウンター", "オークションを見る", 48, 65, -38, kioskBox(48, -38)),
            new KioskSpec("market", KioskAction.MARKET_BOARD,
                    "証券取引ボード", "株の情報を確認する", -48, 65, -38, kioskBox(-48, -38)),
            new KioskSpec("combat_class", KioskAction.COMBAT_CLASS_BOARD,
                    "訓練道場案内板", "6職選択と戦闘モードを案内", -28, 65, -24, kioskBox(-28, -24)),
            new KioskSpec("hunt_departure", KioskAction.HUNT_DEPARTURE_BOARD,
                    "協力ハント出発案内台", "協力ハントへ出発案内", -28, 65, 2, kioskBox(-28, 2)),
            new KioskSpec("raid_info", KioskAction.RAID_INFO_BOARD,
                    "レイド出発リフト案内台", "レイドの参加費と出発を案内", -20, 65, 16, kioskBox(-20, 16)),
            new KioskSpec("forge_guide", KioskAction.FORGE_GUIDE,
                    "鍛造工房案内台", "鍛造の使い方を案内", 50, 65, 22, kioskBox(50, 22)),
            new KioskSpec("gacha", KioskAction.GACHA_ALTAR,
                    "ガチャ祭壇", "ガチャを開く", -12, 65, 36, kioskBox(-12, 36)),
            new KioskSpec("cointoss", KioskAction.COINTOSS_TABLE,
                    "コイントス台", "社交ラウンジでコイントス", -12, 65, 28, kioskBox(-12, 28)),
            new KioskSpec("jukebox_stage", KioskAction.JUKEBOX_STAGE,
                    "音楽ステージ", "ジュークボックスで音楽を奏でる", 8, 65, 42, kioskBox(8, 42)));

    public static List<KioskSpec> kiosks() {
        return KIOSKS;
    }

    // ------------------------------------------------------------------ regen resources (22)

    private static final List<RegenResourceSpot> REGEN = buildRegen();

    private static void addSpots(List<RegenResourceSpot> out, String prefix, String category,
            String material, String placeholder, int matureAge, int[][] positions) {
        for (int i = 0; i < positions.length; i++) {
            out.add(new RegenResourceSpot(prefix + "_" + (i + 1), category, material,
                    placeholder, matureAge, positions[i][0], 65, positions[i][1]));
        }
    }

    private static List<RegenResourceSpot> buildRegen() {
        List<RegenResourceSpot> out = new ArrayList<>(22);
        addSpots(out, "stone", "STONE", "STONE", "BEDROCK", 0,
                new int[][] {{24, -26}, {28, -26}, {24, -22}, {28, -22}});
        addSpots(out, "coal", "COAL_ORE", "COAL_ORE", "BEDROCK", 0,
                new int[][] {{32, -26}, {36, -26}});
        addSpots(out, "oak_log", "OAK_LOG", "OAK_LOG", "STRIPPED_OAK_WOOD", 0,
                new int[][] {{24, -8}, {28, -8}, {24, -4}, {28, -4}});
        addSpots(out, "wheat", "WHEAT", "WHEAT", "WHEAT", 7,
                new int[][] {{22, 32}, {26, 32}, {30, 32}, {34, 32}});
        addSpots(out, "carrots", "CARROTS", "CARROTS", "CARROTS", 7,
                new int[][] {{22, 38}, {26, 38}, {30, 38}, {34, 38}});
        addSpots(out, "potatoes", "POTATOES", "POTATOES", "POTATOES", 7,
                new int[][] {{22, 44}, {26, 44}, {30, 44}, {34, 44}});
        return List.copyOf(out);
    }

    public static List<RegenResourceSpot> regenResources() {
        return REGEN;
    }

    // ------------------------------------------------------------------ dummies (west dojo)

    private static final List<DummyPlacement> DUMMIES = List.of(
            new DummyPlacement("dummy_1", -35.5, 65.0, -11.5, -90.0f,
                    new Aabb(-36, 65, -12, -36, 66, -12)),
            new DummyPlacement("dummy_2", -39.5, 65.0, -17.5, -90.0f,
                    new Aabb(-40, 65, -18, -40, 66, -18)),
            new DummyPlacement("dummy_3", -31.5, 65.0, -17.5, -90.0f,
                    new Aabb(-32, 65, -18, -32, 66, -18)));

    public static List<DummyPlacement> dummies() {
        return DUMMIES;
    }

    // ------------------------------------------------------------------ pet ranch (south-east)

    private static final Aabb ALLAY_STRUCTURE = new Aabb(40, 64, 30, 47, 66, 38);
    private static final Aabb ALLAY_INTERIOR = new Aabb(41, 65, 31, 46, 66, 37);
    private static final Aabb AXOLOTL_STRUCTURE = new Aabb(40, 63, 41, 47, 65, 49);
    private static final Aabb AXOLOTL_INTERIOR = new Aabb(41, 64, 42, 46, 65, 48);
    private static final Aabb TROPICAL_STRUCTURE = new Aabb(50, 64, 41, 54, 67, 49);
    private static final Aabb TROPICAL_INTERIOR = new Aabb(51, 65, 42, 53, 66, 48);

    private static final List<RanchSlotSpec> RANCH = List.of(
            new RanchSlotSpec("allay_1", "allay", "allay_pen",
                    42.5, 65.0, 33.5, ALLAY_INTERIOR, ALLAY_STRUCTURE),
            new RanchSlotSpec("allay_2", "allay", "allay_pen",
                    45.5, 65.0, 36.5, ALLAY_INTERIOR, ALLAY_STRUCTURE),
            new RanchSlotSpec("axolotl_1", "axolotl", "axolotl_pool",
                    43.5, 64.0, 45.5, AXOLOTL_INTERIOR, AXOLOTL_STRUCTURE),
            new RanchSlotSpec("tropical_1", "tropical_fish", "tropical_tank",
                    52.5, 65.0, 45.5, TROPICAL_INTERIOR, TROPICAL_STRUCTURE));

    public static List<RanchSlotSpec> ranchSlots() {
        return RANCH;
    }

    /** Distinct ranch enclosure structures in slot order (allay_pen, axolotl_pool, tropical_tank). */
    public static List<Aabb> ranchStructures() {
        return List.of(ALLAY_STRUCTURE, AXOLOTL_STRUCTURE, TROPICAL_STRUCTURE);
    }

    // ------------------------------------------------------------------ block materialization

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    private static void put(Map<String, BlockSpec> map, int x, int y, int z, String material) {
        map.put(key(x, y, z), new BlockSpec(x, y, z, material, 0, 0, false, false, ""));
    }

    private static void put(Map<String, BlockSpec> map, BlockSpec spec) {
        map.put(key(spec.x(), spec.y(), spec.z()), spec);
    }

    /**
     * Deterministic full architectural block list. Later district layers overwrite the plaza
     * floor at Y=64 (pond, farmland, ranch floors, stage platform). Seeder-owned visuals
     * (lounge bodies, alchemy BARRIER, cooking displays) are deliberately absent so their
     * reserved air cells stay empty here.
     */
    public static List<BlockSpec> buildBlocks() {
        Map<String, BlockSpec> map = new LinkedHashMap<>();
        int inner = BOUNDARY_RADIUS - 1; // 55

        // Floor + paths.
        for (int x = -inner; x <= inner; x++) {
            for (int z = -inner; z <= inner; z++) {
                boolean path = Math.abs(x) <= 2 || Math.abs(z) <= 2
                        || Math.abs(x) == 16 || Math.abs(z) == 16;
                put(map, x, FLOOR_Y, z, path ? "POLISHED_ANDESITE" : "STONE_BRICKS");
            }
        }

        // Outer barrier wall Y=65..74 at |x|==56 / |z|==56.
        for (int i = -BOUNDARY_RADIUS; i <= BOUNDARY_RADIUS; i++) {
            for (int y = FLOOR_Y + 1; y <= FLOOR_Y + 10; y++) {
                put(map, i, y, -BOUNDARY_RADIUS, "BARRIER");
                put(map, i, y, BOUNDARY_RADIUS, "BARRIER");
            }
        }
        for (int j = -inner; j <= inner; j++) {
            for (int y = FLOOR_Y + 1; y <= FLOOR_Y + 10; y++) {
                put(map, -BOUNDARY_RADIUS, y, j, "BARRIER");
                put(map, BOUNDARY_RADIUS, y, j, "BARRIER");
            }
        }

        // Street lamps on district corners.
        int[][] lamps = {{-14, -14}, {14, -14}, {-14, 14}, {14, 14},
                {-28, -28}, {28, -28}, {-28, 28}, {28, 28}};
        for (int[] lamp : lamps) {
            for (int y = 65; y <= 67; y++) {
                put(map, lamp[0], y, lamp[1], "OAK_FENCE");
            }
            put(map, lamp[0], 68, lamp[1], "LANTERN");
        }

        // Trader stalls: counter at z=-43, corner posts, plank roof at Y=68.
        for (TraderStallSpec stall : TRADERS) {
            Aabb fp = stall.footprint();
            for (int x = fp.minX(); x <= fp.maxX(); x++) {
                put(map, x, 65, fp.maxZ(), "OAK_PLANKS");
                for (int z = fp.minZ(); z <= fp.maxZ(); z++) {
                    put(map, x, 68, z, "OAK_PLANKS");
                }
            }
            int[][] corners = {{fp.minX(), fp.minZ()}, {fp.maxX(), fp.minZ()},
                    {fp.minX(), fp.maxZ()}, {fp.maxX(), fp.maxZ()}};
            for (int[] corner : corners) {
                for (int y = 65; y <= 67; y++) {
                    put(map, corner[0], y, corner[1], "OAK_FENCE");
                }
            }
        }

        // Music stage platform (floor layer only; JUKEBOX sits on the kiosk pedestal).
        for (int x = 4; x <= 12; x++) {
            for (int z = 38; z <= 46; z++) {
                put(map, x, FLOOR_Y, z, "OAK_PLANKS");
            }
        }

        // Kiosks / gates: pedestal at interact cell plus lectern or decoration on top.
        for (KioskSpec kiosk : KIOSKS) {
            int x = kiosk.interactX();
            int y = kiosk.interactY();
            int z = kiosk.interactZ();
            String pedestal = switch (kiosk.action()) {
                case TRIAL_KIT_DISPENSER -> "CHEST";
                case MAILBOX_CLAIM -> "OAK_FENCE";
                case GACHA_ALTAR -> "GOLD_BLOCK";
                case COINTOSS_TABLE -> "OAK_PLANKS";
                case RETURN_GATE, SURVIVAL_SPAWN_GATE -> "LODESTONE";
                default -> "STONE_BRICKS";
            };
            put(map, x, y, z, pedestal);
            switch (kiosk.action()) {
                case TRIAL_KIT_DISPENSER -> put(map, x, y + 1, z, "IRON_BLOCK");
                case MAILBOX_CLAIM -> put(map, x, y + 1, z, "CHEST");
                case GACHA_ALTAR -> put(map, x, y + 1, z, "AMETHYST_BLOCK");
                case COINTOSS_TABLE -> put(map, x, y + 1, z, "GOLD_BLOCK");
                case JUKEBOX_STAGE -> put(map, x, y + 1, z, "JUKEBOX");
                case RETURN_GATE, SURVIVAL_SPAWN_GATE -> {
                    Aabb fp = kiosk.footprint();
                    for (int gx = fp.minX(); gx <= fp.maxX(); gx++) {
                        put(map, gx, fp.maxY(), z, "OBSIDIAN");
                    }
                    for (int gy = fp.minY(); gy < fp.maxY(); gy++) {
                        put(map, fp.minX(), gy, z, "OBSIDIAN");
                        put(map, fp.maxX(), gy, z, "OBSIDIAN");
                    }
                }
                case MENU_GUIDE, EARNING_GUIDE, LOGIN_REWARD, DAILY_CHALLENGE, ACHIEVEMENTS,
                        RTP_INFO_BOARD, AUCTION_COUNTER, MARKET_BOARD, COMBAT_CLASS_BOARD,
                        HUNT_DEPARTURE_BOARD, RAID_INFO_BOARD, FORGE_GUIDE ->
                    put(map, x, y + 1, z, "LECTERN");
            }
        }

        // Cooking stations: pedestals; cauldron/skillet are lit by a campfire below.
        for (CookingStationPlacement station : COOKING) {
            int x = station.supportX();
            int y = station.supportY();
            int z = station.supportZ();
            switch (station.kind()) {
                case "CUTTING_BOARD" -> put(map, x, y, z, "SMOOTH_STONE");
                case "STONE_OVEN" -> put(map, x, y, z, "BRICKS");
                case "CAFE_COUNTER" -> put(map, x, y, z, "OAK_PLANKS");
                case "SMOKER_HEARTH" -> put(map, x, y, z, "STONE_BRICKS");
                case "IRON_SKILLET" -> put(map, x, y, z, "CAMPFIRE");
                case "CAULDRON" -> {
                    put(map, x, y, z, "CAMPFIRE");
                    put(map, new BlockSpec(x, y + 1, z, "WATER_CAULDRON",
                            0, 3, false, false, ""));
                }
                default -> put(map, x, y, z, "STONE_BRICKS");
            }
        }

        // East vanilla workshop row along the east wall (x=52): six interactable blocks.
        Object[][] vanilla = {
                {"CRAFTING_TABLE", -6}, {"FURNACE", -2}, {"SMOKER", 2},
                {"BREWING_STAND", 6}, {"ANVIL", 10}, {"SMITHING_TABLE", 14}};
        for (Object[] row : vanilla) {
            put(map, 52, 65, (Integer) row[1], (String) row[0]);
        }

        // Darts backing wall (the board visuals are spawned by the lounge seeder).
        for (int x = -49; x <= -47; x++) {
            put(map, x, 65, 38, "STONE_BRICKS");
            put(map, x, 66, 38, "STONE_BRICKS");
        }

        // Fishing pond: 9x9 total, stone-brick bottom/walls, 7x7 water Y=62..64, air above.
        for (int x = POND_MIN_X; x <= POND_MAX_X; x++) {
            for (int z = POND_MIN_Z; z <= POND_MAX_Z; z++) {
                put(map, x, POND_BOTTOM_Y, z, "STONE_BRICKS");
                boolean rim = x == POND_MIN_X || x == POND_MAX_X
                        || z == POND_MIN_Z || z == POND_MAX_Z;
                for (int y = POND_WATER_MIN_Y; y <= POND_WATER_MAX_Y; y++) {
                    put(map, x, y, z, rim ? "STONE_BRICKS" : "WATER");
                }
            }
        }

        // Regen resources: crops grow from moist farmland at Y=64; others sit on the floor.
        for (RegenResourceSpot spot : REGEN) {
            boolean crop = spot.matureAge() > 0;
            if (crop) {
                put(map, new BlockSpec(spot.x(), FLOOR_Y, spot.z(), "FARMLAND",
                        7, 0, false, false, ""));
            }
            put(map, new BlockSpec(spot.x(), spot.y(), spot.z(), spot.material(),
                    spot.matureAge(), 0, false, false, ""));
        }

        buildRanch(map);
        return List.copyOf(map.values());
    }

    /** Ranch: three physically separated enclosures (allay pen / axolotl pool / tropical tank). */
    private static void buildRanch(Map<String, BlockSpec> map) {
        // 1) Allay pen: closed oak-fence rectangle over grass, hay bales in two corners.
        for (int x = ALLAY_STRUCTURE.minX(); x <= ALLAY_STRUCTURE.maxX(); x++) {
            for (int z = ALLAY_STRUCTURE.minZ(); z <= ALLAY_STRUCTURE.maxZ(); z++) {
                put(map, x, FLOOR_Y, z, "GRASS_BLOCK");
                boolean edge = x == ALLAY_STRUCTURE.minX() || x == ALLAY_STRUCTURE.maxX()
                        || z == ALLAY_STRUCTURE.minZ() || z == ALLAY_STRUCTURE.maxZ();
                if (edge) {
                    put(map, x, 65, z, "OAK_FENCE");
                }
            }
        }
        put(map, 41, 65, 31, "HAY_BLOCK");
        put(map, 46, 65, 37, "HAY_BLOCK");

        // 2) Axolotl pool: stone-brick rim/bottom, one-block-deep water inside.
        for (int x = AXOLOTL_STRUCTURE.minX(); x <= AXOLOTL_STRUCTURE.maxX(); x++) {
            for (int z = AXOLOTL_STRUCTURE.minZ(); z <= AXOLOTL_STRUCTURE.maxZ(); z++) {
                put(map, x, 63, z, "STONE_BRICKS");
                boolean rim = x == AXOLOTL_STRUCTURE.minX() || x == AXOLOTL_STRUCTURE.maxX()
                        || z == AXOLOTL_STRUCTURE.minZ() || z == AXOLOTL_STRUCTURE.maxZ();
                if (rim) {
                    put(map, x, 64, z, "STONE_BRICKS");
                    put(map, x, 65, z, "STONE_BRICKS");
                } else {
                    put(map, x, 64, z, "WATER");
                }
            }
        }

        // 3) Tropical tank: glass walls (Y=65..67), water Y=65..66 inside, stone floor.
        for (int x = TROPICAL_STRUCTURE.minX(); x <= TROPICAL_STRUCTURE.maxX(); x++) {
            for (int z = TROPICAL_STRUCTURE.minZ(); z <= TROPICAL_STRUCTURE.maxZ(); z++) {
                put(map, x, FLOOR_Y, z, "STONE_BRICKS");
                boolean wall = x == TROPICAL_STRUCTURE.minX() || x == TROPICAL_STRUCTURE.maxX()
                        || z == TROPICAL_STRUCTURE.minZ() || z == TROPICAL_STRUCTURE.maxZ();
                if (wall) {
                    for (int y = 65; y <= 67; y++) {
                        put(map, x, y, z, "GLASS");
                    }
                } else {
                    put(map, x, 65, z, "WATER");
                    put(map, x, 66, z, "WATER");
                }
            }
        }
    }
}
