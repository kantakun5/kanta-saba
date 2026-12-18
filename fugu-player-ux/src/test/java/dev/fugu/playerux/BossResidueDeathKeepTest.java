package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

/**
 * B-251 Lane C2: boss residue ({@code fugu_bosslife:*}) must be excluded from death escrow —
 * never escrowed (no buyback), never ground-dropped, never vanished — while normal items keep
 * the exact pre-existing escrow behaviour. Follows {@code UxHardeningTest}/{@code
 * DeathKeepPricingTest} precedent: PDC classification is driven through a proxy {@code
 * PersistentDataContainerView} and the production generic filter core with fake stacks.
 */
class BossResidueDeathKeepTest {

    @Test
    void pdcNamespaceConstantIsFixed() {
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
    }

    @Test
    void bossResidueNamespaceMatchesAnyKeyInNamespace() {
        assertTrue(
                DeathKeepListener.hasBossResidueNamespace(
                        pdcView(Map.of(key("fugu_bosslife:residue_id"), "nikillum_blade_residue"))));
        // Refined residue lives under the same namespace (refined_id) and must be kept too.
        assertTrue(
                DeathKeepListener.hasBossResidueNamespace(
                        pdcView(Map.of(key("fugu_bosslife:refined_id"), "nikillum_refined"))));
        // Namespace-wide check: even a future/unknown key in the namespace counts.
        assertTrue(
                DeathKeepListener.hasBossResidueNamespace(
                        pdcView(Map.of(key("fugu_bosslife:future_processed_id"), "boss_dish"))));
        // Mixed PDC: one bosslife key among others still matches.
        Map<NamespacedKey, Object> mixed = new LinkedHashMap<>();
        mixed.put(key("fugu:enchant_true_sharpness"), 5);
        mixed.put(key("fugu_bosslife:boss_only"), (byte) 1);
        assertTrue(DeathKeepListener.hasBossResidueNamespace(pdcView(mixed)));
    }

    @Test
    void otherNamespacesAndEmptyPdcAreNotBossResidue() {
        assertFalse(
                DeathKeepListener.hasBossResidueNamespace(
                        pdcView(Map.of(key("fugu_bosslife_other:residue_id"), "x"))));
        assertFalse(
                DeathKeepListener.hasBossResidueNamespace(
                        pdcView(Map.of(key("fugu:residue_id"), "nikillum_blade_residue"))));
        assertFalse(
                DeathKeepListener.hasBossResidueNamespace(
                        pdcView(Map.of(key("minecraft:residue_id"), "x"))));
        assertFalse(DeathKeepListener.hasBossResidueNamespace(pdcView(Map.of())));
        assertFalse(DeathKeepListener.hasBossResidueNamespace(null));
        // Null/air stacks are never residue (null short-circuits before any Bukkit access).
        assertFalse(DeathKeepListener.isBossResidue(null));
    }

    private record FakeDrop(String id, boolean empty, boolean vanishing, boolean residue) {}

    private static FakeDrop clone(FakeDrop item) {
        return new FakeDrop(item.id(), item.empty(), item.vanishing(), item.residue());
    }

    @Test
    void residueIsKeptNotEscrowedNotDroppedWhileNormalItemsAreEscrowed() {
        FakeDrop emptySlot = new FakeDrop("air", true, false, false);
        FakeDrop normalSword = new FakeDrop("diamond_sword", false, false, false);
        FakeDrop residue = new FakeDrop("nikillum_blade_residue", false, false, true);
        FakeDrop vanishingBook = new FakeDrop("enchanted_book_vanishing", false, true, false);
        FakeDrop residueWithCurse = new FakeDrop("cursed_residue", false, true, true);
        FakeDrop plainDiamond = new FakeDrop("diamond", false, false, false);

        ArrayList<FakeDrop> drops = new ArrayList<>();
        drops.add(null);
        drops.add(emptySlot);
        drops.add(normalSword);
        drops.add(residue);
        drops.add(vanishingBook);
        drops.add(residueWithCurse);
        drops.add(plainDiamond);

        ArrayList<FakeDrop> captured = new ArrayList<>();
        ArrayList<FakeDrop> kept = new ArrayList<>();
        DeathKeepListener.filterDeathDrops(
                drops,
                captured,
                kept,
                FakeDrop::empty,
                FakeDrop::vanishing,
                FakeDrop::residue,
                BossResidueDeathKeepTest::clone);

        // Normal items: escrowed exactly as before.
        assertEquals(List.of(normalSword, plainDiamond), captured);
        // Residue (even cursed): kept for respawn return, never escrowed.
        assertEquals(List.of(residue, residueWithCurse), kept);
        assertFalse(captured.contains(residue));
        // Nothing but the untouched null/empty slots remains on the ground:
        // residue is not dropped, vanishing is discarded, escrowed items are removed.
        assertEquals(2, drops.size());
        assertFalse(drops.contains(residue));
        assertFalse(drops.contains(normalSword));
        assertFalse(drops.contains(vanishingBook));
    }

    @Test
    void legacyFiveArgFilterStillEscrowsNormalItemsAndDiscardsVanishing() {
        FakeDrop normalSword = new FakeDrop("diamond_sword", false, false, false);
        FakeDrop vanishingBook = new FakeDrop("enchanted_book_vanishing", false, true, false);

        ArrayList<FakeDrop> drops = new ArrayList<>(List.of(normalSword, vanishingBook));
        ArrayList<FakeDrop> captured = new ArrayList<>();
        DeathKeepListener.filterDeathDrops(
                drops, captured, FakeDrop::empty, FakeDrop::vanishing, BossResidueDeathKeepTest::clone);

        assertEquals(List.of(normalSword), captured);
        assertTrue(drops.isEmpty());
    }

    @Test
    void extractBossResiduePullsOnlyResidueAndLeavesOtherDropsUntouched() {
        FakeDrop emptySlot = new FakeDrop("air", true, false, false);
        FakeDrop normalBag = new FakeDrop("fugu_bag", false, false, false);
        FakeDrop residue = new FakeDrop("warden_iron_residue", false, false, true);
        FakeDrop vanishingBook = new FakeDrop("enchanted_book_vanishing", false, true, false);

        ArrayList<FakeDrop> drops = new ArrayList<>();
        drops.add(emptySlot);
        drops.add(normalBag);
        drops.add(residue);
        drops.add(vanishingBook);

        ArrayList<FakeDrop> kept = new ArrayList<>();
        DeathKeepListener.extractBossResidue(
                drops, kept, FakeDrop::empty, FakeDrop::residue, BossResidueDeathKeepTest::clone);

        assertEquals(List.of(residue), kept);
        // Death-keep disabled path: everything else (bag, vanishing book) stays in vanilla drops.
        assertEquals(List.of(emptySlot, normalBag, vanishingBook), drops);
    }

    // --- B-251 P11: containers holding residue in direct contents are kept whole ---

    private record FakeContainerDrop(
            String id, boolean empty, boolean residueTop, List<FakeContainerDrop> children) {}

    private static boolean fakeContainsResidue(FakeContainerDrop item) {
        return item.residueTop()
                || DeathKeepListener.containsBossResidueInDirectChildren(
                        item, FakeContainerDrop::empty, FakeContainerDrop::residueTop,
                        FakeContainerDrop::children);
    }

    private static FakeContainerDrop fakeClone(FakeContainerDrop item) {
        return new FakeContainerDrop(
                item.id(), item.empty(), item.residueTop(), item.children());
    }

    @Test
    void containerWithResidueDirectChildIsKeptWholeNotEscrowed() {
        FakeContainerDrop residue =
                new FakeContainerDrop("nikillum_blade_residue", false, true, List.of());
        FakeContainerDrop shulkerWithResidue =
                new FakeContainerDrop("shulker_box", false, false, List.of(residue));
        FakeContainerDrop plainShulker =
                new FakeContainerDrop(
                        "shulker_box_plain", false, false,
                        List.of(new FakeContainerDrop("diamond", false, false, List.of())));
        FakeContainerDrop normalSword = new FakeContainerDrop("diamond_sword", false, false, List.of());

        assertTrue(fakeContainsResidue(shulkerWithResidue));
        assertFalse(fakeContainsResidue(plainShulker));

        ArrayList<FakeContainerDrop> drops =
                new ArrayList<>(List.of(shulkerWithResidue, plainShulker, normalSword));
        ArrayList<FakeContainerDrop> captured = new ArrayList<>();
        ArrayList<FakeContainerDrop> kept = new ArrayList<>();
        DeathKeepListener.filterDeathDrops(
                drops, captured, kept, FakeContainerDrop::empty, item -> false,
                BossResidueDeathKeepTest::fakeContainsResidue, BossResidueDeathKeepTest::fakeClone);

        assertEquals(List.of(shulkerWithResidue), kept, "residue container kept whole");
        assertEquals(
                List.of(plainShulker, normalSword),
                captured,
                "residue-free container escrowed exactly as before");
        assertTrue(drops.isEmpty(), "nothing ground-dropped");
    }

    @Test
    void residueNestedTwoLevelsDeepIsNotDetectedDepthOneLimit() {
        FakeContainerDrop residue =
                new FakeContainerDrop("warden_iron_residue", false, true, List.of());
        FakeContainerDrop innerShulker =
                new FakeContainerDrop("inner_shulker_box", false, false, List.of(residue));
        FakeContainerDrop outerShulker =
                new FakeContainerDrop("outer_shulker_box", false, false, List.of(innerShulker));

        // Documented depth-1 limit (P11): grandchildren are not inspected.
        assertFalse(fakeContainsResidue(outerShulker));
        assertTrue(fakeContainsResidue(innerShulker));

        ArrayList<FakeContainerDrop> drops = new ArrayList<>(List.of(outerShulker));
        ArrayList<FakeContainerDrop> captured = new ArrayList<>();
        ArrayList<FakeContainerDrop> kept = new ArrayList<>();
        DeathKeepListener.filterDeathDrops(
                drops, captured, kept, FakeContainerDrop::empty, item -> false,
                BossResidueDeathKeepTest::fakeContainsResidue, BossResidueDeathKeepTest::fakeClone);
        assertEquals(List.of(outerShulker), captured, "nested-too-deep container follows normal escrow");
        assertTrue(kept.isEmpty());
    }

    @Test
    void distributeCollectsLeftoversForRestashWhenInventoryFull() {
        FakeDrop fits = new FakeDrop("fits", false, false, true);
        FakeDrop full = new FakeDrop("full", false, false, true);
        FakeDrop partial = new FakeDrop("partial", false, false, true);
        FakeDrop partialRest = new FakeDrop("partial_rest", false, false, true);

        DeathKeepListener.Distribution<FakeDrop> result =
                DeathKeepListener.distribute(
                        List.of(fits, full, partial, new FakeDrop("air", true, false, true)),
                        FakeDrop::empty,
                        stack ->
                                switch (stack.id()) {
                                    case "fits" -> Map.of();
                                    case "partial" -> Map.of(0, partialRest);
                                    default -> Map.of(0, stack);
                                });

        assertEquals(List.of(fits), result.accepted());
        assertEquals(List.of(full, partialRest), result.leftover());
    }

    // --- B-251 C2→C1 contract: ground fallback stacks carry fugu_bosslife:death_owner ---

    @Test
    void deathOwnerKeyMatchesContract() {
        assertEquals("fugu_bosslife", DeathKeepListener.DEATH_OWNER_KEY.getNamespace());
        assertEquals("death_owner", DeathKeepListener.DEATH_OWNER_KEY.getKey());
        assertEquals("fugu_bosslife:death_owner", DeathKeepListener.DEATH_OWNER_KEY.toString());
    }

    private record FakeOwned(String id, boolean hasMeta, Map<NamespacedKey, Object> pdc) {}

    private static FakeOwned fakeOwnedClone(FakeOwned stack) {
        return new FakeOwned(stack.id(), stack.hasMeta(), new LinkedHashMap<>(stack.pdc()));
    }

    private static void fakeApplyDeathOwner(FakeOwned stack, java.util.UUID ownerId) {
        stack.pdc().put(DeathKeepListener.DEATH_OWNER_KEY, ownerId.toString());
    }

    @Test
    void fallbackCopyGainsDeathOwnerAndPreservesExistingPdc() {
        java.util.UUID owner = java.util.UUID.randomUUID();
        Map<NamespacedKey, Object> originalPdc = new LinkedHashMap<>();
        originalPdc.put(key("fugu_bosslife:residue_id"), "nikillum_blade_residue");
        originalPdc.put(key("fugu_bosslife:residue_boss"), "nikillum");
        originalPdc.put(key("fugu_bosslife:boss_only"), (byte) 1);
        FakeOwned stack = new FakeOwned("nikillum_blade_residue", true, originalPdc);

        FakeOwned tagged =
                DeathKeepListener.withDeathOwnerCopy(
                        stack, owner, BossResidueDeathKeepTest::fakeOwnedClone,
                        FakeOwned::hasMeta, BossResidueDeathKeepTest::fakeApplyDeathOwner);

        assertFalse(tagged == stack, "tagging must happen on a copy");
        assertEquals(owner.toString(), tagged.pdc().get(DeathKeepListener.DEATH_OWNER_KEY));
        // Existing residue PDC rides along untouched in the copy.
        assertEquals("nikillum_blade_residue", tagged.pdc().get(key("fugu_bosslife:residue_id")));
        assertEquals("nikillum", tagged.pdc().get(key("fugu_bosslife:residue_boss")));
        assertEquals((byte) 1, tagged.pdc().get(key("fugu_bosslife:boss_only")));
        assertTrue(DeathKeepListener.hasBossResidueNamespace(pdcView(tagged.pdc())));
        // Original stack/map untouched (no death_owner leaked into it).
        assertFalse(originalPdc.containsKey(DeathKeepListener.DEATH_OWNER_KEY));
    }

    @Test
    void untaggableStackIsReturnedUnchanged() {
        java.util.UUID owner = java.util.UUID.randomUUID();
        FakeOwned noMeta = new FakeOwned("raw", false, new LinkedHashMap<>());
        // Same instance back when meta is missing / owner null / setter blows up.
        org.junit.jupiter.api.Assertions.assertSame(
                noMeta,
                DeathKeepListener.withDeathOwnerCopy(
                        noMeta, owner, BossResidueDeathKeepTest::fakeOwnedClone,
                        FakeOwned::hasMeta, BossResidueDeathKeepTest::fakeApplyDeathOwner));
        FakeOwned withMeta = new FakeOwned("raw", true, new LinkedHashMap<>());
        org.junit.jupiter.api.Assertions.assertSame(
                withMeta,
                DeathKeepListener.withDeathOwnerCopy(
                        withMeta, null, BossResidueDeathKeepTest::fakeOwnedClone,
                        FakeOwned::hasMeta, BossResidueDeathKeepTest::fakeApplyDeathOwner));
        org.junit.jupiter.api.Assertions.assertSame(
                withMeta,
                DeathKeepListener.withDeathOwnerCopy(
                        withMeta, owner, BossResidueDeathKeepTest::fakeOwnedClone,
                        FakeOwned::hasMeta,
                        (stack, id) -> {
                            throw new IllegalStateException("boom");
                        }));
        org.junit.jupiter.api.Assertions.assertNull(
                DeathKeepListener.withDeathOwnerCopy(
                        null, owner, BossResidueDeathKeepTest::fakeOwnedClone,
                        FakeOwned::hasMeta, BossResidueDeathKeepTest::fakeApplyDeathOwner));
    }

    @Test
    void withDeathOwnerAllEarlyReturnsDoNotTouchBukkit() {
        java.util.UUID owner = java.util.UUID.randomUUID();
        org.junit.jupiter.api.Assertions.assertNull(DeathKeepListener.withDeathOwnerAll(null, owner));
        java.util.List<org.bukkit.inventory.ItemStack> empty = new java.util.ArrayList<>();
        org.junit.jupiter.api.Assertions.assertSame(empty, DeathKeepListener.withDeathOwnerAll(empty, owner));
        java.util.List<org.bukkit.inventory.ItemStack> one = new java.util.ArrayList<>();
        one.add(null);
        org.junit.jupiter.api.Assertions.assertSame(one, DeathKeepListener.withDeathOwnerAll(one, null));
    }

    private static NamespacedKey key(String namespaced) {
        return NamespacedKey.fromString(namespaced);
    }

    private static PersistentDataContainerView pdcView(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                return store.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
