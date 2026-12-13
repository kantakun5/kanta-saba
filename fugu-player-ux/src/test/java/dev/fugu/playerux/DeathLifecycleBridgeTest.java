package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.DeathLifecycleSpi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class DeathLifecycleBridgeTest {
    private static final UUID ESCROW = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000012");

    private static DeathItemSummaryBuilder.ItemInput input(
            String material,
            String name,
            int amount,
            List<String> highlights,
            boolean shulker,
            boolean bag,
            boolean gacha) {
        return new DeathItemSummaryBuilder.ItemInput(
                material, name, amount, highlights, shulker, bag, gacha);
    }

    @Test
    void sanitizeStripsFormattingAndControlsAndTruncatesTo32() {
        assertEquals(
                "Hello World",
                DeathItemSummaryBuilder.sanitizeDisplayName("§a§lHello\u0007 World\u0001", "minecraft:stone"));
        assertEquals(
                "abc",
                DeathItemSummaryBuilder.sanitizeDisplayName("ab\u001B[31mc", "minecraft:stone"));
        String longName = "x".repeat(50);
        assertEquals(32, DeathItemSummaryBuilder.sanitizeDisplayName(longName, "minecraft:stone").length());
        // Fallback to a readable material name when the custom name is only formatting codes.
        assertEquals(
                "diamond sword",
                DeathItemSummaryBuilder.sanitizeDisplayName("§a§l", "minecraft:diamond_sword"));
    }

    @Test
    void enchantHighlightsUseEffectiveTrueLevels() {
        Map<String, Integer> effective = new LinkedHashMap<>();
        effective.put("unbreaking", 3);
        effective.put("sharpness", 2048);
        effective.put("binding_curse", 0);
        assertEquals(
                List.of("ダメージ増加 2048", "耐久力 3"),
                DeathItemSummaryBuilder.formatEnchantHighlights(effective));

        DeathItemSummaryBuilder.ItemInput sword =
                DeathItemSummaryBuilder.inputOf(
                        "minecraft:netherite_sword", "MyBlade", 1, effective, false, false);
        assertEquals(List.of("ダメージ増加 2048", "耐久力 3"), sword.enchantHighlights());
        assertTrue(DeathItemSummaryBuilder.isKeyItem(sword));
        assertTrue(DeathItemSummaryBuilder.toSummary(sword).highValue());
    }

    @Test
    void keyItemsPrioritizeShulkerBagGachaAndCapAtFive() {
        List<DeathItemSummaryBuilder.ItemInput> inputs =
                List.of(
                        input("minecraft:dirt", null, 64, List.of(), false, false, false),
                        input("minecraft:diamond", null, 3, List.of(), false, false, false),
                        input("minecraft:paper", null, 1, List.of(), false, false, true),
                        input("minecraft:shulker_box", null, 1, List.of(), true, false, false),
                        input("minecraft:bundle", null, 1, List.of(), false, true, false),
                        input(
                                "minecraft:diamond_sword",
                                null,
                                1,
                                List.of("ダメージ増加 2048"),
                                false,
                                false,
                                false),
                        input("minecraft:emerald", null, 2, List.of(), false, false, false),
                        input("minecraft:netherite_chestplate", null, 1, List.of(), false, false, false));

        List<DeathLifecycleSpi.DeathItemSummary> keyItems =
                DeathItemSummaryBuilder.buildKeyItems(inputs);

        assertEquals(5, keyItems.size());
        assertEquals("minecraft:shulker_box", keyItems.get(0).materialKey());
        assertEquals("minecraft:bundle", keyItems.get(1).materialKey());
        assertEquals("minecraft:diamond_sword", keyItems.get(2).materialKey());
        assertEquals("minecraft:paper", keyItems.get(3).materialKey());
        assertEquals("minecraft:diamond", keyItems.get(4).materialKey());
        assertTrue(keyItems.stream().allMatch(DeathLifecycleSpi.DeathItemSummary::highValue));
        assertFalse(
                keyItems.stream().anyMatch(item -> item.materialKey().equals("minecraft:dirt")));
    }

    @Test
    void plainItemsAreNotKeyItems() {
        assertTrue(
                DeathItemSummaryBuilder.buildKeyItems(
                                List.of(input("minecraft:dirt", null, 64, List.of(), false, false, false)))
                        .isEmpty());
    }

    private static final class RecordingSpi implements DeathLifecycleSpi {
        final List<String> phases = new ArrayList<>();
        DeathLifecycleSpi.DeathEscrowCreatedEvent lastCreated;
        DeathLifecycleSpi.DeathEscrowDroppedEvent lastDropped;
        DeathLifecycleSpi.DeathEscrowResolvedEvent lastResolved;

        @Override
        public void onDeathEscrowCreated(DeathLifecycleSpi.DeathEscrowCreatedEvent event) {
            phases.add("created:" + event.escrowId() + ":" + event.keyItems().size());
            lastCreated = event;
        }

        @Override
        public void onDeathEscrowDropped(DeathLifecycleSpi.DeathEscrowDroppedEvent event) {
            phases.add("dropped:" + event.escrowId() + ":" + event.spawnedItemEntityIds().size());
            lastDropped = event;
        }

        @Override
        public void onDeathEscrowResolved(DeathLifecycleSpi.DeathEscrowResolvedEvent event) {
            phases.add("resolved:" + event.escrowId() + ":" + event.fullyRecovered());
            lastResolved = event;
        }
    }

    /**
     * Pure fake stack for headless tests (Paper {@code ItemStack} cannot be constructed without a
     * server; cf. {@code DeathKeepPricingTest}'s {@code AppraisalItem} precedent). Production
     * cores are driven through their generic hooks with {@link DeathItemSummaryBuilder#inputOf(
     * String, String, int, Map, boolean, boolean)} — the same pure overload the Bukkit adapter
     * delegates to — so aggregation/notification strictness is unchanged.
     */
    private record FakeStack(String materialKey, int amount) {}

    private static boolean fakeEmpty(FakeStack stack) {
        return stack == null
                || stack.amount() <= 0
                || "minecraft:air".equals(stack.materialKey());
    }

    private static DeathItemSummaryBuilder.ItemInput fakeInput(FakeStack stack) {
        return DeathItemSummaryBuilder.inputOf(
                stack.materialKey(), null, stack.amount(), Map.of(), false, false);
    }

    private static DeathEscrow escrow(UUID escrowId) {
        // Empty item list: DeathEscrow/drop cores only read id/player/world/xyz/timestamps here,
        // and constructing a real ItemStack would fail in the headless JUnit environment.
        return new DeathEscrow(
                escrowId,
                PLAYER,
                "world",
                1,
                64,
                2,
                1_000L,
                2_000L,
                List.of(),
                DeathEscrow.Status.OPEN);
    }

    @Test
    void spiNotificationContractCreatedDroppedResolvedAndNullNoOp() {
        RecordingSpi spi = new RecordingSpi();
        UUID spawned = UUID.randomUUID();
        DeathLifecycleSpi.DeathItemSummary sword =
                DeathItemSummaryBuilder.toSummary(
                        input(
                                "minecraft:netherite_sword",
                                "Blade",
                                1,
                                List.of("ダメージ増加 2048"),
                                false,
                                false,
                                false));

        DeathItemSummaryBuilder.notifyCreated(
                spi,
                DeathItemSummaryBuilder.createdEvent(
                        ESCROW, PLAYER, "world", 1, 64, 2, "fall", 100L, 200L, 1, 1, List.of(sword)));
        DeathItemSummaryBuilder.notifyDropped(
                spi,
                DeathItemSummaryBuilder.droppedEvent(
                        ESCROW,
                        PLAYER,
                        "world",
                        1,
                        64,
                        2,
                        1,
                        1,
                        List.of(sword),
                        List.of(spawned),
                        150L));
        DeathItemSummaryBuilder.notifyResolved(
                spi, DeathItemSummaryBuilder.resolvedEvent(ESCROW, PLAYER, true, 300L));

        assertEquals(
                List.of("created:" + ESCROW + ":1", "dropped:" + ESCROW + ":1", "resolved:" + ESCROW + ":true"),
                spi.phases);
        assertEquals(List.of(spawned), spi.lastDropped.spawnedItemEntityIds());
        assertEquals(1, spi.lastDropped.droppedStacks());
        assertEquals(1, spi.lastDropped.droppedItems());

        // Unregistered SPI is a no-op and must not throw.
        DeathItemSummaryBuilder.notifyCreated(null, null);
        DeathItemSummaryBuilder.notifyDropped(null, null);
        DeathItemSummaryBuilder.notifyResolved(null, null);
    }

    @Test
    void dropItemsWithExcludesNullSpawnsFromAggregates() {
        RecordingSpi spi = new RecordingSpi();
        UUID spawnedId = UUID.randomUUID();
        // Real production generic core behind DeathEscrowStore.dropItems/dropAllAndClose.
        DeathEscrowStore.dropItemsWith(
                escrow(ESCROW),
                List.of(
                        new FakeStack("minecraft:shulker_box", 1),
                        new FakeStack("minecraft:diamond", 3)),
                stack ->
                        stack.materialKey().equals("minecraft:shulker_box")
                                ? null
                                : spawnedId,
                DeathLifecycleBridgeTest::fakeEmpty,
                FakeStack::amount,
                DeathLifecycleBridgeTest::fakeInput,
                () -> spi,
                () -> 5_000L);

        assertEquals(List.of("dropped:" + ESCROW + ":1"), spi.phases);
        assertEquals(1, spi.lastDropped.droppedStacks());
        assertEquals(3, spi.lastDropped.droppedItems(), "null-spawned shulker must not count as items");
        assertEquals(List.of(spawnedId), spi.lastDropped.spawnedItemEntityIds());
        assertEquals(
                List.of("minecraft:diamond"),
                spi.lastDropped.droppedKeyItems().stream()
                        .map(DeathLifecycleSpi.DeathItemSummary::materialKey)
                        .toList(),
                "null-spawned shulker must not appear in key items");
        assertEquals(5_000L, spi.lastDropped.droppedAtMs());
    }

    @Test
    void dropItemsWithNoMaterialisedStackResolvesNotRecovered() {
        RecordingSpi spi = new RecordingSpi();
        DeathEscrowStore.dropItemsWith(
                escrow(ESCROW),
                List.of(new FakeStack("minecraft:diamond", 1)),
                stack -> null,
                DeathLifecycleBridgeTest::fakeEmpty,
                FakeStack::amount,
                DeathLifecycleBridgeTest::fakeInput,
                () -> spi,
                () -> 6_000L);

        assertEquals(List.of("resolved:" + ESCROW + ":false"), spi.phases);
        assertFalse(spi.lastResolved.fullyRecovered());
        assertEquals(6_000L, spi.lastResolved.resolvedAtMs());
    }

    @Test
    void dropItemsWithUnavailableWorldResolvesNotRecovered() {
        RecordingSpi spi = new RecordingSpi();
        // dropper == null is the production world == null path in DeathEscrowStore.dropItems.
        DeathEscrowStore.dropItemsWith(
                escrow(ESCROW),
                List.of(new FakeStack("minecraft:diamond", 1)),
                null,
                DeathLifecycleBridgeTest::fakeEmpty,
                FakeStack::amount,
                DeathLifecycleBridgeTest::fakeInput,
                () -> spi,
                () -> 7_000L);

        assertEquals(List.of("resolved:" + ESCROW + ":false"), spi.phases);
        assertFalse(spi.lastResolved.fullyRecovered());
        assertEquals(7_000L, spi.lastResolved.resolvedAtMs());
    }

    @Test
    void oldEscrowDroppedBeforeNewEscrowCreatedViaRealPaths() {
        RecordingSpi spi = new RecordingSpi();
        UUID oldEscrowId = UUID.fromString("00000000-0000-0000-0000-000000000021");
        UUID newEscrowId = UUID.fromString("00000000-0000-0000-0000-000000000022");
        UUID spawnedId = UUID.randomUUID();

        // 1) Production drop path (dropAllAndClose -> dropItems -> dropItemsWith) for the old escrow,
        //    exactly as DeathEscrowStore.create invokes it before registering the new escrow.
        DeathEscrowStore.dropItemsWith(
                escrow(oldEscrowId),
                List.of(new FakeStack("minecraft:emerald", 2)),
                stack -> spawnedId,
                DeathLifecycleBridgeTest::fakeEmpty,
                FakeStack::amount,
                DeathLifecycleBridgeTest::fakeInput,
                () -> spi,
                () -> 8_000L);
        // 2) Production creation notification for the new escrow (DeathKeepListener.onDeath delegate).
        DeathKeepListener.notifyEscrowCreatedWith(
                spi,
                "mob",
                PLAYER,
                escrow(newEscrowId),
                List.of(new FakeStack("minecraft:diamond_sword", 1)),
                DeathLifecycleBridgeTest::fakeEmpty,
                FakeStack::amount,
                DeathLifecycleBridgeTest::fakeInput);

        assertEquals(
                List.of("dropped:" + oldEscrowId + ":1", "created:" + newEscrowId + ":1"), spi.phases);
        assertEquals(oldEscrowId, spi.lastDropped.escrowId());
        assertEquals(2, spi.lastDropped.droppedItems());
        assertEquals(newEscrowId, spi.lastCreated.escrowId());
        assertEquals(PLAYER, spi.lastCreated.playerUuid());
        assertEquals(1, spi.lastCreated.totalStacks());
        assertEquals(1, spi.lastCreated.totalItems());
    }

    @Test
    void mapNavDeathLineRunsMapNavDeathCommand() {
        Component line = DeathCoordMessages.mapNavDeathLine("Overworld", 10.5, 64.0, -20.25);
        String plain = PlainTextComponentSerializer.plainText().serialize(line);
        assertTrue(plain.contains("Overworld"));
        assertTrue(plain.contains("マップで案内"));

        Component clickable = line.children().isEmpty() ? line : line.children().get(0);
        ClickEvent click = clickable.clickEvent();
        assertTrue(click != null, "map nav line must be clickable");
        assertEquals(ClickEvent.Action.RUN_COMMAND, click.action());
        assertEquals(ClickEvent.runCommand("/map nav death"), click);
        assertEquals(
                "/map nav death", ((ClickEvent.Payload.Text) click.payload()).value());
    }
}
