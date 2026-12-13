package dev.fugu.map.whisper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UnifiedWhisperServiceTest {

    private record McDelivery(UUID uuid, String text) {
    }

    private record WebDelivery(UUID uuid, String from, String message) {
    }

    private final Map<String, UnifiedWhisperService.McUser> byName = new HashMap<>();
    private final Map<UUID, UnifiedWhisperService.McUser> byUuid = new HashMap<>();
    private final List<McDelivery> mcDeliveries = new ArrayList<>();
    private final List<WebDelivery> webDeliveries = new ArrayList<>();
    private WebViewerRegistry viewers;
    private UnifiedWhisperService service;

    private UnifiedWhisperService.McUser alice;
    private UnifiedWhisperService.McUser bob;
    private UUID carolUuid;

    @BeforeEach
    void setUp() {
        viewers = new WebViewerRegistry();
        alice = addOnline("Alice");
        bob = addOnline("Bob");
        carolUuid = UUID.randomUUID();
        service = new UnifiedWhisperService(
                new UnifiedWhisperService.McPlayerDirectory() {
                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByName(String name) {
                        return name == null ? Optional.empty()
                                : Optional.ofNullable(byName.get(name.toLowerCase(java.util.Locale.ROOT)));
                    }

                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByUuid(UUID uuid) {
                        return uuid == null ? Optional.empty() : Optional.ofNullable(byUuid.get(uuid));
                    }
                },
                (uuid, message) -> mcDeliveries.add(new McDelivery(uuid,
                        PlainTextComponentSerializer.plainText().serialize(message))),
                (uuid, from, message) -> {
                    webDeliveries.add(new WebDelivery(uuid, from, message));
                    return true;
                },
                viewers);
    }

    private UnifiedWhisperService.McUser addOnline(String name) {
        UnifiedWhisperService.McUser user = new UnifiedWhisperService.McUser(UUID.randomUUID(), name);
        byName.put(name.toLowerCase(java.util.Locale.ROOT), user);
        byUuid.put(user.uuid(), user);
        return user;
    }

    @Test
    void rule1_bothMcAndWeb_deliversOncePerChannelWithoutDuplicates() {
        viewers.register(bob.uuid(), "Bob");
        UnifiedWhisperService.WhisperResult result = service.whisper(
                alice.uuid(), "Alice", "Bob", "hello bob", 1_000L);
        assertEquals(UnifiedWhisperService.Status.DELIVERED, result.status());
        assertTrue(result.deliveredMc());
        assertTrue(result.deliveredWeb());
        assertFalse(result.webOnlyNotice());
        assertEquals(1, mcTo(bob.uuid()).size(), "exactly one MC delivery to target");
        assertEquals(1, webDeliveries.size(), "exactly one web delivery");
        assertEquals("hello bob", webDeliveries.get(0).message());
        assertTrue(mcTo(bob.uuid()).get(0).text().contains("Alice: hello bob"));
        assertEquals(1, mcTo(alice.uuid()).size(), "one sender echo");
    }

    @Test
    void rule2_webOnly_deliversWebAndFlagsNotice() {
        viewers.register(carolUuid, "Carol");
        UnifiedWhisperService.WhisperResult result = service.whisper(
                alice.uuid(), "Alice", "carol", "web hello", 1_000L);
        assertEquals(UnifiedWhisperService.Status.DELIVERED, result.status());
        assertFalse(result.deliveredMc());
        assertTrue(result.deliveredWeb());
        assertTrue(result.webOnlyNotice());
        assertEquals("[Web閲覧中へ送信]", UnifiedWhisperService.WEB_ONLY_NOTICE);
        assertEquals(1, webDeliveries.size());
        assertEquals(carolUuid, webDeliveries.get(0).uuid());
        assertTrue(mcTo(alice.uuid()).stream().anyMatch(d -> d.text().contains("[To Carol]")));
    }

    @Test
    void rule3_absentTargetIsAnErrorWithNoDelivery() {
        UnifiedWhisperService.WhisperResult result = service.whisper(
                alice.uuid(), "Alice", "Dave", "anyone?", 1_000L);
        assertEquals(UnifiedWhisperService.Status.TARGET_NOT_FOUND, result.status());
        assertTrue(mcDeliveries.isEmpty());
        assertTrue(webDeliveries.isEmpty());
    }

    @Test
    void rule4_replyWorksAcrossMcAndWeb() {
        // Web (Bob, map-only) -> Alice (MC): Alice's /r must reach Bob on the web.
        viewers.register(bob.uuid(), "Bob");
        byName.remove("bob");
        byUuid.remove(bob.uuid());
        UnifiedWhisperService.WhisperResult inbound = service.deliverFromWeb(
                bob.uuid(), "Bob", alice.uuid(), "Alice", "hi alice", 1_000L);
        assertEquals(UnifiedWhisperService.Status.DELIVERED, inbound.status());
        assertTrue(inbound.deliveredMc());
        assertEquals(0, webDeliveries.size());

        UnifiedWhisperService.WhisperResult reply = service.reply(
                alice.uuid(), "Alice", "hi bob", 1_100L);
        assertEquals(UnifiedWhisperService.Status.DELIVERED, reply.status());
        assertFalse(reply.deliveredMc());
        assertTrue(reply.deliveredWeb());
        assertEquals(1, webDeliveries.size());
        assertEquals("hi bob", webDeliveries.get(0).message());

        // And Bob replies back to Alice through /r-equivalent web delivery.
        UnifiedWhisperService.WhisperResult back = service.deliverFromWeb(
                bob.uuid(), "Bob", alice.uuid(), "Alice", "thanks", 1_200L);
        assertEquals(UnifiedWhisperService.Status.DELIVERED, back.status());
    }

    @Test
    void rule4_replyWithoutConversationIsAnError() {
        UnifiedWhisperService.WhisperResult result = service.reply(
                alice.uuid(), "Alice", "hello?", 1_000L);
        assertEquals(UnifiedWhisperService.Status.NO_RECENT_CONVERSATION, result.status());
    }

    @Test
    void selectorsAreRejected() {
        for (String selector : List.of("@a", "@p", "@e", "@r", "@s", "@A", "@n", "@a[limit=1]", " @a", " @p")) {
            UnifiedWhisperService.WhisperResult result = service.whisper(
                    alice.uuid(), "Alice", selector, "hi", 1_000L);
            assertEquals(UnifiedWhisperService.Status.SELECTOR_REJECTED, result.status(), selector);
            assertTrue(UnifiedWhisperService.isSelectorTarget(selector));
        }
        assertTrue(mcDeliveries.isEmpty());
        assertTrue(webDeliveries.isEmpty());
    }

    @Test
    void rateLimitBurstThreeThenRefill() {
        long t = 10_000L;
        for (int i = 0; i < 3; i++) {
            assertEquals(UnifiedWhisperService.Status.DELIVERED,
                    service.whisper(alice.uuid(), "Alice", "Bob", "m" + i, t).status(), "burst " + i);
        }
        assertEquals(UnifiedWhisperService.Status.RATE_LIMITED,
                service.whisper(alice.uuid(), "Alice", "Bob", "one too many", t).status());
        // 2 seconds refill = 1 token (5 per 10s).
        assertEquals(UnifiedWhisperService.Status.DELIVERED,
                service.whisper(alice.uuid(), "Alice", "Bob", "after refill", t + 2_000L).status());
        assertEquals(UnifiedWhisperService.Status.RATE_LIMITED,
                service.whisper(alice.uuid(), "Alice", "Bob", "still too fast", t + 2_000L).status());
    }

    @Test
    void sanitizeStripsDecorationAndControlsAndTruncatesTo256() {
        assertEquals("Hello World & plain",
                UnifiedWhisperService.sanitize("§aHello &cWorld & plain"));
        assertEquals("ab", UnifiedWhisperService.sanitize("§ka§rb"));
        assertEquals(256, UnifiedWhisperService.sanitize("x".repeat(300)).length());
        assertEquals("", UnifiedWhisperService.sanitize(""));
        assertEquals("", UnifiedWhisperService.sanitize(null));
    }

    @Test
    void emptyMessageAfterSanitizeIsRejected() {
        UnifiedWhisperService.WhisperResult result = service.whisper(
                alice.uuid(), "Alice", "Bob", "§a", 1_000L);
        assertEquals(UnifiedWhisperService.Status.EMPTY_MESSAGE, result.status());
    }

    @Test
    void suggestionMergesOnlineAndWebWithoutDuplicatesOrSelectors() {
        viewers.register(carolUuid, "Carol");
        viewers.register(bob.uuid(), "bob");
        List<String> all = UnifiedWhisperService.suggestTargets("",
                List.of("Bob", "Alice", "@a"), viewers.names());
        assertEquals(List.of("Bob", "Alice", "Carol"), all);
        assertEquals(List.of("Bob"), UnifiedWhisperService.suggestTargets("bo",
                List.of("Bob", "Alice"), viewers.names()));
    }

    @Test
    void webDeliveryFailureNeverReportsFalseDelivered() {
        viewers.register(carolUuid, "Carol");
        UnifiedWhisperService failing = new UnifiedWhisperService(
                new UnifiedWhisperService.McPlayerDirectory() {
                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByName(String name) {
                        return Optional.ofNullable(byName.get(name.toLowerCase(java.util.Locale.ROOT)));
                    }

                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByUuid(UUID uuid) {
                        return Optional.ofNullable(byUuid.get(uuid));
                    }
                },
                (uuid, message) -> mcDeliveries.add(new McDelivery(uuid,
                        PlainTextComponentSerializer.plainText().serialize(message))),
                (uuid, from, message) -> false,
                viewers);
        UnifiedWhisperService.WhisperResult refused = failing.whisper(
                alice.uuid(), "Alice", "Carol", "hello?", 1_000L);
        assertEquals(UnifiedWhisperService.Status.TARGET_NOT_FOUND, refused.status());
        assertFalse(refused.delivered());
        assertFalse(refused.deliveredWeb());
        assertTrue(mcTo(alice.uuid()).isEmpty(), "no sender echo on failed delivery");
        assertEquals(UnifiedWhisperService.Status.NO_RECENT_CONVERSATION,
                failing.reply(alice.uuid(), "Alice", "again", 1_100L).status(),
                "failed delivery must not update /r state");

        UnifiedWhisperService noWebPort = new UnifiedWhisperService(
                (UnifiedWhisperService.McPlayerDirectory) null,
                (uuid, message) -> mcDeliveries.add(new McDelivery(uuid,
                        PlainTextComponentSerializer.plainText().serialize(message))),
                null, viewers);
        UnifiedWhisperService.WhisperResult noPort = noWebPort.whisper(
                alice.uuid(), "Alice", "Carol", "hello?", 2_000L);
        assertEquals(UnifiedWhisperService.Status.TARGET_NOT_FOUND, noPort.status());
        assertFalse(noPort.deliveredWeb());
    }

    @Test
    void forgetPlayerClearsReplyStateButNotRateLimitBucket() {
        long t = 50_000L;
        for (int i = 0; i < 3; i++) {
            assertEquals(UnifiedWhisperService.Status.DELIVERED,
                    service.whisper(alice.uuid(), "Alice", "Bob", "m" + i, t).status());
        }
        assertEquals(UnifiedWhisperService.Status.RATE_LIMITED,
                service.whisper(alice.uuid(), "Alice", "Bob", "blocked", t).status());
        service.forgetPlayer(alice.uuid());
        assertEquals(UnifiedWhisperService.Status.RATE_LIMITED,
                service.whisper(alice.uuid(), "Alice", "Bob", "reconnect must not reset the bucket", t).status(),
                "forgetPlayer must not delete the rate-limit bucket (reconnect evasion)");

        service.forgetPlayer(bob.uuid());
        assertEquals(UnifiedWhisperService.Status.NO_RECENT_CONVERSATION,
                service.reply(alice.uuid(), "Alice", "still there?", t + 2_000L).status(),
                "forgetting the peer must clear the other side's /r");
    }

    @Test
    void webSenderNameIsSanitizedBeforeDelivery() {
        UnifiedWhisperService.WhisperResult result = service.deliverFromWeb(
                UUID.randomUUID(), "§cBadName", alice.uuid(), "Alice", "from web", 1_000L);
        assertEquals(UnifiedWhisperService.Status.DELIVERED, result.status());
        assertEquals(1, mcTo(alice.uuid()).size());
        String text = mcTo(alice.uuid()).get(0).text();
        assertTrue(text.contains("BadName"), text);
        assertFalse(text.contains("§"), text);
    }

    @Test
    void bannedWebSenderIsRejected() {
        UUID bannedUuid = UUID.randomUUID();
        UnifiedWhisperService guarded = new UnifiedWhisperService(
                new UnifiedWhisperService.McPlayerDirectory() {
                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByName(String name) {
                        return Optional.ofNullable(byName.get(name.toLowerCase(java.util.Locale.ROOT)));
                    }

                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByUuid(UUID uuid) {
                        return Optional.ofNullable(byUuid.get(uuid));
                    }
                },
                (uuid, message) -> mcDeliveries.add(new McDelivery(uuid,
                        PlainTextComponentSerializer.plainText().serialize(message))),
                (uuid, from, message) -> true,
                viewers,
                uuid -> bannedUuid.equals(uuid));
        UnifiedWhisperService.WhisperResult result = guarded.deliverFromWeb(
                bannedUuid, "BadActor", alice.uuid(), "Alice", "spam", 1_000L);
        assertEquals(UnifiedWhisperService.Status.SENDER_BANNED, result.status());
        assertTrue(mcDeliveries.isEmpty());
    }

    private List<McDelivery> mcTo(UUID uuid) {
        return mcDeliveries.stream().filter(d -> d.uuid().equals(uuid)).toList();
    }
}
