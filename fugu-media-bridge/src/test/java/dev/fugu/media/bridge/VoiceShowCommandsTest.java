package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class VoiceShowCommandsTest {
    private static final String ASSET_ID = "11111111-1111-4111-8111-111111111111";

    /** Recorded interactions with a stubbed player. */
    private static final class Stub {
        final UUID id = UUID.randomUUID();
        final List<Component> messages = new ArrayList<>();
        final List<String> channels = new ArrayList<>();
        final List<byte[]> payloads = new ArrayList<>();
        final Player player;

        Stub(Set<String> listening) {
            this.player =
                    (Player)
                            Proxy.newProxyInstance(
                                    VoiceShowCommandsTest.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getUniqueId" -> id;
                                                case "isOnline" -> true;
                                                case "getName" -> "kantatest";
                                                case "getListeningPluginChannels" -> listening;
                                                case "sendMessage" -> {
                                                    if (args != null && args.length > 0) {
                                                        if (args[0] instanceof Component c) {
                                                            messages.add(c);
                                                        } else if (args[0] instanceof String s) {
                                                            messages.add(Component.text(s));
                                                        }
                                                    }
                                                    yield null;
                                                }
                                                case "sendPluginMessage" -> {
                                                    if (args != null && args.length >= 3) {
                                                        if (args[1] instanceof String ch) {
                                                            channels.add(ch);
                                                        }
                                                        if (args[2] instanceof byte[] p) {
                                                            payloads.add(p);
                                                        }
                                                    }
                                                    yield null;
                                                }
                                                default -> method.getReturnType() == boolean.class
                                                        ? false
                                                        : null;
                                            });
        }

        List<String> plainMessages() {
            return messages.stream()
                    .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                    .toList();
        }
    }

    private static VoiceShowCommands commands(
            java.util.function.BiFunction<String, String, CompletableFuture<GatewayClient.ReadGrant>> mint,
            AtomicInteger mintCalls) {
        return new VoiceShowCommands(
                null,
                null,
                "https://media.example.com",
                (assetId, sub) -> {
                    mintCalls.incrementAndGet();
                    return mint.apply(assetId, sub);
                },
                Runnable::run,
                () -> true);
    }

    @Test
    void modPlayerReceivesVoiceOfferFrameWithDuration() {
        Stub stub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        AtomicInteger mintCalls = new AtomicInteger();
        VoiceShowCommands cmds =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(
                                                assetId, "audio/ogg", 4800, "read-tok", 12_000)),
                        mintCalls);
        cmds.show(stub.player, ASSET_ID);

        assertEquals(1, mintCalls.get());
        assertEquals(List.of(VoiceOfferFrame.CHANNEL), stub.channels);
        assertEquals(1, stub.payloads.size());
        VoiceOfferFrame.Offer sent = VoiceOfferFrame.decode(stub.payloads.get(0));
        assertEquals(ASSET_ID, sent.assetId());
        assertEquals("audio/ogg", sent.mime());
        assertEquals(4800, sent.byteLength());
        assertEquals(12_000, sent.durationMs());
        assertEquals("read-tok", sent.readToken());
        assertEquals("https://media.example.com", sent.gatewayUrl());
        assertTrue(stub.plainMessages().isEmpty(), "success is silent (client shows playback UI)");
    }

    @Test
    void nonModPlayerGetsHonestNoticeAndNoTokenIsMinted() {
        Stub stub = new Stub(Set.of());
        AtomicInteger mintCalls = new AtomicInteger();
        VoiceShowCommands cmds =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(assetId, "audio/ogg", 1, "tok", 1)),
                        mintCalls);
        cmds.show(stub.player, ASSET_ID);

        assertEquals(0, mintCalls.get());
        assertTrue(stub.channels.isEmpty());
        assertEquals(1, stub.messages.size());
        assertTrue(stub.plainMessages().get(0).contains("Fugu Companion が必要です"));
    }

    @Test
    void expiredAndUnknownAssetsHaveDedicatedMessages() {
        VoiceShowCommands expired =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.fail("ASSET_EXPIRED")),
                        new AtomicInteger());
        Stub expiredStub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        expired.show(expiredStub.player, ASSET_ID);
        assertEquals(List.of("ボイスメッセージは期限切れです"), expiredStub.plainMessages());
        assertTrue(expiredStub.channels.isEmpty());

        VoiceShowCommands unknown =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.fail("UNKNOWN_ASSET")),
                        new AtomicInteger());
        Stub unknownStub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        unknown.show(unknownStub.player, ASSET_ID);
        assertEquals(List.of("不明なボイスメッセージ"), unknownStub.plainMessages());
        assertTrue(unknownStub.channels.isEmpty());
    }

    @Test
    void nonOggMimeIsNotOfferedEvenThoughTokenWasMinted() {
        AtomicInteger mintCalls = new AtomicInteger();
        VoiceShowCommands cmds =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(
                                                assetId, "audio/mpeg", 4800, "read-tok", 12_000)),
                        mintCalls);
        Stub stub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        cmds.show(stub.player, ASSET_ID);
        assertEquals(1, mintCalls.get(), "read token is minted (and consumed) before the mime gate");
        assertTrue(stub.channels.isEmpty());
        assertTrue(stub.payloads.isEmpty());
        assertEquals(List.of("再生できません（BAD_MIME）"), stub.plainMessages());

        VoiceShowCommands imageMime =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(
                                                assetId, "image/png", 4800, "read-tok", 1)),
                        new AtomicInteger());
        Stub imageStub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        imageMime.show(imageStub.player, ASSET_ID);
        assertTrue(imageStub.channels.isEmpty());
        assertEquals(List.of("再生できません（BAD_MIME）"), imageStub.plainMessages());
    }

    @Test
    void blankMimeDefaultsToOggAndUppercaseOggIsNormalized() {
        VoiceShowCommands blank =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(assetId, null, 4800, "tok", 1_000)),
                        new AtomicInteger());
        Stub blankStub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        blank.show(blankStub.player, ASSET_ID);
        assertEquals(List.of(VoiceOfferFrame.CHANNEL), blankStub.channels);
        assertEquals("audio/ogg", VoiceOfferFrame.decode(blankStub.payloads.get(0)).mime());

        VoiceShowCommands upper =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(
                                                assetId, " AUDIO/OGG ", 4800, "tok", 1_000)),
                        new AtomicInteger());
        Stub upperStub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        upper.show(upperStub.player, ASSET_ID);
        assertEquals(List.of(VoiceOfferFrame.CHANNEL), upperStub.channels);
        assertEquals("audio/ogg", VoiceOfferFrame.decode(upperStub.payloads.get(0)).mime());
    }

    @Test
    void otherFailuresShowSafeCodeOnly() {
        VoiceShowCommands cmds =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.fail("QUOTA")),
                        new AtomicInteger());
        Stub stub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        cmds.show(stub.player, ASSET_ID);
        assertEquals(List.of("再生できません（QUOTA）"), stub.plainMessages());
        assertTrue(stub.channels.isEmpty());

        VoiceShowCommands failing =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.failedFuture(new RuntimeException("https://secret.example/x")),
                        new AtomicInteger());
        Stub failingStub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        failing.show(failingStub.player, ASSET_ID);
        assertEquals(List.of("再生できません（IO）"), failingStub.plainMessages());
    }

    @Test
    void badAssetIdAndDisabledVoiceDoNotMint() {
        AtomicInteger mintCalls = new AtomicInteger();
        VoiceShowCommands cmds =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(assetId, "audio/ogg", 1, "tok", 1)),
                        mintCalls);
        Stub stub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        cmds.show(stub.player, "not-a-uuid");
        assertEquals(List.of("ボイス id が不正"), stub.plainMessages());
        assertEquals(0, mintCalls.get());

        VoiceShowCommands disabled =
                new VoiceShowCommands(
                        null,
                        null,
                        "https://media.example.com",
                        (assetId, sub) -> {
                            mintCalls.incrementAndGet();
                            return CompletableFuture.completedFuture(
                                    GatewayClient.ReadGrant.ok(assetId, "audio/ogg", 1, "tok", 1));
                        },
                        Runnable::run,
                        () -> false);
        Stub disabledStub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        disabled.show(disabledStub.player, ASSET_ID);
        assertEquals(List.of("ボイスメッセージは無効です"), disabledStub.plainMessages());
        assertEquals(0, mintCalls.get());
    }

    @Test
    void fourthRapidShowIsRateLimited() {
        Stub stub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        AtomicInteger mintCalls = new AtomicInteger();
        VoiceShowCommands cmds =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(assetId, "audio/ogg", 1, "tok", 1)),
                        mintCalls);
        for (int i = 0; i < 4; i++) {
            cmds.show(stub.player, ASSET_ID);
        }
        assertEquals(3, mintCalls.get());
        assertEquals(List.of("ボイスの再生が多すぎます"), stub.plainMessages());
        assertFalse(stub.channels.isEmpty());
    }

    @Test
    void oversizedTokenFailsFrameWithoutSecretsInChat() {
        Stub stub = new Stub(Set.of(VoiceOfferFrame.CHANNEL));
        VoiceShowCommands cmds =
                commands(
                        (assetId, sub) ->
                                CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(
                                                assetId, "audio/ogg", 1, "x".repeat(3000), 1)),
                        new AtomicInteger());
        cmds.show(stub.player, ASSET_ID);
        assertEquals(List.of("再生できません（FRAME）"), stub.plainMessages());
        assertTrue(stub.channels.isEmpty());
    }
}
