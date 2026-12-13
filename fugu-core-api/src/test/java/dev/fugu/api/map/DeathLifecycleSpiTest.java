package dev.fugu.api.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeathLifecycleSpiTest {
    private static final UUID ESCROW = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000012");

    private static DeathLifecycleSpi.DeathItemSummary summary(List<String> highlights) {
        return new DeathLifecycleSpi.DeathItemSummary(
                "minecraft:diamond_sword", "Diamond Sword", 1, highlights, true);
    }

    @Test
    void deathItemSummaryCopiesHighlightsAndValidatesAmount() {
        List<String> highlights = new ArrayList<>(List.of("Sharpness V", "Unbreaking III"));
        DeathLifecycleSpi.DeathItemSummary item = summary(highlights);
        highlights.clear();

        assertEquals(2, item.enchantHighlights().size());
        assertEquals("minecraft:diamond_sword", item.materialKey());
        assertTrue(item.highValue());
        assertThrows(
                UnsupportedOperationException.class,
                () -> item.enchantHighlights().add("x"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathItemSummary("minecraft:stone", "Stone", 0, List.of(), false));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathItemSummary("minecraft:stone", "Stone", -1, List.of(), false));
        assertThrows(
                NullPointerException.class,
                () -> new DeathLifecycleSpi.DeathItemSummary(null, "Stone", 1, List.of(), false));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathItemSummary("minecraft:stone", null, 1, List.of(), false));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathItemSummary("minecraft:stone", "Stone", 1, null, false));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathItemSummary(
                                "minecraft:stone", "Stone", 1, Arrays.asList("x", null), false));
    }

    @Test
    void createdEventCopiesKeyItemsAndValidates() {
        List<DeathLifecycleSpi.DeathItemSummary> keyItems =
                new ArrayList<>(List.of(summary(List.of())));
        DeathLifecycleSpi.DeathEscrowCreatedEvent created =
                new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                        ESCROW, PLAYER, "world", 1.0, 64.0, 2.0, "fall", 100L, 200L, 3, 10, keyItems);
        keyItems.clear();

        assertEquals(1, created.keyItems().size());
        assertThrows(
                UnsupportedOperationException.class,
                () -> created.keyItems().add(summary(List.of())));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                ESCROW, PLAYER, "world", Double.NaN, 0, 0, "fall", 0, 0, 0, 0, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, "fall", 0, 0, -1, 0, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, "fall", 0, 0, 0, -1, List.of()));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                null, PLAYER, "world", 0, 0, 0, "fall", 0, 0, 0, 0, List.of()));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                ESCROW, PLAYER, null, 0, 0, 0, "fall", 0, 0, 0, 0, List.of()));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, null, 0, 0, 0, 0, List.of()));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, "fall", 0, 0, 0, 0, null));
    }

    @Test
    void droppedEventCopiesSpawnedIdsAndValidates() {
        UUID entityA = UUID.randomUUID();
        UUID entityB = UUID.randomUUID();
        List<UUID> spawned = new ArrayList<>(List.of(entityA, entityB));
        List<DeathLifecycleSpi.DeathItemSummary> droppedItems =
                new ArrayList<>(List.of(summary(List.of("Mending"))));
        DeathLifecycleSpi.DeathEscrowDroppedEvent dropped =
                new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                        ESCROW, PLAYER, "world", 0, 64, 0, 2, 5, droppedItems, spawned, 300L);
        spawned.clear();
        droppedItems.clear();

        assertEquals(List.of(entityA, entityB), dropped.spawnedItemEntityIds());
        assertEquals(1, dropped.droppedKeyItems().size());
        assertThrows(
                UnsupportedOperationException.class,
                () -> dropped.spawnedItemEntityIds().add(UUID.randomUUID()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                                ESCROW, PLAYER, "world", 0, 0, Double.POSITIVE_INFINITY, 0, 0, List.of(), List.of(), 0));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, -1, 0, List.of(), List.of(), 0));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, 0, -1, List.of(), List.of(), 0));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, 0, 0, null, List.of(), 0));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, 0, 0, List.of(), null, 0));
        assertThrows(
                NullPointerException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, 0, 0, List.of(), Arrays.asList(entityA, null), 0));
    }

    @Test
    void eventTimestampsMustBeNonNegative() {
        // 0 is the allowed lower boundary (exercised by the other tests); negatives are rejected.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, "fall", -1L, 0L, 0, 0, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, "fall", 0L, -1L, 0, 0, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                                ESCROW, PLAYER, "world", 0, 0, 0, 0, 0, List.of(), List.of(), -1L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DeathLifecycleSpi.DeathEscrowResolvedEvent(
                                ESCROW, PLAYER, true, -1L));
    }

    @Test
    void resolvedEventValidatesAndListenerReceivesAllPhases() {
        assertThrows(
                NullPointerException.class,
                () -> new DeathLifecycleSpi.DeathEscrowResolvedEvent(null, PLAYER, true, 0L));
        assertThrows(
                NullPointerException.class,
                () -> new DeathLifecycleSpi.DeathEscrowResolvedEvent(ESCROW, null, true, 0L));

        List<String> phases = new ArrayList<>();
        DeathLifecycleSpi spi =
                new DeathLifecycleSpi() {
                    @Override
                    public void onDeathEscrowCreated(DeathEscrowCreatedEvent event) {
                        phases.add("created:" + event.escrowId());
                    }

                    @Override
                    public void onDeathEscrowDropped(DeathEscrowDroppedEvent event) {
                        phases.add("dropped:" + event.spawnedItemEntityIds().size());
                    }

                    @Override
                    public void onDeathEscrowResolved(DeathEscrowResolvedEvent event) {
                        phases.add("resolved:" + event.fullyRecovered());
                    }
                };

        spi.onDeathEscrowCreated(
                new DeathLifecycleSpi.DeathEscrowCreatedEvent(
                        ESCROW, PLAYER, "world", 0, 0, 0, "mob", 0, 0, 0, 0, List.of()));
        spi.onDeathEscrowDropped(
                new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                        ESCROW, PLAYER, "world", 0, 0, 0, 1, 1, List.of(), List.of(UUID.randomUUID()), 0));
        spi.onDeathEscrowResolved(
                new DeathLifecycleSpi.DeathEscrowResolvedEvent(ESCROW, PLAYER, true, 10L));

        assertEquals(
                List.of("created:" + ESCROW, "dropped:1", "resolved:true"), phases);
    }
}
