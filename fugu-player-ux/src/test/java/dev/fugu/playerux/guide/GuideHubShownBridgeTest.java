package dev.fugu.playerux.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.playerux.onboarding.OnboardingWireCodec;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link GuideHubShownBridge}（onboarding 無効時のガイド専用 HUB_SHOWN 受信）の単体テスト。 */
class GuideHubShownBridgeTest {

    private static final Logger LOG = Logger.getLogger("GuideHubShownBridgeTest");

    private static final class FakePlayer implements java.lang.reflect.InvocationHandler {
        final UUID uuid = UUID.randomUUID();
        volatile boolean online = true;

        Player asPlayer() {
            return (Player)
                    Proxy.newProxyInstance(
                            Player.class.getClassLoader(), new Class<?>[] {Player.class}, this);
        }

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> uuid;
                case "isOnline" -> online;
                case "getName" -> "tester";
                default -> null;
            };
        }
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, String message) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(10L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                fail(message + " (interrupted while waiting)");
                return;
            }
        }
        fail(message);
    }

    private static GuideService newService(GuideStore store, List<String> awards) {
        return new GuideService(
                store,
                true,
                Runnable::run,
                (playerId, key) -> awards.add(playerId + ":" + key),
                (playerId, message) -> {},
                LOG);
    }

    @Test
    void hubShownMarksChapter1Menu(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        try {
            List<String> awards = Collections.synchronizedList(new ArrayList<>());
            GuideService service = newService(store, awards);
            GuideHubShownBridge bridge =
                    new GuideHubShownBridge(service, () -> true, Runnable::run, LOG);
            FakePlayer fake = new FakePlayer();

            bridge.onPluginMessageReceived(
                    OnboardingWireCodec.C2S_CHANNEL, fake.asPlayer(), OnboardingWireCodec.encodeHubShown());

            assertTrue(service.isDone(fake.uuid, AdventureGuideSteps.CH1_MENU));
            awaitCondition(
                    () -> awards.size() == 1, "ch1/menu criteria award was not delivered");
            assertEquals(List.of(fake.uuid + ":fugu:guide/ch1/menu"), awards);
        } finally {
            store.close();
        }
    }

    @Test
    void offThreadHubShownHopsToMainBeforeMarking(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        try {
            List<String> awards = Collections.synchronizedList(new ArrayList<>());
            GuideService service = newService(store, awards);
            AtomicBoolean primary = new AtomicBoolean(false);
            GuideHubShownBridge bridge =
                    new GuideHubShownBridge(
                            service,
                            primary::get,
                            task -> {
                                primary.set(true); // スケジューラがメインスレッドへ移した状態を模擬
                                task.run();
                            },
                            LOG);
            FakePlayer fake = new FakePlayer();

            bridge.onPluginMessageReceived(
                    OnboardingWireCodec.C2S_CHANNEL, fake.asPlayer(), OnboardingWireCodec.encodeHubShown());

            assertTrue(primary.get());
            assertTrue(service.isDone(fake.uuid, AdventureGuideSteps.CH1_MENU));
        } finally {
            store.close();
        }
    }

    @Test
    void nonHubShownWrongChannelOfflineAndInvalidPacketsAreIgnored(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        try {
            List<String> awards = Collections.synchronizedList(new ArrayList<>());
            GuideService service = newService(store, awards);
            GuideHubShownBridge bridge =
                    new GuideHubShownBridge(service, () -> true, Runnable::run, LOG);
            FakePlayer fake = new FakePlayer();
            Player player = fake.asPlayer();

            // 別タイプ（WELCOME_SHOWN）は記録しない。
            bridge.onPluginMessageReceived(
                    OnboardingWireCodec.C2S_CHANNEL,
                    player,
                    OnboardingWireCodec.encodeWelcomeShown());
            assertFalse(service.isDone(fake.uuid, AdventureGuideSteps.CH1_MENU));

            // チャネル違いは記録しない。
            bridge.onPluginMessageReceived(
                    "fugu:other_c2s", player, OnboardingWireCodec.encodeHubShown());
            assertFalse(service.isDone(fake.uuid, AdventureGuideSteps.CH1_MENU));

            // 不正パケットは例外なく無視する。
            bridge.onPluginMessageReceived(
                    OnboardingWireCodec.C2S_CHANNEL, player, new byte[] {1, 2, 3});
            bridge.onPluginMessageReceived(OnboardingWireCodec.C2S_CHANNEL, player, null);
            assertFalse(service.isDone(fake.uuid, AdventureGuideSteps.CH1_MENU));

            // オフライン中は記録しない。
            fake.online = false;
            bridge.onPluginMessageReceived(
                    OnboardingWireCodec.C2S_CHANNEL, player, OnboardingWireCodec.encodeHubShown());
            assertFalse(service.isDone(fake.uuid, AdventureGuideSteps.CH1_MENU));
            assertTrue(awards.isEmpty());
        } finally {
            store.close();
        }
    }

    @Test
    void startStopWithoutPluginAreSafeNoOps(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        try {
            GuideService service = newService(store, new ArrayList<>());
            GuideHubShownBridge bridge =
                    new GuideHubShownBridge(service, () -> true, Runnable::run, LOG);
            bridge.start();
            assertFalse(bridge.started());
            bridge.stop();
            assertFalse(bridge.started());
        } finally {
            store.close();
        }
    }
}
