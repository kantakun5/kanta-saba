package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CompanionHudEquipPanelTest {
    private static final String NOTICE_CHANNEL = "fugu:notice_s2c";

    @Test
    void canReceiveNoticeRequiresHelloOrNoticeChannelCaseInsensitive() {
        assertFalse(CompanionHudPublisher.canReceiveNotice(false, List.of(), NOTICE_CHANNEL));
        assertFalse(
                CompanionHudPublisher.canReceiveNotice(
                        false, List.of("minecraft:brand", "fugu:state_s2c"), NOTICE_CHANNEL));
        assertFalse(CompanionHudPublisher.canReceiveNotice(false, null, NOTICE_CHANNEL));
        assertFalse(CompanionHudPublisher.canReceiveNotice(false, List.of(NOTICE_CHANNEL), null));

        assertTrue(CompanionHudPublisher.canReceiveNotice(true, List.of(), NOTICE_CHANNEL));
        assertTrue(
                CompanionHudPublisher.canReceiveNotice(
                        false, List.of("fugu:notice_s2c"), NOTICE_CHANNEL));
        assertTrue(
                CompanionHudPublisher.canReceiveNotice(
                        false, List.of("FUGU:NOTICE_S2C"), NOTICE_CHANNEL));
    }

    @Test
    void isChannelListeningMatchesCaseInsensitivelyAndHandlesNulls() {
        assertFalse(CompanionHudPublisher.isChannelListening(null, NOTICE_CHANNEL));
        assertFalse(CompanionHudPublisher.isChannelListening(List.of(NOTICE_CHANNEL), null));
        assertFalse(CompanionHudPublisher.isChannelListening(List.of(), NOTICE_CHANNEL));
        assertFalse(
                CompanionHudPublisher.isChannelListening(
                        List.of("minecraft:brand", "fugu:state_s2c"), NOTICE_CHANNEL));

        assertTrue(
                CompanionHudPublisher.isChannelListening(List.of(NOTICE_CHANNEL), NOTICE_CHANNEL));
        assertTrue(
                CompanionHudPublisher.isChannelListening(
                        List.of("fugu:state_s2c", "FUGU:NOTICE_S2C"), NOTICE_CHANNEL));
    }

    @Test
    void doesNotSendOrCacheWhenHelloAnnouncedButChannelRemainsUnregistered() {
        CompanionHudPublisher.EquipPanelDeliveryCache cache =
                new CompanionHudPublisher.EquipPanelDeliveryCache();
        UUID player = UUID.randomUUID();
        List<String> listening = new ArrayList<>();
        List<String> sent = new ArrayList<>();
        AtomicInteger openAttempts = new AtomicInteger();
        String body = "実効エンチャ\n（エンチャ付き装備なし）";

        boolean canReceive = CompanionHudPublisher.canReceiveNotice(true, listening, NOTICE_CHANNEL);
        assertTrue(canReceive);

        // Simulate addChannel failing so listening remains empty: Paper would silently drop,
        // so ensureChannelListening must abort before sendPluginMessage and leave cache clean.
        boolean delivered =
                cache.deliver(
                        player,
                        canReceive,
                        body,
                        true,
                        b -> {
                            if (!CompanionHudPublisher.ensureChannelListening(
                                    true,
                                    NOTICE_CHANNEL,
                                    () -> listening,
                                    openAttempts::incrementAndGet)) {
                                return false;
                            }
                            return sent.add(b);
                        });
        assertFalse(delivered);
        assertEquals(1, openAttempts.get());
        assertTrue(sent.isEmpty());
        assertNull(cache.cached(player));

        // Once PlayerRegisterChannelEvent or addChannel registers the channel, delivery succeeds.
        listening.add(NOTICE_CHANNEL);
        boolean retried =
                cache.deliver(
                        player,
                        CompanionHudPublisher.canReceiveNotice(true, listening, NOTICE_CHANNEL),
                        body,
                        false,
                        b -> {
                            if (!CompanionHudPublisher.ensureChannelListening(
                                    true,
                                    NOTICE_CHANNEL,
                                    () -> listening,
                                    openAttempts::incrementAndGet)) {
                                return false;
                            }
                            return sent.add(b);
                        });
        assertTrue(retried);
        assertEquals(1, openAttempts.get());
        assertEquals(List.of(body), sent);
        assertEquals(body, cache.cached(player));
    }

    @Test
    void skipsSendingAndDoesNotPolluteCacheBeforeChannelReady() {
        CompanionHudPublisher.EquipPanelDeliveryCache cache =
                new CompanionHudPublisher.EquipPanelDeliveryCache();
        UUID player = UUID.randomUUID();
        List<String> sent = new ArrayList<>();
        String body = "実効エンチャ\n（エンチャ付き装備なし）";

        boolean ready = CompanionHudPublisher.canReceiveNotice(false, List.of(), NOTICE_CHANNEL);
        assertFalse(ready);
        assertFalse(cache.deliver(player, ready, body, false, b -> sent.add(b)));
        assertFalse(cache.deliver(player, ready, body, true, b -> sent.add(b)));
        assertTrue(sent.isEmpty());
        assertNull(cache.cached(player));

        boolean readyAfterHandshake =
                CompanionHudPublisher.canReceiveNotice(false, List.of(NOTICE_CHANNEL), NOTICE_CHANNEL);
        assertTrue(readyAfterHandshake);
        assertTrue(cache.deliver(player, readyAfterHandshake, body, false, b -> sent.add(b)));
        assertEquals(List.of(body), sent);
        assertEquals(body, cache.cached(player));
    }

    @Test
    void suppressesDuplicateBodyAndResendsOnChangeOrForce() {
        CompanionHudPublisher.EquipPanelDeliveryCache cache =
                new CompanionHudPublisher.EquipPanelDeliveryCache();
        UUID player = UUID.randomUUID();
        List<String> sent = new ArrayList<>();
        String initial = "実効エンチャ\n防護  合計Lv10";
        String updated = "実効エンチャ\n防護  合計Lv20";

        assertTrue(cache.deliver(player, true, initial, false, b -> sent.add(b)));
        assertFalse(cache.deliver(player, true, initial, false, b -> sent.add(b)));
        assertEquals(1, sent.size());

        assertTrue(cache.deliver(player, true, initial, true, b -> sent.add(b)));
        assertEquals(2, sent.size());

        assertTrue(cache.deliver(player, true, updated, false, b -> sent.add(b)));
        assertFalse(cache.deliver(player, true, updated, false, b -> sent.add(b)));
        assertEquals(List.of(initial, initial, updated), sent);
        assertEquals(updated, cache.cached(player));
    }

    @Test
    void doesNotUpdateCacheWhenSendFailsAndRetriesNextCall() {
        CompanionHudPublisher.EquipPanelDeliveryCache cache =
                new CompanionHudPublisher.EquipPanelDeliveryCache();
        UUID player = UUID.randomUUID();
        List<String> sent = new ArrayList<>();
        String initial = "実効エンチャ\n鋭利  合計Lv5";
        String updated = "実効エンチャ\n鋭利  合計Lv10";

        assertFalse(cache.deliver(player, true, initial, false, b -> false));
        assertNull(cache.cached(player));

        assertTrue(cache.deliver(player, true, initial, false, b -> sent.add(b)));
        assertEquals(initial, cache.cached(player));

        assertFalse(cache.deliver(player, true, updated, false, b -> false));
        assertEquals(initial, cache.cached(player));

        assertTrue(cache.deliver(player, true, updated, false, b -> sent.add(b)));
        assertEquals(List.of(initial, updated), sent);
        assertEquals(updated, cache.cached(player));
    }

    @Test
    void resendsSameBodyAfterInvalidateOrClear() {
        CompanionHudPublisher.EquipPanelDeliveryCache cache =
                new CompanionHudPublisher.EquipPanelDeliveryCache();
        UUID player = UUID.randomUUID();
        List<String> sent = new ArrayList<>();
        String body = "実効エンチャ\n効率強化  合計Lv5";

        assertTrue(cache.deliver(player, true, body, false, b -> sent.add(b)));
        assertFalse(cache.deliver(player, true, body, false, b -> sent.add(b)));

        cache.invalidate(player);
        assertNull(cache.cached(player));
        assertTrue(cache.deliver(player, true, body, false, b -> sent.add(b)));

        cache.clear();
        assertNull(cache.cached(player));
        assertTrue(cache.deliver(player, true, body, false, b -> sent.add(b)));
        assertEquals(List.of(body, body, body), sent);
    }
}
