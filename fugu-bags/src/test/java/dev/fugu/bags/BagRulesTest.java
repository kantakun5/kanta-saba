package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BagRarityTest {
    @Test
    void d036Table() {
        assertEquals(9, BagRarity.COMMON.slots());
        assertEquals(512L, BagRarity.COMMON.maxStack());
        assertEquals(18, BagRarity.UNCOMMON.slots());
        assertEquals(2_048L, BagRarity.UNCOMMON.maxStack());
        assertEquals(27, BagRarity.RARE.slots());
        assertEquals(8_192L, BagRarity.RARE.maxStack());
        assertEquals(36, BagRarity.EPIC.slots());
        assertEquals(32_768L, BagRarity.EPIC.maxStack());
        assertEquals(54, BagRarity.LEGENDARY.slots());
        assertEquals(131_072L, BagRarity.LEGENDARY.maxStack());
    }

    @Test
    void parseIgnoresCase() {
        assertEquals(BagRarity.LEGENDARY, BagRarity.parse("legendary").orElseThrow());
        assertTrue(BagRarity.parse("nope").isEmpty());
    }
}

class BagMathTest {
    @Test
    void acceptStopsAtMax() {
        assertEquals(10L, BagMath.accept(502L, 64L, 512L));
        assertEquals(0L, BagMath.accept(512L, 8L, 512L));
        assertEquals(64L, BagMath.accept(0L, 64L, 512L));
    }

    @Test
    void vanillaCapIs99() {
        assertEquals(64, BagMath.vanillaStackSize(64));
        assertEquals(99, BagMath.vanillaStackSize(128));
        assertEquals(1, BagMath.vanillaStackSize(0));
    }

    @Test
    void mulSaturates() {
        assertEquals(131_072L * 100L, BagMath.mul(100L, 131_072L));
        assertEquals(Long.MAX_VALUE, BagMath.mul(Long.MAX_VALUE, 3L));
    }

    @Test
    void formatUsesCommas() {
        assertEquals("131,072", BagMath.formatCount(131_072L));
    }
}

class BagLockTest {
    @Test
    void escrowBlocksEveryone() {
        java.util.UUID owner = java.util.UUID.randomUUID();
        BagInstance bag = new BagInstance(java.util.UUID.randomUUID(), BagRarity.LEGENDARY);
        assertTrue(bag.canOpen(owner));
        bag.lockEscrow();
        assertFalse(bag.canOpen(owner));
        bag.unlockEscrow();
        assertTrue(bag.canOpen(owner));
    }

    @Test
    void matchingOnlyNeedsExistingType() {
        BagInstance bag = new BagInstance(java.util.UUID.randomUUID(), BagRarity.RARE);
        assertEquals(0, bag.usedSlots());
        assertTrue(bag.previewLines(6).isEmpty());
        assertFalse(bag.alreadyStores(null));
    }

    @Test
    void openLockIsPerPlayer() {
        java.util.UUID a = java.util.UUID.randomUUID();
        java.util.UUID b = java.util.UUID.randomUUID();
        BagInstance bag = new BagInstance(java.util.UUID.randomUUID(), BagRarity.COMMON);
        assertTrue(bag.tryLockOpen(a));
        assertTrue(bag.canOpen(a));
        assertFalse(bag.canOpen(b));
        bag.unlockOpen(a);
        assertTrue(bag.canOpen(b));
    }
}

class NestedContainersTest {
    @Test
    void shulkerAndBundleAreContainers() {
        assertTrue(NestedContainers.isContainerMaterialName("SHULKER_BOX"));
        assertTrue(NestedContainers.isContainerMaterialName("RED_SHULKER_BOX"));
        assertTrue(NestedContainers.isContainerMaterialName("BUNDLE"));
        assertTrue(NestedContainers.isContainerMaterialName("WHITE_BUNDLE"));
        assertTrue(NestedContainers.isContainerMaterialName("CHEST"));
        assertTrue(NestedContainers.isContainerMaterialName("ENDER_CHEST"));
        assertFalse(NestedContainers.isContainerMaterialName("DIAMOND"));
        assertFalse(NestedContainers.isContainerMaterialName("STONE"));
    }
}
