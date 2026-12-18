package dev.fugu.cooking.items;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.RecipeMatcher;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/**
 * F4 P2: ボス料理アイテムの保護マーカー PDC（{@code fugu_bosslife:boss_prep_item}=Byte 1）の検証。
 *
 * <p>headless限界: 実 {@code ItemStack} 生成はサーバー（ItemFactory）が必要なため、
 * 本テストでは全生成経路が通るファンネル {@link CookingItems#applyBossPrepMarker}
 * （{@code buildDishItem} から呼ばれる）をフェイクPDCで直接検証する。
 * 実アイテムへの付与はライブテストで確認する。</p>
 */
class BossPrepMarkerTest {

    /** Map裏付けの最小フェイクPDC（set/get/has のみ実動作）。 */
    private static final class FakePdc implements PersistentDataContainer {
        private final Map<NamespacedKey, Object> values = new HashMap<>();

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

    @Test
    void bossPrepMarkerKeyIsInBossLifeNamespace() {
        assertEquals("fugu_bosslife", CookingItems.KEY_BOSS_PREP_ITEM.getNamespace());
        assertEquals("boss_prep_item", CookingItems.KEY_BOSS_PREP_ITEM.getKey());
        assertEquals("boss_prep_item", CookingItems.BOSS_PREP_ITEM_KEY_NAME);
        assertEquals("fugu_bosslife:boss_prep_item", CookingItems.KEY_BOSS_PREP_ITEM.toString());
    }

    @Test
    void bossDishesGetMarkerAndStandard40DoNot() {
        // ボス料理4種: Byte 1 のマーカーが付く
        assertEquals(4, DishCatalog.bossDishes().size());
        for (DishDefinition boss : DishCatalog.bossDishes()) {
            FakePdc pdc = new FakePdc();
            assertTrue(CookingItems.shouldMarkBossPrep(boss.bossPrep()), boss.id());
            assertTrue(CookingItems.applyBossPrepMarker(pdc, boss.bossPrep()), boss.id());
            assertTrue(pdc.has(CookingItems.KEY_BOSS_PREP_ITEM, PersistentDataType.BYTE), boss.id());
            assertEquals((byte) 1,
                    pdc.get(CookingItems.KEY_BOSS_PREP_ITEM, PersistentDataType.BYTE),
                    boss.id());
        }

        // 定番40種: マーカーを付けない（既存挙動不変）
        assertEquals(40, DishCatalog.allDishes().size());
        for (DishDefinition standard : DishCatalog.allDishes()) {
            FakePdc pdc = new FakePdc();
            assertFalse(CookingItems.shouldMarkBossPrep(standard.bossPrep()), standard.id());
            assertFalse(CookingItems.applyBossPrepMarker(pdc, standard.bossPrep()), standard.id());
            assertTrue(pdc.isEmpty(), "定番には何も付けない: " + standard.id());
        }

        // null/空マップでも付けない
        FakePdc pdc = new FakePdc();
        assertFalse(CookingItems.applyBossPrepMarker(pdc, null));
        assertFalse(CookingItems.applyBossPrepMarker(pdc, Map.of()));
        assertFalse(CookingItems.applyBossPrepMarker(null, Map.of(
                dev.fugu.api.combat.BossPrepService.Kind.DISH_OFFENSE, 0.03)));
        assertTrue(pdc.isEmpty());
        assertFalse(CookingItems.hasBossPrepMarker(null));
    }

    @Test
    void gateOffBossDishesAreNotGenerated() {
        // ゲートOFFでは表示対象にボス料理が無く、調理照合でも定番料理として生成されない
        assertTrue(DishCatalog.visibleDishes(false).stream()
                .noneMatch(DishDefinition::isBossDish));
        for (DishDefinition boss : DishCatalog.bossDishes()) {
            var match = RecipeMatcher.match(
                    boss.preferredStation(), boss.ingredients(), false);
            assertTrue(match.isAiCustom(),
                    "ゲートOFFではボス料理を生成しない: " + boss.id());
            assertTrue(match.dish().isEmpty(), boss.id());
        }
        // ゲートONでは生成可能（マーカー対象になる）
        assertTrue(DishCatalog.visibleDishes(true).stream()
                .filter(DishDefinition::isBossDish)
                .allMatch(d -> CookingItems.shouldMarkBossPrep(d.bossPrep())));
    }

    /**
     * 独立パトロール P2: ボス料理4種には {@code item_model} を付けない
     * （リソースパックにモデルが無く、欠損モデル表示になるため。ベース素材へフォールバック）。
     * 定番40種には従来どおり付ける。実 {@code ItemStack} 生成は headless 不可のため、
     * 生成ファンネル（{@code createStandardDish} → {@code buildDishItem}）が使う純ヘルパー
     * {@link CookingItems#dishItemModelId} / {@link CookingItems#shouldApplyDishItemModel} で固定する。
     */
    @Test
    void bossDishesGetNoItemModelWhileStandard40KeepTheirs() {
        assertEquals(4, DishCatalog.bossDishes().size());
        for (DishDefinition boss : DishCatalog.bossDishes()) {
            assertTrue(boss.isBossDish(), boss.id());
            assertFalse(CookingItems.shouldApplyDishItemModel(boss), boss.id());
            assertNull(CookingItems.dishItemModelId(boss),
                    "ボス料理には item_model を付けない: " + boss.id());
        }

        assertEquals(40, DishCatalog.allDishes().size());
        for (DishDefinition standard : DishCatalog.allDishes()) {
            assertFalse(standard.isBossDish(), standard.id());
            assertTrue(CookingItems.shouldApplyDishItemModel(standard), standard.id());
            assertEquals(standard.itemModelId(), CookingItems.dishItemModelId(standard), standard.id());
            assertEquals("dish_" + standard.id(), CookingItems.dishItemModelId(standard), standard.id());
        }

        assertFalse(CookingItems.shouldApplyDishItemModel(null));
        assertNull(CookingItems.dishItemModelId(null));
    }
}
