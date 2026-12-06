package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class ImageShowCommandsFallbackTest {
    private static final String ASSET_ID = "11111111-1111-4111-8111-111111111111";

    private static Player stubPlayer(
            UUID uid, Set<String> listeningChannels, List<Component> componentMessages, List<String> sentPluginChannels) {
        return (Player) Proxy.newProxyInstance(
                ImageShowCommandsFallbackTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) ->
                        switch (method.getName()) {
                            case "getUniqueId" -> uid;
                            case "isOnline" -> true;
                            case "getListeningPluginChannels" -> listeningChannels;
                            case "sendMessage" -> {
                                if (args != null && args.length > 0) {
                                    if (args[0] instanceof Component c) {
                                        componentMessages.add(c);
                                    } else if (args[0] instanceof String s) {
                                        componentMessages.add(Component.text(s));
                                    }
                                }
                                yield null;
                            }
                            case "sendPluginMessage" -> {
                                if (args != null && args.length >= 2 && args[1] instanceof String ch) {
                                    sentPluginChannels.add(ch);
                                }
                                yield null;
                            }
                            default -> method.getReturnType() == boolean.class ? false : null;
                        });
    }

    @Test
    void nonModPlayerWithPublicGatewayMintsTokenAndGetsClickableViewLink() {
        List<Component> messages = new ArrayList<>();
        List<String> channels = new ArrayList<>();
        Player nonMod = stubPlayer(UUID.randomUUID(), Set.of(), messages, channels);
        AtomicInteger mintCalls = new AtomicInteger();

        ImageShowCommands cmds =
                new ImageShowCommands(
                        null,
                        null,
                        "https://media.example.com/",
                        (assetId, sub) -> {
                            mintCalls.incrementAndGet();
                            return CompletableFuture.completedFuture(
                                    GatewayClient.ReadGrant.ok(assetId, "image/png", 123, "tok+1/2=3"));
                        },
                        Runnable::run);
        cmds.show(nonMod, ASSET_ID);

        assertEquals(1, mintCalls.get());
        assertTrue(channels.isEmpty(), "Non-MOD client must not receive fugu:media_offer frame");
        assertEquals(1, messages.size());
        Component msg = messages.get(0);
        String plain = PlainTextComponentSerializer.plainText().serialize(msg);
        String expectedUrl = "https://media.example.com/v1/view/" + ASSET_ID + "?t=tok%2B1%2F2%3D3";
        assertTrue(plain.contains("Companion MOD 未導入のためチャット内プレビューは表示できません。ブラウザで開く: " + expectedUrl));
        assertFalse(plain.contains("/bytes"));
        assertFalse(plain.contains("更新してください"));
        ClickEvent click = msg.clickEvent();
        assertNotNull(click);
        assertEquals(ClickEvent.Action.OPEN_URL, click.action());
        assertEquals(expectedUrl, ((ClickEvent.Payload.Text) click.payload()).value());
    }

    @Test
    void nonModPlayerFallsBackWithoutLinkWhenMintFailsOrExceptions() {
        List<Component> messages = new ArrayList<>();
        List<String> channels = new ArrayList<>();
        Player nonMod = stubPlayer(UUID.randomUUID(), Set.of(), messages, channels);

        ImageShowCommands failGrant =
                new ImageShowCommands(
                        null,
                        null,
                        "https://media.example.com",
                        (assetId, sub) -> CompletableFuture.completedFuture(GatewayClient.ReadGrant.fail("UNKNOWN_ASSET")),
                        Runnable::run);
        failGrant.show(nonMod, ASSET_ID);

        ImageShowCommands failedFuture =
                new ImageShowCommands(
                        null,
                        null,
                        "https://media.example.com",
                        (assetId, sub) -> CompletableFuture.failedFuture(new RuntimeException("boom")),
                        Runnable::run);
        failedFuture.show(nonMod, ASSET_ID);

        assertTrue(channels.isEmpty());
        assertEquals(2, messages.size());
        for (Component msg : messages) {
            assertEquals("チャット内画像プレビューには Companion MOD が必要です", PlainTextComponentSerializer.plainText().serialize(msg));
            assertEquals(null, msg.clickEvent());
        }
    }

    @Test
    void nonModPlayerWithoutSafePublicGatewayDoesNotMintAndGetsHonestNotice() {
        for (String unsafeUrl : List.of("http://127.0.0.1:8787", "http://LOCALHOST.:8787", "http://[::ffff:127.0.0.1]:8787")) {
            List<Component> messages = new ArrayList<>();
            List<String> channels = new ArrayList<>();
            Player nonMod = stubPlayer(UUID.randomUUID(), Set.of(), messages, channels);
            AtomicInteger mintCalls = new AtomicInteger();

            ImageShowCommands cmds =
                    new ImageShowCommands(
                            null,
                            null,
                            unsafeUrl,
                            (assetId, sub) -> {
                                mintCalls.incrementAndGet();
                                return CompletableFuture.completedFuture(
                                        GatewayClient.ReadGrant.ok(assetId, "image/png", 123, "tok"));
                            },
                            Runnable::run);
            cmds.show(nonMod, ASSET_ID);

            assertEquals(0, mintCalls.get(), "Must not mint token when public gateway URL is unsafe: " + unsafeUrl);
            assertTrue(channels.isEmpty());
            assertEquals(1, messages.size());
            assertEquals(
                    "チャット内画像プレビューには Companion MOD が必要です",
                    PlainTextComponentSerializer.plainText().serialize(messages.get(0)));
        }
    }

    @Test
    void nonModDeliverWithBlankTokenFallsBackHonestly() {
        List<Component> messages = new ArrayList<>();
        List<String> channels = new ArrayList<>();
        Player nonMod = stubPlayer(UUID.randomUUID(), Set.of(), messages, channels);

        ImageShowCommands cmds =
                new ImageShowCommands(null, null, "https://media.example.com", null, Runnable::run);
        cmds.deliver(nonMod, GatewayClient.ReadGrant.ok(ASSET_ID, "image/png", 123, "   "));

        assertTrue(channels.isEmpty());
        assertEquals(1, messages.size());
        assertEquals(
                "チャット内画像プレビューには Companion MOD が必要です",
                PlainTextComponentSerializer.plainText().serialize(messages.get(0)));
    }

    @Test
    void modPlayerStillReceivesMediaOfferPluginMessage() {
        List<Component> messages = new ArrayList<>();
        List<String> channels = new ArrayList<>();
        Player modPlayer = stubPlayer(UUID.randomUUID(), Set.of(MediaOfferFrame.CHANNEL), messages, channels);

        ImageShowCommands cmds =
                new ImageShowCommands(null, null, "https://media.example.com", null, Runnable::run);
        cmds.deliver(modPlayer, GatewayClient.ReadGrant.ok(ASSET_ID, "image/png", 123, "read-tok"));

        assertEquals(List.of(MediaOfferFrame.CHANNEL), channels);
        assertEquals(1, messages.size());
        String plain = PlainTextComponentSerializer.plainText().serialize(messages.get(0));
        assertTrue(plain.contains("表示を送りました"));
    }
}
