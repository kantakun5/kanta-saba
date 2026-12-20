package dev.fugu.cooking.plaza;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaCookingSeeder;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.RecipeMatcher;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingKeys;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedStationRow;
import dev.fugu.cooking.feast.FeastDisplayManager;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import dev.fugu.cooking.station.CookingPotState;
import dev.fugu.cooking.station.KitchenStationManager;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-304 Lane B2（fugu-cooking）: 公共設備シード6種・練習トラフグ／昆布のトークン解決と
 * 「ふぐ刺し」一致、全器具共通の trial 捕捉・燻製永続化伝播、完成品スタンプの検証。
 * 実 {@code ItemStack} 生成は headless 不可のためフェイクスタック／フェイクワールドで検証する。
 */
class PlazaCookingSeederAndTrialPropagationTest {

    @TempDir
    Path temp;

    private static final UUID WORLD_UID = UUID.fromString("11111111-2222-3333-4444-555555555555");

    // ---- 練習アイテムとレシピ一致 ----

    @Test
    void trialTorafuguAndKombuResolveToFuguSashimiWithoutFishGuard() {
        FakeStack torafugu = (FakeStack) PlazaCookingSeederImpl.assembleTrialTorafugu(new FakeStack(Material.PUFFERFISH));
        assertTrue(CookingItems.hasTrialKitTag(torafugu));
        assertEquals((byte) 1, torafugu.metaState.pdc.get(CookingItems.KEY_TRIAL_KIT_ITEM, PersistentDataType.BYTE));
        assertEquals("練習用 トラフグ", PlainTextComponentSerializer.plainText().serialize(torafugu.metaState.displayName));
        assertTrue(CookingItems.containsTrialKitLore(torafugu.metaState.lore));

        ItemTokenResolver.ResolvedItem torafuguResolved =
                ItemTokenResolver.resolve(torafugu).orElseThrow();
        assertEquals("mat:PUFFERFISH", torafuguResolved.token().canonical());
        assertTrue(IngredientToken.ofTag(IngredientToken.TAG_ANY_FISH).matches(torafuguResolved.token()));
        assertFalse(CookingPotState.requiresFishGuard(torafuguResolved),
                "練習トラフグは希少魚10秒確認ガードを踏まず1回の右クリックで投入できる");

        FakeStack kombu = new FakeStack(Material.KELP);
        kombu.metaState.pdc.set(CookingKeys.INGREDIENT_ID, PersistentDataType.STRING, "dashi_kombu");
        kombu.metaState.lore = new ArrayList<>(List.of(
                Component.text("グルメ調理用食材"),
                Component.text("大釜や鉄フライパンへ投入して調理")));
        PlazaCookingSeederImpl.assembleTrialDashiKombu(kombu);
        assertTrue(CookingItems.hasTrialKitTag(kombu));
        assertEquals("dashi_kombu",
                kombu.metaState.pdc.get(CookingKeys.INGREDIENT_ID, PersistentDataType.STRING),
                "ing:dashi_kombu PDC を保持する");
        assertTrue(CookingItems.containsTrialKitLore(kombu.metaState.lore));
        String lastLore = PlainTextComponentSerializer.plainText().serialize(
                kombu.metaState.lore.get(kombu.metaState.lore.size() - 1));
        assertTrue(lastLore.contains("[冒険者練習キット・売却/取引不可]"),
                "trial Lore は末尾行: " + lastLore);

        ItemTokenResolver.ResolvedItem kombuResolved = ItemTokenResolver.resolve(kombu).orElseThrow();
        assertEquals("ing:dashi_kombu", kombuResolved.token().canonical());

        RecipeMatcher.MatchResult match = RecipeMatcher.match(
                DishStation.CUTTING_BOARD,
                List.of(torafuguResolved.token(), kombuResolved.token()));
        assertTrue(match.isStandardDish());
        assertEquals("fugu_sashimi", match.dish().orElseThrow().id());
        assertTrue(match.preferredStationMatched());
    }

    @Test
    void potStateCapturesTrialAtInsertionAndKeepsItUntilReset() {
        ItemStack trialFish = PlazaCookingSeederImpl.assembleTrialTorafugu(new FakeStack(Material.PUFFERFISH));
        ItemTokenResolver.ResolvedItem resolved = ItemTokenResolver.resolve(trialFish).orElseThrow();

        CookingPotState state = new CookingPotState();
        assertFalse(state.hasTrialIngredient());
        assertTrue(state.addIngredient(resolved, trialFish, true, null));
        assertTrue(state.hasTrialIngredient(), "投入時にスナップショットから捕捉される");
        state.clearIngredients();
        assertTrue(state.hasTrialIngredient(), "完成経路がクリア後に読んでも保持される");
        state.resetCookingState();
        assertFalse(state.hasTrialIngredient());

        // 通常素材では捕捉されない
        FakeStack plainKombu = new FakeStack(Material.KELP);
        plainKombu.metaState.pdc.set(CookingKeys.INGREDIENT_ID, PersistentDataType.STRING, "dashi_kombu");
        ItemTokenResolver.ResolvedItem plainResolved = ItemTokenResolver.resolve(plainKombu).orElseThrow();
        CookingPotState plainState = new CookingPotState();
        assertTrue(plainState.addIngredient(plainResolved, plainKombu, true, null));
        assertFalse(plainState.hasTrialIngredient());
    }

    @Test
    void trialMarkerStampingIsIdempotentAndConditional() {
        FakeStack dish = new FakeStack(Material.COOKED_SALMON);
        assertTrue(CookingItems.applyTrialKitMarker(dish));
        assertTrue(CookingItems.applyTrialKitMarker(dish));
        assertTrue(CookingItems.hasTrialKitTag(dish));
        assertEquals((byte) 1, dish.metaState.pdc.get(CookingItems.KEY_TRIAL_KIT_ITEM, PersistentDataType.BYTE));
        long trialLines = dish.metaState.lore.stream()
                .filter(line -> CookingItems.containsTrialKitLore(List.of(line)))
                .count();
        assertEquals(1, trialLines, "Lore は重複付与しない");

        FakeStack untouched = new FakeStack(Material.COOKED_SALMON);
        CookingItems.stampTrialKitIfNeeded(untouched, false);
        assertFalse(CookingItems.hasTrialKitTag(untouched));
        CookingItems.stampTrialKitIfNeeded(untouched, true);
        assertTrue(CookingItems.hasTrialKitTag(untouched));
        assertFalse(CookingItems.applyTrialKitMarker((ItemStack) null));
        assertFalse(CookingItems.applyTrialKitMarker((PersistentDataContainer) null));
        assertFalse(CookingItems.hasTrialKitTag(null));
    }

    @Test
    void trialDishBlockedForFeastDistinguishesTaggedUntaggedAndNull() {
        // B-304 P1-1: byte 1 付きは大皿設置不可。
        FakeStack byteTagged = new FakeStack(Material.COOKED_SALMON);
        byteTagged.metaState.pdc.set(CookingItems.KEY_TRIAL_KIT_ITEM, PersistentDataType.BYTE, (byte) 1);
        assertTrue(FeastDisplayManager.isTrialDishBlockedForFeast(byteTagged));

        // B-304 P1-1: string 等の型違いでもキー存在のみで設置不可（型不問）。
        FakeStack stringTagged = new FakeStack(Material.COOKED_SALMON);
        stringTagged.metaState.pdc.set(CookingItems.KEY_TRIAL_KIT_ITEM, PersistentDataType.STRING, "trial");
        assertTrue(FeastDisplayManager.isTrialDishBlockedForFeast(stringTagged));

        // 無タグ料理と null は設置可（従来動作）。
        assertFalse(FeastDisplayManager.isTrialDishBlockedForFeast(new FakeStack(Material.COOKED_SALMON)));
        assertFalse(FeastDisplayManager.isTrialDishBlockedForFeast(null));
    }

    @Test
    void smokerTrialPersistenceSurvivesViaSentinelAndSnapshotToken() {
        List<String> appended = KitchenStationManager.appendSmokerTrialTokenIfNeeded(List.of("AAA="), true);
        assertEquals(List.of("AAA=", KitchenStationManager.SMOKER_TRIAL_TOKEN), appended);
        assertEquals(appended, KitchenStationManager.appendSmokerTrialTokenIfNeeded(appended, true),
                "センチネルは二重に追加しない");
        assertEquals(List.of("AAA="), KitchenStationManager.appendSmokerTrialTokenIfNeeded(List.of("AAA="), false));

        CookingDatabase.SmokerJobRow sentinelJob = new CookingDatabase.SmokerJobRow(
                "st-1", UUID.randomUUID().toString(), "Chef",
                "[\"AAA=\",\"" + KitchenStationManager.SMOKER_TRIAL_TOKEN + "\"]", "[]", "[]", 1, 1_000L);
        assertTrue(KitchenStationManager.smokerJobTrialUsed(sentinelJob));

        CookingDatabase.SmokerJobRow seasoningSentinelJob = new CookingDatabase.SmokerJobRow(
                "st-2", UUID.randomUUID().toString(), "Chef",
                "[]", "[\"" + KitchenStationManager.SMOKER_TRIAL_TOKEN + "\"]", "[]", 1, 1_000L);
        assertTrue(KitchenStationManager.smokerJobTrialUsed(seasoningSentinelJob));

        CookingDatabase.SmokerJobRow plainJob = new CookingDatabase.SmokerJobRow(
                "st-3", UUID.randomUUID().toString(), "Chef", "[]", "[]", "[]", 1, 1_000L);
        assertFalse(KitchenStationManager.smokerJobTrialUsed(plainJob));
        assertFalse(KitchenStationManager.smokerJobTrialUsed(null));

        // 復元経路: ジョブの trial フラグがポット状態へ戻る
        CookingPotState restored = new CookingPotState();
        restored.restoreTrialIngredientUsed(KitchenStationManager.smokerJobTrialUsed(sentinelJob));
        assertTrue(restored.hasTrialIngredient());
    }

    @Test
    void allSixStationKindsAreCoveredBySeederMapping() {
        assertEquals(Set.of(
                        PlazaCookingSeeder.StationKind.CUTTING_BOARD,
                        PlazaCookingSeeder.StationKind.STONE_OVEN,
                        PlazaCookingSeeder.StationKind.CAFE_COUNTER,
                        PlazaCookingSeeder.StationKind.SMOKER_HEARTH,
                        PlazaCookingSeeder.StationKind.IRON_SKILLET,
                        PlazaCookingSeeder.StationKind.CAULDRON),
                Set.of(PlazaCookingSeeder.StationKind.values()));
        // まな板系4種＋フライパンは UtensilType へ、大鍋だけがバニラブロック設備。
        for (PlazaCookingSeeder.StationKind kind : List.of(
                PlazaCookingSeeder.StationKind.CUTTING_BOARD,
                PlazaCookingSeeder.StationKind.STONE_OVEN,
                PlazaCookingSeeder.StationKind.CAFE_COUNTER,
                PlazaCookingSeeder.StationKind.SMOKER_HEARTH,
                PlazaCookingSeeder.StationKind.IRON_SKILLET)) {
            assertNotNull(UtensilType.valueOf(kind.name()), kind.name());
        }
        assertEquals(AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString(),
                "00000000-0000-0000-0000-000000000304");
    }

    // ---- シード6種 ----

    @Test
    void seederInstallsAllSixKindsIdempotentlyWithPlazaOwner() throws Exception {
        Path dbPath = temp.resolve("seed.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            FakeWorld world = new FakeWorld();
            // まな板系の台座（固体）＋器具空間は既定で AIR。
            for (int x : new int[] {10, 20, 30, 40}) {
                world.setType(x, 64, 10, Material.STONE);
            }
            List<PlacedStationRow> kitchenRegistered = new ArrayList<>();
            List<String> skilletRegistered = new ArrayList<>();
            PlazaCookingSeederImpl seeder = new PlazaCookingSeederImpl(
                    Logger.getLogger("PlazaCookingSeederAndTrialPropagationTest"),
                    db,
                    uid -> WORLD_UID.equals(uid) ? world.world() : null,
                    (row, w) -> {
                        kitchenRegistered.add(row);
                        return true;
                    },
                    (row, w) -> {
                        skilletRegistered.add(row.id());
                        return true;
                    });

            List<PlazaCookingSeeder.StationSpec> specs = allSixSpecs();
            assertEquals(6, seeder.ensurePublicStations(specs));

            assertEquals(4, db.listAllPlacedStations().size());
            for (PlacedStationRow row : db.listAllPlacedStations()) {
                assertEquals(AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString(), row.ownerUuid());
            }
            assertEquals(Set.of("CUTTING_BOARD", "STONE_OVEN", "CAFE_COUNTER", "SMOKER_HEARTH"),
                    Set.copyOf(db.listAllPlacedStations().stream().map(PlacedStationRow::stationType).toList()));
            assertEquals(1, db.listAllSkillets().size());
            assertEquals(AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString(),
                    db.listAllSkillets().get(0).ownerUuid());
            assertEquals(4, kitchenRegistered.size());
            assertEquals(1, skilletRegistered.size());

            // フライパン下段＝点火済み焚き火、大鍋下段＝点火済み焚き火・上段＝満水大鍋。
            assertEquals(Material.CAMPFIRE, world.typeAt(50, 64, 10));
            assertTrue(world.litAt(50, 64, 10));
            assertFalse(world.signalAt(50, 64, 10));
            assertEquals(Material.CAMPFIRE, world.typeAt(60, 64, 10));
            assertTrue(world.litAt(60, 64, 10));
            assertEquals(Material.WATER_CAULDRON, world.typeAt(60, 65, 10));
            assertEquals(3, world.levelAt(60, 65, 10));

            // 冪等再実行: 件数は増えず、全件成功として数える。
            assertEquals(6, seeder.ensurePublicStations(specs));
            assertEquals(4, db.listAllPlacedStations().size());
            assertEquals(1, db.listAllSkillets().size());
            assertEquals(8, kitchenRegistered.size());
            assertEquals(2, skilletRegistered.size());
        }
    }

    @Test
    void seederSkipsForeignOwnerWorldMismatchAndClosedDb() throws Exception {
        Path dbPath = temp.resolve("seed-foreign.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            FakeWorld world = new FakeWorld();
            world.setType(10, 64, 10, Material.STONE);
            UUID foreignOwner = UUID.randomUUID();
            db.insertPlacedStation(new PlacedStationRow(
                    "foreign-1", DishStation.CUTTING_BOARD, "fugu_hub", 10, 64, 10, 0f,
                    foreignOwner.toString(), 1_000L));

            List<PlacedStationRow> registered = new ArrayList<>();
            PlazaCookingSeederImpl seeder = new PlazaCookingSeederImpl(
                    Logger.getLogger("PlazaCookingSeederAndTrialPropagationTest"),
                    db,
                    uid -> WORLD_UID.equals(uid) ? world.world() : null,
                    (row, w) -> {
                        registered.add(row);
                        return true;
                    },
                    (row, w) -> true);

            PlazaCookingSeeder.StationSpec spec = new PlazaCookingSeeder.StationSpec(
                    PlazaCookingSeeder.StationKind.CUTTING_BOARD, "fugu_hub", WORLD_UID, 1, 10, 64, 10, 0f);
            assertEquals(0, seeder.ensurePublicStations(List.of(spec)),
                    "別オーナー設置物は上書きしない");
            assertEquals(foreignOwner.toString(),
                    db.findPlacedStation("foreign-1").orElseThrow().ownerUuid());
            assertTrue(registered.isEmpty());

            // ワールド名不一致はスキップする。
            PlazaCookingSeeder.StationSpec wrongWorld = new PlazaCookingSeeder.StationSpec(
                    PlazaCookingSeeder.StationKind.CUTTING_BOARD, "other_world", WORLD_UID, 1, 20, 64, 10, 0f);
            assertEquals(0, seeder.ensurePublicStations(List.of(wrongWorld)));
        }

        // DB 閉鎖時は全件スキップする（B-271 保全ゲート）。
        CookingDatabase closedDb = new CookingDatabase(temp.resolve("seed-closed.db"));
        closedDb.close();
        PlazaCookingSeederImpl closedSeeder = new PlazaCookingSeederImpl(
                Logger.getLogger("PlazaCookingSeederAndTrialPropagationTest"),
                closedDb,
                uid -> null,
                null,
                null);
        assertEquals(0, closedSeeder.ensurePublicStations(allSixSpecs()));
    }

    private static List<PlazaCookingSeeder.StationSpec> allSixSpecs() {
        return List.of(
                new PlazaCookingSeeder.StationSpec(PlazaCookingSeeder.StationKind.CUTTING_BOARD,
                        "fugu_hub", WORLD_UID, 1, 10, 64, 10, 0f),
                new PlazaCookingSeeder.StationSpec(PlazaCookingSeeder.StationKind.STONE_OVEN,
                        "fugu_hub", WORLD_UID, 1, 20, 64, 10, 90f),
                new PlazaCookingSeeder.StationSpec(PlazaCookingSeeder.StationKind.CAFE_COUNTER,
                        "fugu_hub", WORLD_UID, 1, 30, 64, 10, 180f),
                new PlazaCookingSeeder.StationSpec(PlazaCookingSeeder.StationKind.SMOKER_HEARTH,
                        "fugu_hub", WORLD_UID, 1, 40, 64, 10, 270f),
                new PlazaCookingSeeder.StationSpec(PlazaCookingSeeder.StationKind.IRON_SKILLET,
                        "fugu_hub", WORLD_UID, 1, 50, 64, 10, 0f),
                new PlazaCookingSeeder.StationSpec(PlazaCookingSeeder.StationKind.CAULDRON,
                        "fugu_hub", WORLD_UID, 1, 60, 64, 10, 0f));
    }

    // ---- fakes ----

    private static final class FakePdc implements PersistentDataContainer {
        final Map<NamespacedKey, Object> values;

        FakePdc() {
            this.values = new HashMap<>();
        }

        FakePdc(Map<NamespacedKey, Object> source) {
            this.values = new HashMap<>(source);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T, Z> Z get(NamespacedKey key, PersistentDataType<T, Z> type) {
            return (Z) values.get(key);
        }

        @Override
        public <T, Z> boolean has(NamespacedKey key, PersistentDataType<T, Z> type) {
            return values.containsKey(key);
        }

        @Override
        public <T, Z> void set(NamespacedKey key, PersistentDataType<T, Z> type, Z value) {
            values.put(key, value);
        }

        @Override
        public void remove(NamespacedKey key) {
            values.remove(key);
        }

        @Override
        public void readFromBytes(byte[] bytes, boolean clear) {
            throw new UnsupportedOperationException("fake PDC");
        }

        @Override
        public boolean isEmpty() {
            return values.isEmpty();
        }

        @Override
        public int getSize() {
            return values.size();
        }

        @Override
        public boolean has(NamespacedKey key) {
            return values.containsKey(key);
        }

        @Override
        public <T, Z> Z getOrDefault(NamespacedKey key, PersistentDataType<T, Z> type, Z fallback) {
            Z v = get(key, type);
            return v != null ? v : fallback;
        }

        @Override
        public void copyTo(PersistentDataContainer target, boolean clear) {
            throw new UnsupportedOperationException("fake PDC");
        }

        @Override
        public org.bukkit.persistence.PersistentDataAdapterContext getAdapterContext() {
            return null;
        }

        @Override
        public byte[] serializeToBytes() {
            throw new UnsupportedOperationException("fake PDC");
        }

        @Override
        public Set<NamespacedKey> getKeys() {
            return new HashSet<>(values.keySet());
        }
    }

    private static final class FakeMetaState {
        final FakePdc pdc;
        List<Component> lore = new ArrayList<>();
        Component displayName;

        FakeMetaState() {
            this.pdc = new FakePdc();
        }

        FakeMetaState(FakePdc pdc, List<Component> lore, Component displayName) {
            this.pdc = pdc;
            this.lore = lore == null ? new ArrayList<>() : new ArrayList<>(lore);
            this.displayName = displayName;
        }
    }

    private static ItemMeta fakeMeta(FakeMetaState state) {
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "getPersistentDataContainer":
                    return state.pdc;
                case "lore":
                    if (args == null || args.length == 0) {
                        return state.lore;
                    }
                    @SuppressWarnings("unchecked")
                    List<Component> newLore = (List<Component>) args[0];
                    state.lore = newLore == null ? new ArrayList<>() : new ArrayList<>(newLore);
                    return null;
                case "displayName":
                    if (args == null || args.length == 0) {
                        return state.displayName;
                    }
                    state.displayName = (Component) args[0];
                    return null;
                case "hasLore":
                    return state.lore != null && !state.lore.isEmpty();
                case "toString":
                    return "FakeMeta";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == (args != null && args.length > 0 ? args[0] : null);
                default:
                    return defaultReturn(method.getReturnType());
            }
        };
        return (ItemMeta) Proxy.newProxyInstance(
                ItemMeta.class.getClassLoader(), new Class<?>[] {ItemMeta.class}, handler);
    }

    private static final class FakeStack extends ItemStack {
        private final Material type;
        private final AtomicInteger amount;
        final FakeMetaState metaState;
        private ItemMeta meta;

        FakeStack(Material type) {
            this(type, 1, new FakeMetaState());
        }

        private FakeStack(Material type, int amount, FakeMetaState metaState) {
            this.type = type;
            this.amount = new AtomicInteger(amount);
            this.metaState = metaState;
            this.meta = fakeMeta(metaState);
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount.get();
        }

        @Override
        public void setAmount(int amount) {
            this.amount.set(amount);
        }

        @Override
        public boolean hasItemMeta() {
            return true;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }

        @Override
        public boolean setItemMeta(ItemMeta meta) {
            this.meta = meta;
            return true;
        }

        @Override
        public ItemStack clone() {
            FakeMetaState copy = new FakeMetaState(
                    new FakePdc(metaState.pdc.values), metaState.lore, metaState.displayName);
            return new FakeStack(type, amount.get(), copy);
        }
    }

    private static final class FakeWorld {
        private final Map<String, Material> types = new HashMap<>();
        private final Map<String, AtomicBoolean> lit = new HashMap<>();
        private final Map<String, AtomicBoolean> signal = new HashMap<>();
        private final Map<String, AtomicInteger> levels = new HashMap<>();
        private final List<String> setTypeLog = new ArrayList<>();
        private World world;

        private static String key(int x, int y, int z) {
            return x + "," + y + "," + z;
        }

        void setType(int x, int y, int z, Material type) {
            types.put(key(x, y, z), type);
        }

        Material typeAt(int x, int y, int z) {
            return types.getOrDefault(key(x, y, z), Material.AIR);
        }

        boolean litAt(int x, int y, int z) {
            AtomicBoolean v = lit.get(key(x, y, z));
            return v != null && v.get();
        }

        boolean signalAt(int x, int y, int z) {
            AtomicBoolean v = signal.get(key(x, y, z));
            return v != null && v.get();
        }

        int levelAt(int x, int y, int z) {
            AtomicInteger v = levels.get(key(x, y, z));
            return v == null ? 0 : v.get();
        }

        World world() {
            if (world != null) {
                return world;
            }
            World[] self = new World[1];
            World proxy = (World) Proxy.newProxyInstance(
                    World.class.getClassLoader(),
                    new Class<?>[] {World.class},
                    (p, method, args) -> {
                        switch (method.getName()) {
                            case "getName":
                                return "fugu_hub";
                            case "getUID":
                                return WORLD_UID;
                            case "isChunkLoaded":
                                return true;
                            case "getBlockAt": {
                                int x;
                                int y;
                                int z;
                                if (args[0] instanceof Integer xi) {
                                    x = xi;
                                    y = (Integer) args[1];
                                    z = (Integer) args[2];
                                } else {
                                    org.bukkit.Location loc = (org.bukkit.Location) args[0];
                                    x = loc.getBlockX();
                                    y = loc.getBlockY();
                                    z = loc.getBlockZ();
                                }
                                return block(self[0], x, y, z);
                            }
                            case "getNearbyEntities":
                                return List.of();
                            case "toString":
                                return "FakeWorld[fugu_hub]";
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == (args != null && args.length > 0 ? args[0] : null);
                            default:
                                return defaultReturn(method.getReturnType());
                        }
                    });
            self[0] = proxy;
            world = proxy;
            return proxy;
        }

        private Block block(World worldRef, int x, int y, int z) {
            String k = key(x, y, z);
            return (Block) Proxy.newProxyInstance(
                    Block.class.getClassLoader(),
                    new Class<?>[] {Block.class},
                    (p, method, args) -> {
                        switch (method.getName()) {
                            case "getWorld":
                                return worldRef;
                            case "getX":
                                return x;
                            case "getY":
                                return y;
                            case "getZ":
                                return z;
                            case "getType":
                                return typeAt(x, y, z);
                            case "setType": {
                                Material mat = (Material) args[0];
                                types.put(k, mat);
                                setTypeLog.add(mat.name() + "@" + k);
                                if (mat == Material.CAMPFIRE) {
                                    lit.computeIfAbsent(k, ignored -> new AtomicBoolean(false)).set(false);
                                    signal.computeIfAbsent(k, ignored -> new AtomicBoolean(false)).set(false);
                                }
                                if (mat == Material.WATER_CAULDRON) {
                                    levels.computeIfAbsent(k, ignored -> new AtomicInteger(0)).set(0);
                                }
                                return true;
                            }
                            case "getBlockData":
                                return blockData(x, y, z);
                            case "setBlockData":
                                return true;
                            case "isPassable":
                            case "isEmpty":
                            case "isReplaceable":
                                return typeAt(x, y, z) == Material.AIR;
                            case "isLiquid":
                                return false;
                            case "toString":
                                return "FakeBlock[" + k + "]";
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == (args != null && args.length > 0 ? args[0] : null);
                            default:
                                return defaultReturn(method.getReturnType());
                        }
                    });
        }

        private Object blockData(int x, int y, int z) {
            String k = key(x, y, z);
            Material type = typeAt(x, y, z);
            if (type == Material.CAMPFIRE) {
                AtomicBoolean litState = lit.computeIfAbsent(k, ignored -> new AtomicBoolean(false));
                AtomicBoolean signalState = signal.computeIfAbsent(k, ignored -> new AtomicBoolean(false));
                return Proxy.newProxyInstance(
                        Campfire.class.getClassLoader(),
                        new Class<?>[] {Campfire.class},
                        (p, method, args) -> {
                            switch (method.getName()) {
                                case "isLit":
                                    return litState.get();
                                case "setLit":
                                    litState.set((Boolean) args[0]);
                                    return null;
                                case "isSignalFire":
                                    return signalState.get();
                                case "setSignalFire":
                                    signalState.set((Boolean) args[0]);
                                    return null;
                                case "getMaterial":
                                    return Material.CAMPFIRE;
                                case "clone":
                                    return p;
                                default:
                                    return defaultReturn(method.getReturnType());
                            }
                        });
            }
            if (type == Material.WATER_CAULDRON) {
                AtomicInteger level = levels.computeIfAbsent(k, ignored -> new AtomicInteger(0));
                return Proxy.newProxyInstance(
                        Levelled.class.getClassLoader(),
                        new Class<?>[] {Levelled.class},
                        (p, method, args) -> {
                            switch (method.getName()) {
                                case "getLevel":
                                    return level.get();
                                case "setLevel":
                                    level.set((Integer) args[0]);
                                    return null;
                                case "getMinimumLevel":
                                    return 0;
                                case "getMaximumLevel":
                                    return 3;
                                case "getMaterial":
                                    return Material.WATER_CAULDRON;
                                case "clone":
                                    return p;
                                default:
                                    return defaultReturn(method.getReturnType());
                            }
                        });
            }
            return Proxy.newProxyInstance(
                    org.bukkit.block.data.BlockData.class.getClassLoader(),
                    new Class<?>[] {org.bukkit.block.data.BlockData.class},
                    (p, method, args) -> method.getName().equals("getMaterial")
                            ? type
                            : defaultReturn(method.getReturnType()));
        }
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
