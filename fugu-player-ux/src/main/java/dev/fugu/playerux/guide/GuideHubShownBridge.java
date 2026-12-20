package dev.fugu.playerux.guide;

import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.playerux.PluginTasks;
import dev.fugu.playerux.onboarding.OnboardingWireCodec;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * B-287 ガイド専用の軽量 HUB_SHOWN ブリッジ（チャネル {@code fugu:onboarding_c2s}）。
 *
 * <p>{@code onboarding.enabled=false} やオンボーディング初期化失敗時（{@code onboardingBridge == null}）
 * は、{@link dev.fugu.playerux.onboarding.OnboardingBukkitBridge} が存在せず HUB_SHOWN を受ける
 * リスナーがいなくなるため、その場合に限り本ブリッジを登録する。オンボーディング有効時は既存ブリッジ側の
 * フックが担当し、本ブリッジは登録しない（二重登録しない）。
 *
 * <p>{@link OnboardingWireCodec#decodeC2S(byte[])} で {@code TYPE_HUB_SHOWN} のときのみ
 * {@link GuideService#markStep(java.util.UUID, String)} へ {@code ch1/menu} を記録する。
 * メインスレッド hop・オンライン確認・例外隔離を行い、呼び出し元へ例外を投げない。
 */
public final class GuideHubShownBridge implements PluginMessageListener {

    /** メインスレッド判定ポート（本番は Bukkit、テストは差し替え可能）。 */
    @FunctionalInterface
    public interface PrimaryThreadChecker {
        boolean isPrimaryThread();
    }

    /** メインスレッドへのディスパッチ（本番は {@link PluginTasks#runSync}、テストはインライン実行）。 */
    @FunctionalInterface
    public interface SyncRunner {
        void run(Runnable task);
    }

    private final JavaPlugin plugin; // null はテスト専用コンストラクタのみ
    private final GuideService guideService;
    private final Logger logger;
    private final PrimaryThreadChecker primaryChecker;
    private final SyncRunner syncRunner;
    private boolean started;

    public GuideHubShownBridge(JavaPlugin plugin, GuideService guideService) {
        this(
                plugin,
                guideService,
                plugin == null ? Logger.getLogger(GuideHubShownBridge.class.getName()) : plugin.getLogger(),
                () -> Bukkit.isPrimaryThread(),
                task -> PluginTasks.runSync(plugin, task));
    }

    /** テスト専用: Messenger 登録なし・スレッド判定/ディスパッチ差し替え可能。 */
    public GuideHubShownBridge(
            GuideService guideService,
            PrimaryThreadChecker primaryChecker,
            SyncRunner syncRunner,
            Logger logger) {
        this(null, guideService, logger, primaryChecker, syncRunner);
    }

    private GuideHubShownBridge(
            JavaPlugin plugin,
            GuideService guideService,
            Logger logger,
            PrimaryThreadChecker primaryChecker,
            SyncRunner syncRunner) {
        this.plugin = plugin;
        this.guideService = guideService;
        this.logger = logger == null ? Logger.getLogger(GuideHubShownBridge.class.getName()) : logger;
        this.primaryChecker = primaryChecker == null ? () -> true : primaryChecker;
        this.syncRunner = syncRunner == null ? Runnable::run : syncRunner;
    }

    public synchronized void start() {
        if (started || plugin == null) {
            return;
        }
        try {
            plugin.getServer()
                    .getMessenger()
                    .registerIncomingPluginChannel(plugin, OnboardingWireCodec.C2S_CHANNEL, this);
            started = true;
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.WARNING, "B-287 guide HUB_SHOWN channel registration failed", ex);
        }
    }

    public synchronized void stop() {
        if (!started || plugin == null) {
            return;
        }
        try {
            plugin.getServer()
                    .getMessenger()
                    .unregisterIncomingPluginChannel(plugin, OnboardingWireCodec.C2S_CHANNEL, this);
        } catch (RuntimeException | LinkageError ignored) {
        } finally {
            started = false;
        }
    }

    synchronized boolean started() {
        return started;
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        try {
            if (!OnboardingWireCodec.C2S_CHANNEL.equals(channel) || player == null || guideService == null) {
                return;
            }
            boolean primary;
            try {
                primary = primaryChecker.isPrimaryThread();
            } catch (RuntimeException | LinkageError ex) {
                primary = false;
            }
            if (!primary) {
                byte[] copy = message == null ? new byte[0] : message.clone();
                try {
                    syncRunner.run(() -> onPluginMessageReceived(channel, player, copy));
                } catch (RuntimeException | LinkageError ex) {
                    logger.log(Level.FINE, "B-287 guide HUB_SHOWN sync dispatch failed", ex);
                }
                return;
            }
            if (!player.isOnline()) {
                return;
            }
            OnboardingWireCodec.C2SMessage decoded;
            try {
                decoded = OnboardingWireCodec.decodeC2S(message);
            } catch (IllegalArgumentException ex) {
                logger.log(Level.FINE, "B-287 guide: invalid onboarding_c2s packet dropped", ex);
                return;
            }
            if (decoded == null || decoded.type() != OnboardingWireCodec.TYPE_HUB_SHOWN) {
                return;
            }
            try {
                guideService.markStep(player.getUniqueId(), AdventureGuideSteps.CH1_MENU);
            } catch (Throwable ex) {
                logger.log(Level.FINE, "B-287 guide markStep(CH1_MENU) failed", ex);
            }
        } catch (Throwable ex) {
            logger.log(Level.FINE, "B-287 guide HUB_SHOWN handling failed", ex);
        }
    }
}
