package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.core.api.BagCurseSpi;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-271 §8.2: death/vanishing handling must consume {@link BagCurseSpi} results. A bag whose
 * ledger deletion (or strip) is not CONFIRMED is retained physically; non-bag vanishing and
 * boss-residue handling continue unchanged. Offline tests cannot drive {@code ItemStack} Bukkit
 * calls ({@code Material#isAir()} needs a registry), so — following the B-251 precedent — the
 * production generic wipe/strip cores are driven with fake drops, and the SPI result helpers
 * are driven with legacy-contract fakes (only the original boolean/int methods overridden, so
 * the new {@code BagCurseSpi} defaults are exercised exactly as the real {@code BagService}
 * inherits them).
 */
final class B271VanishingBagPreservationTest {

    private static BagCurseSpi legacySpi(boolean deleteOk, int stripCleared, boolean hasVanishing) {
        return new BagCurseSpi() {
            @Override
            public int maxVanishingLevelInBag(UUID bagId) {
                return hasVanishing ? 1 : 0;
            }

            @Override
            public boolean bagHasVanishingContents(UUID bagId) {
                return hasVanishing;
            }

            @Override
            public int stripVanishingItemsInBag(UUID bagId) {
                return stripCleared;
            }

            @Override
            public boolean deleteBagInstance(UUID bagId) {
                return deleteOk;
            }
        };
    }

    @Test
    void legacyTypedDefaultsNeverConfirmOnFalseOrZero() {
        // Delete: true is the confirmed-only legacy contract; false is ambiguous
        // (blocked/absent/unknown) and must never read as success.
        assertEquals(
                BagCurseSpi.CurseOpResult.CONFIRMED,
                legacySpi(true, 0, false).tryDeleteBagInstance(UUID.randomUUID()));
        assertEquals(
                BagCurseSpi.CurseOpResult.UNKNOWN,
                legacySpi(false, 0, false).tryDeleteBagInstance(UUID.randomUUID()));

        // Strip: a positive count confirms; zero alone never does. Zero with vanishing
        // contents present is UNKNOWN (held); zero with nothing to strip is NOT_APPLIED.
        assertEquals(
                BagCurseSpi.CurseOpResult.CONFIRMED,
                legacySpi(false, 2, true).tryStripVanishingItemsInBag(UUID.randomUUID()));
        assertEquals(
                BagCurseSpi.CurseOpResult.UNKNOWN,
                legacySpi(false, 0, true).tryStripVanishingItemsInBag(UUID.randomUUID()));
        assertEquals(
                BagCurseSpi.CurseOpResult.NOT_APPLIED,
                legacySpi(false, 0, false).tryStripVanishingItemsInBag(UUID.randomUUID()));
    }

    @Test
    void deleteWipedBagsReturnsUnconfirmedIdsForRetention() {
        UUID confirmedBag = UUID.randomUUID();
        UUID blockedBag = UUID.randomUUID();
        BagCurseSpi spi =
                new BagCurseSpi() {
                    @Override
                    public int maxVanishingLevelInBag(UUID bagId) {
                        return 0;
                    }

                    @Override
                    public boolean bagHasVanishingContents(UUID bagId) {
                        return false;
                    }

                    @Override
                    public int stripVanishingItemsInBag(UUID bagId) {
                        return 0;
                    }

                    @Override
                    public boolean deleteBagInstance(UUID bagId) {
                        return confirmedBag.equals(bagId);
                    }
                };

        assertEquals(
                Set.of(blockedBag),
                VanishingCurseListener.deleteWipedBags(
                        List.of(confirmedBag, blockedBag, confirmedBag), spi));
        // Unconnected SPI: every bag is unconfirmed and must be retained, none wiped.
        assertEquals(
                Set.of(confirmedBag, blockedBag),
                VanishingCurseListener.deleteWipedBags(List.of(confirmedBag, blockedBag), null));
        assertTrue(VanishingCurseListener.deleteWipedBags(null, spi).isEmpty());
    }

    @Test
    void reconcileReturnsUnconfirmedVanishedAndStrippedBags() {
        UUID vanishedBlocked = UUID.randomUUID();
        UUID vanishedConfirmed = UUID.randomUUID();
        UUID survivingStripped = UUID.randomUUID();
        UUID survivingZeroHeld = UUID.randomUUID();
        BagCurseSpi spi =
                new BagCurseSpi() {
                    @Override
                    public int maxVanishingLevelInBag(UUID bagId) {
                        return 0;
                    }

                    @Override
                    public boolean bagHasVanishingContents(UUID bagId) {
                        return survivingZeroHeld.equals(bagId);
                    }

                    @Override
                    public int stripVanishingItemsInBag(UUID bagId) {
                        // Surviving bag with contents present but zero cleared = not confirmed.
                        return survivingStripped.equals(bagId) ? 1 : 0;
                    }

                    @Override
                    public boolean deleteBagInstance(UUID bagId) {
                        return vanishedConfirmed.equals(bagId);
                    }
                };

        Set<UUID> unconfirmed =
                VanishingCurseListener.reconcileBagsNoWipe(
                        List.of(vanishedBlocked, vanishedConfirmed),
                        List.of(survivingStripped, survivingZeroHeld, vanishedConfirmed),
                        spi);
        // Blocked vanished bag and zero-cleared surviving bag are held; confirmed ones are not.
        // (vanishedConfirmed also appears as surviving: vanished precedence is unchanged.)
        assertEquals(Set.of(vanishedBlocked, survivingZeroHeld), unconfirmed);
    }

    @Test
    void throwingSpiIsUnconfirmedNotSuccess() {
        BagCurseSpi spi =
                new BagCurseSpi() {
                    @Override
                    public int maxVanishingLevelInBag(UUID bagId) {
                        throw new IllegalStateException("boom");
                    }

                    @Override
                    public boolean bagHasVanishingContents(UUID bagId) {
                        throw new IllegalStateException("boom");
                    }

                    @Override
                    public int stripVanishingItemsInBag(UUID bagId) {
                        throw new IllegalStateException("boom");
                    }

                    @Override
                    public boolean deleteBagInstance(UUID bagId) {
                        throw new IllegalStateException("boom");
                    }
                };
        UUID bag = UUID.randomUUID();
        assertEquals(
                BagCurseSpi.CurseOpResult.UNKNOWN,
                VanishingCurseListener.tryDeleteBag(bag, spi));
        assertEquals(
                BagCurseSpi.CurseOpResult.UNKNOWN,
                VanishingCurseListener.tryStripBag(bag, spi));
        assertEquals(
                BagCurseSpi.CurseOpResult.UNSUPPORTED,
                VanishingCurseListener.tryDeleteBag(bag, null));
        assertFalse(VanishingCurseListener.reconcileBagsNoWipe(List.of(bag), List.of(), spi).isEmpty());
    }

    private record FakeDrop(String id, boolean vanishing, boolean residue, boolean retainedBag) {}

    @Test
    void wipeKeepsRetainedBagsAndResidueButWipesEverythingElse() {
        FakeDrop plain = new FakeDrop("diamond", false, false, false);
        FakeDrop cursedResidue = new FakeDrop("cursed_residue", true, true, false);
        FakeDrop retainedBag = new FakeDrop("retained_bag", true, false, true);
        FakeDrop cursedNormal = new FakeDrop("cursed_sword", true, false, false);

        List<FakeDrop> drops =
                new ArrayList<>(List.of(plain, cursedResidue, retainedBag, cursedNormal));
        VanishingCurseListener.wipePreservingResidueAndBags(
                drops, FakeDrop::residue, FakeDrop::retainedBag);
        // B-271 expectation change vs the old wipe-all (which cleared every non-residue
        // entry): an unconfirmed bag survives the wipe, residue behaviour is unchanged.
        assertEquals(List.of(cursedResidue, retainedBag), drops);

        List<FakeDrop> kept = new ArrayList<>(List.of(plain, retainedBag));
        VanishingCurseListener.wipePreservingResidueAndBags(
                kept, FakeDrop::residue, FakeDrop::retainedBag);
        assertEquals(List.of(retainedBag), kept);

        VanishingCurseListener.wipePreservingResidueAndBags(
                null, FakeDrop::residue, FakeDrop::retainedBag);
    }

    @Test
    void stripKeepsRetainedBagsWhileNonBagVanishingStillStrips() {
        FakeDrop cursedRetainedBag = new FakeDrop("retained_bag", true, false, true);
        FakeDrop cursedNormal = new FakeDrop("cursed_sword", true, false, false);
        FakeDrop cursedResidue = new FakeDrop("cursed_residue", true, true, false);
        FakeDrop plain = new FakeDrop("diamond", false, false, false);

        List<FakeDrop> items =
                new ArrayList<>(
                        List.of(cursedRetainedBag, cursedNormal, cursedResidue, plain));
        List<FakeDrop> stripped = new ArrayList<>();
        List<FakeDrop> survivors = new ArrayList<>();
        // Mirrors the production stripItemList predicate composition: vanish, unless the
        // stack contains a retained (unconfirmed) bag.
        VanishingCurseListener.stripVanishingFromList(
                items,
                item ->
                        VanishingCurseListener.shouldVanish(
                                        item, FakeDrop::vanishing, FakeDrop::residue)
                                && !item.retainedBag(),
                stripped::add,
                survivors::add);

        assertEquals(List.of(cursedRetainedBag, cursedResidue, plain), items);
        assertEquals(List.of(cursedNormal), stripped);
        assertEquals(List.of(cursedRetainedBag, cursedResidue, plain), survivors);
    }

    private record FakeChild(String id, boolean vanishing, boolean residue, boolean containsRetained) {}

    @Test
    void wipeInsideContainerKeepsOnlyRetainedBagAndResidue() {
        // B-271追加 (P2): inside a container holding an unconfirmed bag, the wipe decision
        // keeps the retained bag shell (and residue) and wipes every other child — the
        // container is decomposed, not preserved wholesale. The production
        // decomposeWipeContainer loops apply exactly this predicate per child.
        FakeChild retainedBag = new FakeChild("retained_bag", true, false, true);
        FakeChild nestedContainer = new FakeChild("nested_container", false, false, true);
        FakeChild residue = new FakeChild("residue", true, true, false);
        FakeChild cursedNormal = new FakeChild("cursed_sword", true, false, false);
        FakeChild plain = new FakeChild("diamond", false, false, false);

        assertFalse(
                VanishingCurseListener.shouldWipeContainerChild(
                        retainedBag, FakeChild::containsRetained, FakeChild::residue),
                "the retained bag shell itself must survive");
        assertFalse(
                VanishingCurseListener.shouldWipeContainerChild(
                        nestedContainer, FakeChild::containsRetained, FakeChild::residue),
                "a nested container holding the retained bag is decomposed, not wiped whole");
        assertFalse(
                VanishingCurseListener.shouldWipeContainerChild(
                        residue, FakeChild::containsRetained, FakeChild::residue),
                "boss residue keeps its exemption inside containers too");
        assertTrue(
                VanishingCurseListener.shouldWipeContainerChild(
                        cursedNormal, FakeChild::containsRetained, FakeChild::residue));
        assertTrue(
                VanishingCurseListener.shouldWipeContainerChild(
                        plain, FakeChild::containsRetained, FakeChild::residue),
                "in wipe mode every non-retained, non-residue child is a wipe target");
        assertFalse(
                VanishingCurseListener.shouldWipeContainerChild(
                        null, FakeChild::containsRetained, FakeChild::residue));

        // Bundle-style kept list built with the production predicate: only the retained bag
        // (and residue) remain inside the container; siblings are gone.
        List<FakeChild> bundleKept = new ArrayList<>();
        for (FakeChild child : List.of(cursedNormal, retainedBag, plain, residue, nestedContainer)) {
            if (!VanishingCurseListener.shouldWipeContainerChild(
                    child, FakeChild::containsRetained, FakeChild::residue)) {
                bundleKept.add(child);
            }
        }
        assertEquals(List.of(retainedBag, residue, nestedContainer), bundleKept);
    }

    @Test
    void decomposeWipeContainerIsANoOpWithoutRetainedBags() {
        // Safety side: with nothing retained (or no stack) decomposition must not touch the
        // stack at all — the caller then wipes it whole exactly as before.
        assertFalse(VanishingCurseListener.decomposeWipeContainer(null, Set.of(UUID.randomUUID())));
        assertFalse(VanishingCurseListener.decomposeWipeContainer(null, null));
        assertFalse(VanishingCurseListener.isRetainedBagShell(null, Set.of(UUID.randomUUID())));
        assertFalse(VanishingCurseListener.isRetainedBagShell(null, null));
    }
}
