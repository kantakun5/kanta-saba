package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class VoicePublishServiceTest {
    private static final String ASSET_ID = "11111111-1111-4111-8111-111111111111";
    private static final String ATTACHMENT_URL =
            "https://cdn.discordapp.com/attachments/1/2/voice.ogg?ex=secret&is=secret&hm=secret";

    private static final class Stub {
        final UUID id = UUID.randomUUID();
        final List<String> messages = new ArrayList<>();
        final Player player;

        Stub() {
            this.player =
                    (Player)
                            Proxy.newProxyInstance(
                                    VoicePublishServiceTest.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getUniqueId" -> id;
                                                case "isOnline" -> true;
                                                case "getName" -> "kantatest";
                                                case "sendMessage" -> {
                                                    if (args != null
                                                            && args.length > 0
                                                            && args[0] instanceof String s) {
                                                        messages.add(s);
                                                    }
                                                    yield null;
                                                }
                                                default -> method.getReturnType() == boolean.class
                                                        ? false
                                                        : null;
                                            });
        }
    }

    private static final class Harness {
        final Stub stub = new Stub();
        final AssetRegistry assets = new AssetRegistry();
        final SelfPostTracker selfPosts = new SelfPostTracker();
        final AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        final List<Component> broadcasts = new ArrayList<>();
        final AtomicInteger metaCalls = new AtomicInteger();
        final AtomicInteger discordCalls = new AtomicInteger();
        volatile GatewayClient.AssetMetaResult meta;
        volatile CompletableFuture<GatewayClient.DiscordPostResult> discordResult;
        volatile boolean enabled = true;
        volatile int maxSeconds = 30;
        final VoicePublishService service;

        Harness() {
            this.meta =
                    GatewayClient.AssetMetaResult.ok(
                            stub.id.toString(), 4800, "audio/ogg", 12_000, 0L);
            this.discordResult =
                    CompletableFuture.completedFuture(
                            GatewayClient.DiscordPostResult.ok("https://discord.example/m/1", ATTACHMENT_URL));
            this.service =
                    new VoicePublishService(
                            assetId -> {
                                metaCalls.incrementAndGet();
                                return CompletableFuture.completedFuture(meta);
                            },
                            (assetId, caption) -> {
                                discordCalls.incrementAndGet();
                                return discordResult;
                            },
                            assets,
                            selfPosts,
                            new RateGate(1, 10_000),
                            () -> enabled,
                            broadcasts::add,
                            Runnable::run,
                            clock::get,
                            () -> maxSeconds);
        }

        String onlyBroadcastPlain() {
            assertEquals(1, broadcasts.size());
            return PlainTextComponentSerializer.plainText().serialize(broadcasts.get(0));
        }
    }

    @Test
    void successBroadcastsVoiceLineTracksSelfPostAndNotesOwnership() {
        Harness harness = new Harness();
        harness.service.publish(harness.stub.player, ASSET_ID);

        assertEquals("[ボイス] kantatest ▶ 0:12", harness.onlyBroadcastPlain());
        Component line = harness.broadcasts.get(0);
        assertEquals(
                "media voice show " + ASSET_ID,
                ((ClickEvent.Payload.Text) line.clickEvent().payload()).value());
        assertFalse(harness.onlyBroadcastPlain().contains(ATTACHMENT_URL));
        assertFalse(harness.onlyBroadcastPlain().contains("http"));

        assertEquals(List.of("ボイスメッセージを送信しました"), harness.stub.messages);
        assertFalse(harness.stub.messages.get(0).contains("http"));
        assertTrue(harness.selfPosts.hasRecentCaption("MC:kantatest"));
        assertTrue(harness.selfPosts.isRecentUrl(ATTACHMENT_URL));
        assertTrue(harness.assets.get(ASSET_ID).isPresent());
        assertEquals(harness.stub.id, harness.assets.get(ASSET_ID).orElseThrow().playerId());
        assertEquals(1, harness.discordCalls.get());
    }

    @Test
    void discordFailureStillBroadcastsToMcAndNotifiesSenderWithoutUrl() {
        Harness harness = new Harness();
        harness.discordResult =
                CompletableFuture.completedFuture(
                        GatewayClient.DiscordPostResult.fail("DISCORD_DISABLED", "detail"));
        harness.service.publish(harness.stub.player, ASSET_ID);

        assertEquals("[ボイス] kantatest ▶ 0:12", harness.onlyBroadcastPlain());
        assertEquals(1, harness.stub.messages.size());
        String notice = harness.stub.messages.get(0);
        assertTrue(notice.contains("MC に配信しました"));
        assertTrue(notice.contains("DISCORD_DISABLED"));
        assertFalse(notice.contains("http"));
        assertFalse(harness.selfPosts.isRecentUrl(ATTACHMENT_URL));
        assertTrue(harness.assets.get(ASSET_ID).isPresent());
    }

    @Test
    void discordExceptionStillBroadcastsToMc() {
        Harness harness = new Harness();
        harness.discordResult = CompletableFuture.failedFuture(new RuntimeException("boom"));
        harness.service.publish(harness.stub.player, ASSET_ID);

        assertEquals("[ボイス] kantatest ▶ 0:12", harness.onlyBroadcastPlain());
        assertTrue(harness.stub.messages.get(0).contains("MC に配信しました"));
        assertTrue(harness.stub.messages.get(0).contains("IO"));
    }

    @Test
    void nonOwnerWrongMimeExpiredAndUnknownAreRejectedWithoutBroadcast() {
        Harness notOwner = new Harness();
        notOwner.meta =
                GatewayClient.AssetMetaResult.ok(
                        UUID.randomUUID().toString(), 4800, "audio/ogg", 12_000, 0L);
        notOwner.service.publish(notOwner.stub.player, ASSET_ID);
        assertTrue(notOwner.broadcasts.isEmpty());
        assertEquals(0, notOwner.discordCalls.get());
        assertEquals(
                List.of("このボイスメッセージの所有者ではありません"), notOwner.stub.messages);
        assertTrue(notOwner.assets.get(ASSET_ID).isEmpty());

        Harness wrongMime = new Harness();
        wrongMime.meta =
                GatewayClient.AssetMetaResult.ok(wrongMime.stub.id.toString(), 4800, "image/png", 0, 0L);
        wrongMime.service.publish(wrongMime.stub.player, ASSET_ID);
        assertTrue(wrongMime.broadcasts.isEmpty());
        assertEquals(0, wrongMime.discordCalls.get());
        assertEquals(List.of("ボイスメッセージではありません"), wrongMime.stub.messages);

        Harness expired = new Harness();
        expired.meta = GatewayClient.AssetMetaResult.fail("ASSET_EXPIRED");
        expired.service.publish(expired.stub.player, ASSET_ID);
        assertTrue(expired.broadcasts.isEmpty());
        assertEquals(List.of("ボイスメッセージは期限切れです"), expired.stub.messages);

        Harness unknown = new Harness();
        unknown.meta = GatewayClient.AssetMetaResult.fail("UNKNOWN_ASSET");
        unknown.service.publish(unknown.stub.player, ASSET_ID);
        assertTrue(unknown.broadcasts.isEmpty());
        assertEquals(List.of("不明なボイスメッセージ"), unknown.stub.messages);
    }

    @Test
    void metaExpiryTimestampIsRejected() {
        Harness harness = new Harness();
        harness.meta =
                GatewayClient.AssetMetaResult.ok(
                        harness.stub.id.toString(),
                        4800,
                        "audio/ogg",
                        12_000,
                        harness.clock.get() / 1000L - 1);
        harness.service.publish(harness.stub.player, ASSET_ID);
        assertTrue(harness.broadcasts.isEmpty());
        assertEquals(List.of("ボイスメッセージは期限切れです"), harness.stub.messages);
    }

    @Test
    void perPlayerCooldownBlocksSecondPublishUntilWindowPasses() {
        Harness harness = new Harness();
        harness.service.publish(harness.stub.player, ASSET_ID);
        assertEquals(1, harness.broadcasts.size());
        assertEquals(1, harness.metaCalls.get());

        harness.clock.addAndGet(1_000L);
        harness.service.publish(harness.stub.player, ASSET_ID);
        assertEquals(1, harness.broadcasts.size(), "cooldown must suppress second broadcast");
        assertEquals(1, harness.metaCalls.get(), "cooldown must short-circuit before gateway meta");
        assertTrue(
                harness.stub.messages.get(harness.stub.messages.size() - 1).contains("間隔が短すぎます"));

        harness.clock.addAndGet(10_001L);
        harness.service.publish(harness.stub.player, ASSET_ID);
        assertEquals(2, harness.broadcasts.size());
        assertEquals(2, harness.metaCalls.get());
    }

    @Test
    void disabledVoiceBadIdAndGatewayOutageDoNotBroadcast() {
        Harness disabled = new Harness();
        disabled.enabled = false;
        disabled.service.publish(disabled.stub.player, ASSET_ID);
        assertTrue(disabled.broadcasts.isEmpty());
        assertEquals(0, disabled.metaCalls.get());
        assertEquals(List.of("ボイスメッセージは無効です"), disabled.stub.messages);

        Harness badId = new Harness();
        badId.service.publish(badId.stub.player, "nope");
        assertTrue(badId.broadcasts.isEmpty());
        assertEquals(0, badId.metaCalls.get());
        assertEquals(List.of("assetId が不正"), badId.stub.messages);

        Harness outage = new Harness();
        outage.meta = GatewayClient.AssetMetaResult.fail("IO");
        outage.service.publish(outage.stub.player, ASSET_ID);
        assertTrue(outage.broadcasts.isEmpty());
        assertEquals(List.of("ボイスを確認できません（IO）"), outage.stub.messages);
    }

    @Test
    void tooLongPublishIsRejectedWithoutBroadcastOrDiscordPost() {
        Harness harness = new Harness();
        harness.meta =
                GatewayClient.AssetMetaResult.ok(
                        harness.stub.id.toString(), 4800, "audio/ogg", 30_501, 0L);
        harness.service.publish(harness.stub.player, ASSET_ID);
        assertTrue(harness.broadcasts.isEmpty());
        assertEquals(0, harness.discordCalls.get());
        assertEquals(
                List.of("ボイスメッセージが長すぎます（最大 30 秒）"), harness.stub.messages);
        assertTrue(harness.assets.get(ASSET_ID).isEmpty());
    }

    @Test
    void durationBoundaryAtThirtySecondsAndThirtyPointFiveSecondsIsAccepted() {
        Harness at30 = new Harness();
        at30.meta =
                GatewayClient.AssetMetaResult.ok(at30.stub.id.toString(), 4800, "audio/ogg", 30_000, 0L);
        at30.service.publish(at30.stub.player, ASSET_ID);
        assertEquals("[ボイス] kantatest ▶ 0:30", at30.onlyBroadcastPlain());

        Harness at305 = new Harness();
        at305.meta =
                GatewayClient.AssetMetaResult.ok(
                        at305.stub.id.toString(), 4800, "audio/ogg", 30_500, 0L);
        at305.service.publish(at305.stub.player, ASSET_ID);
        assertEquals("[ボイス] kantatest ▶ 0:30", at305.onlyBroadcastPlain());
    }

    @Test
    void oversizedPublishIsRejectedAndExactSizeBoundaryIsAccepted() {
        Harness tooBig = new Harness();
        tooBig.meta =
                GatewayClient.AssetMetaResult.ok(
                        tooBig.stub.id.toString(), 512 * 1024 + 1, "audio/ogg", 12_000, 0L);
        tooBig.service.publish(tooBig.stub.player, ASSET_ID);
        assertTrue(tooBig.broadcasts.isEmpty());
        assertEquals(0, tooBig.discordCalls.get());
        assertEquals(
                List.of("ボイスメッセージが大きすぎます（最大 512 KiB）"), tooBig.stub.messages);
        assertTrue(tooBig.assets.get(ASSET_ID).isEmpty());

        Harness exact = new Harness();
        exact.meta =
                GatewayClient.AssetMetaResult.ok(
                        exact.stub.id.toString(), 512 * 1024, "audio/ogg", 12_000, 0L);
        exact.service.publish(exact.stub.player, ASSET_ID);
        assertEquals("[ボイス] kantatest ▶ 0:12", exact.onlyBroadcastPlain());
    }

    @Test
    void configuredMaxSecondsTightensTheDurationLimit() {
        Harness tooLong = new Harness();
        tooLong.maxSeconds = 5;
        tooLong.meta =
                GatewayClient.AssetMetaResult.ok(
                        tooLong.stub.id.toString(), 4800, "audio/ogg", 5_501, 0L);
        tooLong.service.publish(tooLong.stub.player, ASSET_ID);
        assertTrue(tooLong.broadcasts.isEmpty());
        assertEquals(
                List.of("ボイスメッセージが長すぎます（最大 5 秒）"), tooLong.stub.messages);

        Harness atLimit = new Harness();
        atLimit.maxSeconds = 5;
        atLimit.meta =
                GatewayClient.AssetMetaResult.ok(
                        atLimit.stub.id.toString(), 4800, "audio/ogg", 5_500, 0L);
        atLimit.service.publish(atLimit.stub.player, ASSET_ID);
        assertEquals("[ボイス] kantatest ▶ 0:05", atLimit.onlyBroadcastPlain());
    }

    @Test
    void zeroDurationRendersZeroTime() {
        Harness harness = new Harness();
        harness.meta =
                GatewayClient.AssetMetaResult.ok(harness.stub.id.toString(), 10, "audio/ogg", 0, 0L);
        harness.service.publish(harness.stub.player, ASSET_ID);
        assertEquals("[ボイス] kantatest ▶ 0:00", harness.onlyBroadcastPlain());
    }
}
