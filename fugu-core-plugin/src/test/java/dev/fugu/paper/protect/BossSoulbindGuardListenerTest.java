package dev.fugu.paper.protect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import io.papermc.paper.datacomponent.DataComponentType;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/** {@link BossSoulbindGuardListener} の保護判定テスト（B-251 レーン C1）。 */
class BossSoulbindGuardListenerTest {

    @Test
    void namespaceMatchIsProtectedAndNeighbourNamespaceIsNot() {
        assertTrue(BossSoulbindGuardListener.containsProtectedNamespace(List.of("fugu_bosslife")));
        assertTrue(BossSoulbindGuardListener.containsProtectedNamespace(
                List.of("minecraft", BossResidueCatalog.PDC_NAMESPACE)));
        assertFalse(BossSoulbindGuardListener.containsProtectedNamespace(
                List.of("fugu_bosslife_extra")));
        assertFalse(BossSoulbindGuardListener.containsProtectedNamespace(List.of()));
        assertFalse(BossSoulbindGuardListener.containsProtectedNamespace(null));
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
    }

    @Test
    void itemStackWithBossLifePdcIsProtectedRegardlessOfKeyOrValueType() {
        String ns = BossResidueCatalog.PDC_NAMESPACE + ":";
        assertTrue(BossSoulbindGuardListener.isProtected(stackWithKey(ns + BossResidueCatalog.PDC_RESIDUE_ID)));
        assertTrue(BossSoulbindGuardListener.isProtected(stackWithKey(ns + BossResidueCatalog.PDC_REFINED_ID)));
        assertTrue(BossSoulbindGuardListener.isProtected(stackWithKey(ns + BossResidueCatalog.PDC_BOSS_ONLY)));
        assertTrue(BossSoulbindGuardListener.isProtected(stackWithKey(ns + BossResidueCatalog.PDC_BOSS_ID)));
        assertTrue(BossSoulbindGuardListener.isProtected(stackWithKey(ns + BossResidueCatalog.PDC_TIER)));
        assertTrue(BossSoulbindGuardListener.isProtected(stackWithKey("fugu_bosslife:future_processed_id")));
        // 値の型が変わっても名前空間走査で保護する
        assertTrue(BossSoulbindGuardListener.isProtected(
                stackWithEntry("fugu_bosslife:residue_id", 42)));
        assertTrue(BossSoulbindGuardListener.isProtected(
                stackWithEntry("fugu_bosslife:boss_only", "yes")));
    }

    @Test
    void plainVanillaAndExistingCustomItemsAreNotProtected() {
        assertFalse(BossSoulbindGuardListener.isProtected(null));
        assertFalse(BossSoulbindGuardListener.isProtected(plainStack()));
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithKey("fugu_raid:raid_loot")));
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithKey("fugu_raid:residue_id")));
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithKey("fugu_cooking:dish_id")));
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithKey("fugu_bosslife_extra:residue_id")));
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithKey("fugu:residue_id")));
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithKeys()));
        assertFalse(BossSoulbindGuardListener.isProtected(airStackWithPdc()));
    }

    @Test
    void rawResidueCheckIsLimitedToResidueKeys() {
        assertTrue(BossSoulbindGuardListener.isRawResidueKey("fugu_bosslife", "residue_id"));
        assertTrue(BossSoulbindGuardListener.isRawResidueKey("fugu_bosslife", "refined_id"));
        // P1-1: boss_only は加工品（道具）にも付くため生残滓キーにしない
        assertFalse(BossSoulbindGuardListener.isRawResidueKey("fugu_bosslife", "boss_only"));
        assertFalse(BossSoulbindGuardListener.isRawResidueKey("fugu_bosslife", "tool_id"));
        assertFalse(BossSoulbindGuardListener.isRawResidueKey("fugu_bosslife", "dish_id"));
        assertFalse(BossSoulbindGuardListener.isRawResidueKey("fugu_bosslife", "future_processed_id"));
        assertFalse(BossSoulbindGuardListener.isRawResidueKey("fugu_bosslife_extra", "residue_id"));
        assertFalse(BossSoulbindGuardListener.isRawResidueKey("minecraft", "residue_id"));
        assertFalse(BossSoulbindGuardListener.isRawResidueKey(null, "residue_id"));
        assertFalse(BossSoulbindGuardListener.isRawResidueKey("fugu_bosslife", null));
    }

    @Test
    void rawResidueItemStackDetectionExcludesFutureProcessedItems() {
        ItemStack residue = stackWithKey("fugu_bosslife:residue_id");
        ItemStack refined = stackWithKey("fugu_bosslife:refined_id");
        ItemStack bossOnly = stackWithKey("fugu_bosslife:boss_only");
        ItemStack futureDish = stackWithKey("fugu_bosslife:dish_id");
        assertTrue(BossSoulbindGuardListener.isRawResidue(residue));
        assertTrue(BossSoulbindGuardListener.isRawResidue(refined));
        // P1-1: boss_only のみでは生残滓としない
        assertFalse(BossSoulbindGuardListener.isRawResidue(bossOnly));
        // 将来の加工品は一般保護の対象だが、生残滓判定では食べる/設置を遮断しない
        assertTrue(BossSoulbindGuardListener.isProtected(futureDish));
        assertFalse(BossSoulbindGuardListener.isRawResidue(futureDish));
        assertFalse(BossSoulbindGuardListener.isRawResidue(null));
        assertFalse(BossSoulbindGuardListener.isRawResidue(plainStack()));
    }

    @Test
    void interactBlocksOnlyUnrefinedResidueAndRefinedStaysProtectedElsewhere() {
        // F4 P1: 右クリック遮断は未精錬生残滓のみ。精錬残滓はステーション投入を許可する。
        ItemStack residue = stackWithKey("fugu_bosslife:residue_id");
        ItemStack refined = stackWithKey("fugu_bosslife:refined_id");
        ItemStack both =
                stackWithKeys("fugu_bosslife:residue_id", "fugu_bosslife:refined_id");
        assertTrue(BossSoulbindGuardListener.shouldBlockInteract(residue));
        assertFalse(BossSoulbindGuardListener.shouldBlockInteract(refined));
        // residue_id と refined_id の両方を持つ不正アイテムは生残滓扱いで遮断
        assertTrue(BossSoulbindGuardListener.shouldBlockInteract(both));
        assertFalse(BossSoulbindGuardListener.shouldBlockInteract(processedToolStack()));
        assertFalse(BossSoulbindGuardListener.shouldBlockInteract(plainStack()));
        assertFalse(BossSoulbindGuardListener.shouldBlockInteract((ItemStack) null));
        // 純 Java 判定でも同じ条件
        assertTrue(BossSoulbindGuardListener.shouldBlockInteract(
                List.of("fugu_bosslife:residue_id")));
        assertFalse(BossSoulbindGuardListener.shouldBlockInteract(
                List.of("fugu_bosslife:refined_id")));
        assertTrue(BossSoulbindGuardListener.shouldBlockInteract(
                List.of("fugu_bosslife:residue_id", "fugu_bosslife:refined_id")));
        assertFalse(BossSoulbindGuardListener.shouldBlockInteract(
                List.of("fugu_bosslife_extra:residue_id")));
        assertFalse(BossSoulbindGuardListener.shouldBlockInteract(List.of("residue_id")));
        assertFalse(BossSoulbindGuardListener.shouldBlockInteract((Iterable<String>) null));
        // 精錬残滓の一般保護は維持: ドロップ/ホッパーは isProtected、拾得は death_owner なし不可
        assertTrue(BossSoulbindGuardListener.isProtected(refined));
        assertTrue(BossSoulbindGuardListener.anyProtected(new ItemStack[] {refined}));
        assertFalse(BossSoulbindGuardListener.isPickupAllowed(
                refined, UUID.fromString("33333333-3333-3333-3333-333333333333")));
        // 食べる遮断（consume 用の生残滓判定）は精錬残滓にも従来どおり該当する
        assertTrue(BossSoulbindGuardListener.isRawResidue(refined));
    }

    @Test
    void processedToolWithBossOnlyAndToolIdIsNotRawResidue() {
        // P2-3: 実在ファクトリ BossToolItems.createTool の形状（tool_id + boss_only=1）
        ItemStack tool = processedToolStack();
        assertTrue(BossSoulbindGuardListener.isProtected(tool));
        assertFalse(BossSoulbindGuardListener.isRawResidue(tool));
        assertTrue(BossSoulbindGuardListener.isBossLifeResult(tool));
    }

    @Test
    void shouldBlockProcessingPermitsBossLifeResultAndBlocksVanillaResult() {
        ItemStack refined = stackWithKey("fugu_bosslife:refined_id");
        ItemStack residue = stackWithKey("fugu_bosslife:residue_id");
        ItemStack toolResult = processedToolStack();
        ItemStack vanillaResult = plainStack();
        // P1-2: 精錬残滓を含む正規レシピ（結果が tool_id 付き）は許可
        assertFalse(BossSoulbindGuardListener.shouldBlockProcessing(
                toolResult, new ItemStack[] {refined, plainStack()}));
        // バニラ結果で matrix に保護アイテムがある場合は遮断
        assertTrue(BossSoulbindGuardListener.shouldBlockProcessing(
                vanillaResult, new ItemStack[] {residue}));
        assertTrue(BossSoulbindGuardListener.shouldBlockProcessing(
                null, new ItemStack[] {refined}));
        // 通常アイテムだけなら遮断しない
        assertFalse(BossSoulbindGuardListener.shouldBlockProcessing(
                vanillaResult, new ItemStack[] {plainStack()}));
        assertFalse(BossSoulbindGuardListener.shouldBlockProcessing(
                null, new ItemStack[] {plainStack()}));
        // 容器（バンドル）の中の残滓も素材側で検出して遮断
        assertTrue(BossSoulbindGuardListener.shouldBlockProcessing(
                vanillaResult, new ItemStack[] {bundleStack(List.of(refined))}));
    }

    @Test
    void crafterCraftBlocksVanillaConversionButAllowsBossLifeResult() {
        ItemStack residue = stackWithKey("fugu_bosslife:residue_id");
        ItemStack refined = stackWithKey("fugu_bosslife:refined_id");
        ItemStack vanillaResult = plainStack();
        ItemStack toolResult = processedToolStack();
        // バニラ結果で自動工作台の格子に残滓・精錬残滓がある場合は遮断（通常アイテム化の防止）
        assertTrue(BossSoulbindGuardListener.shouldBlockCrafter(
                vanillaResult, List.of(residue)));
        assertTrue(BossSoulbindGuardListener.shouldBlockCrafter(
                vanillaResult, List.of(plainStack(), refined)));
        assertTrue(BossSoulbindGuardListener.shouldBlockCrafter(null, List.of(refined)));
        // 格子が容器（バンドル）でも中の残滓を検出して遮断する
        // （DataComponent プローブ失敗時も従来検出へ倒し、例外を伝播させない）
        assertTrue(BossSoulbindGuardListener.shouldBlockCrafter(
                vanillaResult, List.of(bundleStack(List.of(residue)))));
        assertTrue(BossSoulbindGuardListener.shouldBlockCrafter(
                vanillaResult,
                List.of(stackWithThrowingData(
                        Material.BUNDLE, bundleMeta(pdcFromKeys(), List.of(residue))))));
        // 結果が fugu_bosslife 加工品（砥石・補強）の正規レシピなら許可する
        // （厳密検証と差し替えは fugu-crafting 側の HIGHEST ハンドラが担当）
        assertFalse(BossSoulbindGuardListener.shouldBlockCrafter(
                toolResult, List.of(refined, plainStack())));
        // 保護アイテムが無ければ遮断しない
        assertFalse(BossSoulbindGuardListener.shouldBlockCrafter(
                vanillaResult, List.of(plainStack())));
        assertFalse(BossSoulbindGuardListener.shouldBlockCrafter(vanillaResult, List.of()));
        assertFalse(BossSoulbindGuardListener.shouldBlockCrafter(null, List.of()));
    }

    @Test
    void nestedContainersAreProtectedRecursively() {
        ItemStack residue = stackWithKey("fugu_bosslife:residue_id");
        assertTrue(BossSoulbindGuardListener.isProtected(bundleStack(List.of(residue))));
        assertTrue(BossSoulbindGuardListener.isProtected(shulkerStack(List.of(residue))));
        // 2 段までの入れ子は検出する
        assertTrue(BossSoulbindGuardListener.isProtected(
                bundleStack(List.of(bundleStack(List.of(residue))))));
        assertTrue(BossSoulbindGuardListener.isProtected(
                shulkerStack(List.of(bundleStack(List.of(residue))))));
        // 残滓なし容器は非保護
        assertFalse(BossSoulbindGuardListener.isProtected(bundleStack(List.of(plainStack()))));
        assertFalse(BossSoulbindGuardListener.isProtected(shulkerStack(List.of(plainStack()))));
        assertFalse(BossSoulbindGuardListener.isProtected(bundleStack(List.of())));
        assertFalse(BossSoulbindGuardListener.isProtected(shulkerStack(List.of())));
    }

    @Test
    void dataComponentProbeFailureFallsBackToLegacyContainers() {
        // containerChildren は Paper DataComponent (CONTAINER / BUNDLE_CONTENTS) も読むが、
        // ヘッドレス単体テストでは DataComponentTypes を初期化できない
        // (サーバー RegistryAccess が必要で MockBukkit も無い) ため、肯定側は
        // fugu-trade / fugu-player-ux とのコード一致で担保し、ここではプローブ失敗時に
        // 例外を伝播させず従来の BundleMeta / BlockStateMeta 検出へ倒れることを固定する。
        ItemStack residue = stackWithKey("fugu_bosslife:residue_id");
        // hasData/getData が例外を投げるスタックでも、従来容器の中身は検出する
        assertTrue(BossSoulbindGuardListener.isProtected(stackWithThrowingData(
                Material.BUNDLE, bundleMeta(pdcFromKeys(), List.of(residue)))));
        assertTrue(BossSoulbindGuardListener.isProtected(stackWithThrowingData(
                Material.SHULKER_BOX, blockStateMeta(pdcFromKeys(), List.of(residue)))));
        // 残滓なし・通常アイテムでは失敗を伝播させず非保護のまま
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithThrowingData(
                Material.BUNDLE, bundleMeta(pdcFromKeys(), List.of()))));
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithThrowingData(
                Material.DIAMOND, metaWithPdc(pdcFromKeys()))));
        assertFalse(BossSoulbindGuardListener.isProtected(stackWithThrowingData(
                Material.DIAMOND, null)));
        // DataComponent の委譲を持たない従来スタックも同様に倒れる
        assertTrue(BossSoulbindGuardListener.isProtected(bundleStack(List.of(residue))));
        assertFalse(BossSoulbindGuardListener.isProtected(plainStack()));
    }

    @Test
    void containerRecursionTerminatesOnCyclesAndExcessiveDepth() {
        ItemStack residue = stackWithKey("fugu_bosslife:residue_id");
        // 自己参照バンドルでも無限ループしない
        List<ItemStack> selfChildren = new ArrayList<>();
        ItemStack cyclic = bundleStack(selfChildren);
        selfChildren.add(cyclic);
        assertFalse(BossSoulbindGuardListener.isProtected(cyclic));
        // 深さ超過（5 段の入れ子）では残滓に到達せず、ループもしない
        ItemStack deeply = residue;
        for (int i = 0; i < 5; i++) {
            deeply = bundleStack(List.of(deeply));
        }
        assertFalse(BossSoulbindGuardListener.isProtected(deeply));
    }

    @Test
    void deathOwnerAllowsOnlyMatchingPlayerToPickup() {
        UUID owner = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID other = UUID.fromString("22222222-2222-2222-2222-222222222222");
        ItemStack owned = stackWithOwnerValue(owner.toString());
        assertEquals(Optional.of(owner), BossSoulbindGuardListener.deathOwner(owned));
        // 一致のみ許可
        assertTrue(BossSoulbindGuardListener.isPickupAllowed(owned, owner));
        assertFalse(BossSoulbindGuardListener.isPickupAllowed(owned, other));
        assertFalse(BossSoulbindGuardListener.isPickupAllowed(owned, null));
        // キーなしは従来どおり全員不可
        ItemStack unowned = stackWithKey("fugu_bosslife:residue_id");
        assertTrue(BossSoulbindGuardListener.deathOwner(unowned).isEmpty());
        assertFalse(BossSoulbindGuardListener.isPickupAllowed(unowned, owner));
        // 不正 UUID 文字列・型不一致は全員不可
        ItemStack invalid = stackWithOwnerValue("not-a-uuid");
        assertTrue(BossSoulbindGuardListener.deathOwner(invalid).isEmpty());
        assertFalse(BossSoulbindGuardListener.isPickupAllowed(invalid, owner));
        assertFalse(BossSoulbindGuardListener.isPickupAllowed(stackWithOwnerValue(42), owner));
        assertFalse(BossSoulbindGuardListener.isPickupAllowed(stackWithOwnerValue("   "), owner));
        // 保護対象でなければ通常どおり拾得可
        assertTrue(BossSoulbindGuardListener.isPickupAllowed(plainStack(), owner));
        assertTrue(BossSoulbindGuardListener.deathOwner(null).isEmpty());
    }

    @Test
    void anyProtectedScansArraysAndNulls() {
        assertFalse(BossSoulbindGuardListener.anyProtected((ItemStack[]) null));
        assertFalse(BossSoulbindGuardListener.anyProtected(new ItemStack[] {null, plainStack()}));
        assertTrue(BossSoulbindGuardListener.anyProtected(
                new ItemStack[] {plainStack(), stackWithKey("fugu_bosslife:residue_id")}));
        assertFalse(BossSoulbindGuardListener.anyProtected(
                new ItemStack[] {stackWithKey("fugu_raid:raid_loot")}));
    }

    // ---------- テスト用スタック（MinionStackRulesTest と同作法の Proxy） ----------

    private static ItemStack stackWithKey(String key) {
        return stackWithEntry(key, "x");
    }

    private static ItemStack stackWithKeys(String... keys) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        for (String key : keys) {
            NamespacedKey nk = NamespacedKey.fromString(key);
            if (nk != null) {
                store.put(nk, (byte) 1);
            }
        }
        return stack(Material.IRON_INGOT, metaWithPdc(pdcContainerOf(store)));
    }

    /** 残滓（residue_id 付き）に任意値の death_owner を付けたスタック。 */
    private static ItemStack stackWithOwnerValue(Object value) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(NamespacedKey.fromString("fugu_bosslife:residue_id"), "nikillum_blade_residue");
        store.put(NamespacedKey.fromString("fugu_bosslife:death_owner"), value);
        return stack(Material.IRON_INGOT, metaWithPdc(pdcContainerOf(store)));
    }

    private static ItemStack stackWithEntry(String key, Object value) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        NamespacedKey nk = NamespacedKey.fromString(key);
        if (nk != null) {
            store.put(nk, value);
        }
        return stack(Material.IRON_INGOT, metaWithPdc(pdcContainerOf(store)));
    }

    private static ItemStack plainStack() {
        return stack(Material.DIAMOND, null);
    }

    private static ItemStack airStackWithPdc() {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(NamespacedKey.fromString("fugu_bosslife:residue_id"), "x");
        return stack(Material.AIR, metaWithPdc(pdcContainerOf(store)));
    }

    private static ItemStack stack(Material material, ItemMeta meta) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }

    private static ItemMeta metaWithPdc(PersistentDataContainer pdc) {
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    /** BossToolItems.createTool の実形状（tool_id + boss_only）。 */
    private static ItemStack processedToolStack() {
        return stackWithKeys("fugu_bosslife:tool_id", "fugu_bosslife:boss_only");
    }

    private static PersistentDataContainer pdcFromKeys(String... keys) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        for (String key : keys) {
            NamespacedKey nk = NamespacedKey.fromString(key);
            if (nk != null) {
                store.put(nk, (byte) 1);
            }
        }
        return pdcContainerOf(store);
    }

    private static ItemStack bundleStack(List<ItemStack> children, String... ownKeys) {
        return stack(Material.BUNDLE, bundleMeta(pdcFromKeys(ownKeys), children));
    }

    private static ItemStack shulkerStack(List<ItemStack> children, String... ownKeys) {
        return stack(Material.SHULKER_BOX, blockStateMeta(pdcFromKeys(ownKeys), children));
    }

    /** {@code hasData}/{@code getData} が常に例外になるスタック（DataComponent プローブ失敗の模擬）。 */
    private static ItemStack stackWithThrowingData(Material material, ItemMeta meta) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public boolean hasData(DataComponentType componentType) {
                throw new RuntimeException("no craft delegate in test double");
            }

            @Override
            public <T> T getData(DataComponentType.Valued<T> componentType) {
                throw new RuntimeException("no craft delegate in test double");
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }

    private static ItemMeta bundleMeta(PersistentDataContainer pdc, List<ItemStack> children) {
        return (ItemMeta)
                Proxy.newProxyInstance(
                        BundleMeta.class.getClassLoader(),
                        new Class<?>[] {BundleMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "getItems" -> children;
                                    case "hasItems" -> children != null && !children.isEmpty();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    private static ItemMeta blockStateMeta(PersistentDataContainer pdc, List<ItemStack> children) {
        BlockState state = containerState(children);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        BlockStateMeta.class.getClassLoader(),
                        new Class<?>[] {BlockStateMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "hasBlockState" -> true;
                                    case "getBlockState" -> state;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    private static BlockState containerState(List<ItemStack> children) {
        Inventory inventory = inventoryOf(children);
        return (BlockState)
                Proxy.newProxyInstance(
                        Container.class.getClassLoader(),
                        new Class<?>[] {Container.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getInventory" -> inventory;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    private static Inventory inventoryOf(List<ItemStack> children) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getContents" ->
                                            children == null
                                                    ? new ItemStack[0]
                                                    : children.toArray(new ItemStack[0]);
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    private static PersistentDataContainer pdcContainerOf(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException(
                                            "Type mismatch for " + args[0]);
                                }
                                return val;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            throw new UnsupportedOperationException(name);
                        });
    }
}
