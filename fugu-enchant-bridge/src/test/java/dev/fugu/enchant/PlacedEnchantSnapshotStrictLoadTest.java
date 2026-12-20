package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * Strict staging-parse tests for {@code placed-enchant-snapshots.yml} (B-243a R3). Item
 * deserialization is faked through {@link PlacedEnchantSnapshotListener.SnapshotItem} because
 * live ItemStack construction requires a Paper registry unavailable in offline unit tests.
 */
final class PlacedEnchantSnapshotStrictLoadTest {
    private static final String KEY = "123e4567-e89b-12d3-a456-426614174000:1:2:3";

    private static final class FakeItem implements PlacedEnchantSnapshotListener.SnapshotItem {
        private int amount;
        private final boolean air;
        private byte[] bytes;

        FakeItem(int amount, boolean air, byte[] bytes) {
            this.amount = amount;
            this.air = air;
            this.bytes = bytes;
        }

        @Override
        public boolean isAirItem() {
            return air;
        }

        @Override
        public int amount() {
            return amount;
        }

        @Override
        public void setAmountOne() {
            amount = 1;
            bytes = new byte[] {1};
        }

        @Override
        public byte[] toBytes() {
            return bytes.clone();
        }
    }

    private static String row(String key, byte[] payload) {
        return key + ": " + Base64.getEncoder().encodeToString(payload) + "\n";
    }

    @Test
    void canonicalEmptyFormLoadsAsEmptyStore() {
        PlacedEnchantSnapshotListener.ParsedStore parsed =
                PlacedEnchantSnapshotListener.parseStrictContent("{}\n", bytes -> new FakeItem(1, false, bytes));
        assertTrue(parsed.entries().isEmpty());
        assertFalse(parsed.normalized());
    }

    @Test
    void validRowLoads() {
        byte[] payload = {9, 8, 7};
        PlacedEnchantSnapshotListener.ParsedStore parsed =
                PlacedEnchantSnapshotListener.parseStrictContent(
                        row(KEY, payload), bytes -> new FakeItem(1, false, bytes));
        assertEquals(1, parsed.entries().size());
        assertArrayEquals(payload, parsed.entries().get(KEY));
        assertFalse(parsed.normalized());
    }

    @Test
    void legacyAmountRowIsNormalizedToOne() {
        PlacedEnchantSnapshotListener.ParsedStore parsed =
                PlacedEnchantSnapshotListener.parseStrictContent(
                        row(KEY, new byte[] {5}),
                        bytes -> new FakeItem(64, false, bytes));
        assertTrue(parsed.normalized());
        assertArrayEquals(new byte[] {1}, parsed.entries().get(KEY));
    }

    @Test
    void blankAndEmptyContentAreRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> PlacedEnchantSnapshotListener.parseStrictContent("", bytes -> new FakeItem(1, false, bytes)));
        assertThrows(
                IllegalArgumentException.class,
                () -> PlacedEnchantSnapshotListener.parseStrictContent("  \n\t\n", bytes -> new FakeItem(1, false, bytes)));
    }

    @Test
    void duplicateKeysAreRejected() {
        String content = row(KEY, new byte[] {1}) + row(KEY, new byte[] {2});
        assertThrows(
                IllegalArgumentException.class,
                () -> PlacedEnchantSnapshotListener.parseStrictContent(content, bytes -> new FakeItem(1, false, bytes)));
    }

    @Test
    void nonMapRootIsRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PlacedEnchantSnapshotListener.parseStrictContent(
                                "- just\n- a\n- list\n", bytes -> new FakeItem(1, false, bytes)));
    }

    @Test
    void malformedKeysValuesAndItemsAreRejected() {
        // Bad key format.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PlacedEnchantSnapshotListener.parseStrictContent(
                                row("not-a-key", new byte[] {1}), bytes -> new FakeItem(1, false, bytes)));
        // Non-string value.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PlacedEnchantSnapshotListener.parseStrictContent(
                                KEY + ": 42\n", bytes -> new FakeItem(1, false, bytes)));
        // Blank value (quoted empty string).
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PlacedEnchantSnapshotListener.parseStrictContent(
                                KEY + ": \"\"\n", bytes -> new FakeItem(1, false, bytes)));
        // Invalid Base64.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PlacedEnchantSnapshotListener.parseStrictContent(
                                KEY + ": !!!not-base64!!!\n", bytes -> new FakeItem(1, false, bytes)));
        // Deserializer yields null / AIR.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PlacedEnchantSnapshotListener.parseStrictContent(
                                row(KEY, new byte[] {1}), bytes -> null));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PlacedEnchantSnapshotListener.parseStrictContent(
                                row(KEY, new byte[] {1}), bytes -> new FakeItem(1, true, bytes)));
    }
}
