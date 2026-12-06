package dev.fugu.paper.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.pack.PackEntry;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** LAN-safe delivery and duplicate-suppression for the shared pack coordinator (B-134). */
class CoreResourcePackCoordinatorTest {
    private static final UUID PLAYER = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    /** Second player so a local re-check is not swallowed by the per-player SHA-1 memory. */
    private static final UUID LOCAL_PLAYER =
            UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-ffffffffffff");
    private static final InetAddress EXTERNAL = address("203.0.113.9");
    private static final InetAddress LOCAL = address("192.168.11.5");

    private record Sent(UUID id, String url, byte[] sha1, String prompt, boolean required) {}

    private static final class Recorder implements CoreResourcePackCoordinator.PackSender {
        final List<Sent> sent = new ArrayList<>();

        @Override
        public void addResourcePack(
                UUID id, String url, byte[] sha1, String prompt, boolean required) {
            sent.add(new Sent(id, url, sha1, prompt, required));
        }
    }

    private static InetAddress address(String text) {
        try {
            return InetAddress.getByName(text);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static PackEntry pack(String key, String publicUrl, String lanUrl, byte... sha) {
        return pack(key, publicUrl, lanUrl, false, sha);
    }

    private static PackEntry pack(
            String key, String publicUrl, String lanUrl, boolean required, byte... sha) {
        return new PackEntry(
                UUID.nameUUIDFromBytes(key.getBytes()),
                key,
                "角笛カスタム音",
                "角笛の音",
                publicUrl,
                lanUrl,
                sha,
                required);
    }

    @Test
    void outsidePlayerNeverReceivesLanUrl() {
        CoreResourcePackCoordinator coordinator =
                new CoreResourcePackCoordinator(Logger.getLogger("pack-test"));
        coordinator.register(pack("soundboard", "", "http://192.168.11.10:8167/FuguSoundboardPack.zip", (byte) 1));

        Recorder recorder = new Recorder();
        assertEquals(List.of(), coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertTrue(recorder.sent.isEmpty(), "a LAN URL must never be sent outside");

        // The same pack still reaches the local player.
        assertEquals(List.of("soundboard"), coordinator.apply(PLAYER, LOCAL, recorder));
        assertEquals(1, recorder.sent.size());
        assertEquals("http://192.168.11.10:8167/FuguSoundboardPack.zip", recorder.sent.get(0).url());
    }

    @Test
    void lanLookingPublicUrlIsAlsoBlockedForOutsidePlayers() {
        CoreResourcePackCoordinator coordinator =
                new CoreResourcePackCoordinator(Logger.getLogger("pack-test"));
        coordinator.register(pack("gacha_tickets", "http://10.0.0.4:8165/pack.zip", "", (byte) 2));

        Recorder recorder = new Recorder();
        assertEquals(List.of(), coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertTrue(recorder.sent.isEmpty());
    }

    @Test
    void publicUrlReachesEveryoneAndUsesTheUnifiedPrompt() {
        CoreResourcePackCoordinator coordinator =
                new CoreResourcePackCoordinator(Logger.getLogger("pack-test"));
        coordinator.register(
                pack(
                        "hunt_models",
                        "https://media.knt5.com/nikillum.zip",
                        "http://192.168.11.10:8166/nikillum.zip",
                        (byte) 3));

        Recorder outside = new Recorder();
        assertEquals(List.of("hunt_models"), coordinator.apply(PLAYER, EXTERNAL, outside));
        assertEquals("https://media.knt5.com/nikillum.zip", outside.sent.get(0).url());
        assertEquals(CoreResourcePackCoordinator.PROMPT, outside.sent.get(0).prompt());
        assertFalse(outside.sent.get(0).required());
        assertTrue(
                CoreResourcePackCoordinator.PROMPT.contains("ガチャ券")
                        && CoreResourcePackCoordinator.PROMPT.contains("角笛")
                        && CoreResourcePackCoordinator.PROMPT.contains("ハント"),
                "the prompt must explain all three pack families at once");
        assertTrue(
                CoreResourcePackCoordinator.PROMPT.contains("任意"),
                "the prompt must say the pack is optional");

        Recorder inside = new Recorder();   
        assertEquals(List.of("hunt_models"), coordinator.apply(LOCAL_PLAYER, LOCAL, inside));
        assertEquals("https://media.knt5.com/nikillum.zip", inside.sent.get(0).url());
    }

    @Test
    void requiredPackUsesMandatoryPromptInsteadOfOptionalMessage() {
        CoreResourcePackCoordinator coordinator =
                new CoreResourcePackCoordinator(Logger.getLogger("pack-test"));
        coordinator.register(
                pack("required_pack", "https://media.knt5.com/req.zip", "", true, (byte) 10));
        coordinator.register(
                pack("optional_pack", "https://media.knt5.com/opt.zip", "", false, (byte) 11));

        Recorder recorder = new Recorder();
        assertEquals(
                List.of("required_pack", "optional_pack"),
                coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertEquals(2, recorder.sent.size());

        Sent req = recorder.sent.get(0);
        assertTrue(req.required());
        assertEquals(CoreResourcePackCoordinator.REQUIRED_PROMPT, req.prompt());
        assertTrue(req.prompt().contains("必須"));
        assertTrue(req.prompt().contains("適用が必要"));
        assertFalse(req.prompt().contains("任意"));
        assertFalse(req.prompt().contains("拒否しても遊べます"));

        Sent opt = recorder.sent.get(1);
        assertFalse(opt.required());
        assertEquals(CoreResourcePackCoordinator.PROMPT, opt.prompt());
    }

    @Test
    void sameSha1IsNeverResentWhenUrlUnchangedButIsResentWhenUrlChanges() {
        CoreResourcePackCoordinator coordinator =
                new CoreResourcePackCoordinator(Logger.getLogger("pack-test"));
        coordinator.register(pack("gacha_tickets", "https://media.knt5.com/gacha-v1.zip", "", (byte) 4));

        Recorder recorder = new Recorder();
        assertEquals(List.of("gacha_tickets"), coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertEquals(List.of(), coordinator.apply(PLAYER, EXTERNAL, recorder), "no duplicate resend");
        assertEquals(1, recorder.sent.size());

        // Re-register with the exact same SHA-1 but a new public URL.
        coordinator.register(pack("gacha_tickets", "https://media.knt5.com/gacha-v2.zip", "", (byte) 4));
        assertEquals(List.of("gacha_tickets"), coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertEquals(2, recorder.sent.size());
        assertEquals("https://media.knt5.com/gacha-v2.zip", recorder.sent.get(1).url());
        assertEquals(4, recorder.sent.get(1).sha1()[0]);

        // Re-register with a new SHA-1.
        coordinator.register(pack("gacha_tickets", "https://media.knt5.com/gacha-v2.zip", "", (byte) 5));
        assertEquals(List.of("gacha_tickets"), coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertEquals(3, recorder.sent.size());
        assertEquals(5, recorder.sent.get(2).sha1()[0]);
    }

    @Test
    void quitClearsTheSentMemory() {
        CoreResourcePackCoordinator coordinator =
                new CoreResourcePackCoordinator(Logger.getLogger("pack-test"));
        coordinator.register(pack("soundboard", "https://media.knt5.com/sound.zip", "", (byte) 6));

        Recorder recorder = new Recorder();
        assertEquals(List.of("soundboard"), coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertEquals(List.of(), coordinator.apply(PLAYER, EXTERNAL, recorder));

        coordinator.forget(PLAYER);
        assertEquals(List.of("soundboard"), coordinator.apply(PLAYER, EXTERNAL, recorder));
    }

    @Test
    void unregisterStopsDeliveryAndOnlyMissingPacksAreSent() {
        CoreResourcePackCoordinator coordinator =
                new CoreResourcePackCoordinator(Logger.getLogger("pack-test"));
        coordinator.register(pack("gacha_tickets", "https://media.knt5.com/gacha.zip", "", (byte) 7));
        coordinator.register(pack("soundboard", "https://media.knt5.com/sound.zip", "", (byte) 8));

        Recorder recorder = new Recorder();
        assertEquals(List.of("gacha_tickets", "soundboard"), coordinator.apply(PLAYER, EXTERNAL, recorder));

        coordinator.unregister("gacha_tickets");
        coordinator.register(pack("soundboard", "https://media.knt5.com/sound.zip", "", (byte) 9));
        assertEquals(List.of("soundboard"), coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertEquals(3, recorder.sent.size());
        assertEquals(1, coordinator.registered().size());
    }

    @Test
    void shouldSendRequiresShaAndUsableUrlAndTracksEffectiveUrl() {
        PackEntry lanOnly = pack("k", "", "http://192.168.1.2:1/p.zip", (byte) 1);
        assertFalse(CoreResourcePackCoordinator.shouldSend(lanOnly, false, null));
        assertTrue(CoreResourcePackCoordinator.shouldSend(lanOnly, true, null));
        assertFalse(
                CoreResourcePackCoordinator.shouldSend(
                        lanOnly,
                        true,
                        CoreResourcePackCoordinator.sentToken(lanOnly, "http://192.168.1.2:1/p.zip")));
        assertTrue(
                CoreResourcePackCoordinator.shouldSend(
                        lanOnly,
                        true,
                        CoreResourcePackCoordinator.sentToken(lanOnly, "http://192.168.1.2:9/p.zip")));
        PackEntry lanRequired = pack("k", "", "http://192.168.1.2:1/p.zip", true, (byte) 1);
        assertTrue(
                CoreResourcePackCoordinator.shouldSend(
                        lanRequired,
                        true,
                        CoreResourcePackCoordinator.sentToken(lanOnly, "http://192.168.1.2:1/p.zip")));
        assertFalse(
                CoreResourcePackCoordinator.shouldSend(
                        lanRequired,
                        true,
                        CoreResourcePackCoordinator.sentToken(lanRequired, "http://192.168.1.2:1/p.zip")));
        assertFalse(CoreResourcePackCoordinator.shouldSend(pack("k", "", "", (byte) 1), true, null));
        assertFalse(CoreResourcePackCoordinator.shouldSend(pack("k", "https://x.test/p.zip", ""), true, null));
    }

    @Test
    void requiredFlagChangeTriggersRefreshAndResendsWithMandatoryPrompt() {
        Recorder recorder = new Recorder();
        AtomicInteger refreshes = new AtomicInteger();
        AtomicReference<CoreResourcePackCoordinator> ref = new AtomicReference<>();
        CoreResourcePackCoordinator coordinator =
                new CoreResourcePackCoordinator(
                        Logger.getLogger("pack-test"),
                        () -> {
                            refreshes.incrementAndGet();
                            CoreResourcePackCoordinator c = ref.get();
                            if (c != null) {
                                c.apply(PLAYER, EXTERNAL, recorder);
                            }
                        });
        ref.set(coordinator);

        // 1. Player receives pack when required=false.
        coordinator.register(
                pack("soundboard", "https://media.knt5.com/sound.zip", "", false, (byte) 12));
        assertEquals(1, refreshes.get());
        assertEquals(1, recorder.sent.size());
        assertFalse(recorder.sent.get(0).required());
        assertEquals(CoreResourcePackCoordinator.PROMPT, recorder.sent.get(0).prompt());

        // 2. Re-registering same pack ID, same SHA-1, same URL with required=true triggers refreshOnline and resends.
        coordinator.register(
                pack("soundboard", "https://media.knt5.com/sound.zip", "", true, (byte) 12));
        assertEquals(2, refreshes.get());
        assertEquals(2, recorder.sent.size());
        assertTrue(recorder.sent.get(1).required());
        assertEquals(CoreResourcePackCoordinator.REQUIRED_PROMPT, recorder.sent.get(1).prompt());

        // 3. Re-registering again with identical required=true, SHA-1, URL does NOT resend.
        coordinator.register(
                pack("soundboard", "https://media.knt5.com/sound.zip", "", true, (byte) 12));
        assertEquals(2, refreshes.get());
        assertEquals(List.of(), coordinator.apply(PLAYER, EXTERNAL, recorder));
        assertEquals(2, recorder.sent.size());
    }
}
