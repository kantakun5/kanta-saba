package dev.fugu.playerux.guide;

import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {@code /guide ui} 実行プレイヤーへの Companion 画面用 S2C 送信（{@code fugu:guide_s2c}）。
 * 送信前に {@code player.getListeningPluginChannels()} で購読を確認し、未購読なら
 * チャットで {@code /guide status} を案内する。参加中のオンラインへの自動送信はしない。
 */
public final class GuideCompanionBridge {

    /** プラグインメッセージ送信ポート（本番は {@code sendPluginMessage}、テストは記録）。 */
    @FunctionalInterface
    public interface MessagePort {
        void send(Player player, byte[] data);
    }

    private final JavaPlugin plugin; // null はテスト専用コンストラクタのみ
    private final GuideService service;
    private final MessagePort messagePort;

    public GuideCompanionBridge(JavaPlugin plugin, GuideService service) {
        this(
                plugin,
                service,
                (player, data) ->
                        player.sendPluginMessage(plugin, GuideWireCodec.S2C_CHANNEL, data));
    }

    /** テスト専用: Messenger 登録なしで送信可否の判定だけを行う。 */
    public GuideCompanionBridge(GuideService service, MessagePort messagePort) {
        this(null, service, messagePort);
    }

    private GuideCompanionBridge(JavaPlugin plugin, GuideService service, MessagePort messagePort) {
        this.plugin = plugin;
        this.service = service;
        this.messagePort = messagePort;
    }

    public void start() {
        if (plugin == null) {
            return;
        }
        try {
            plugin.getServer()
                    .getMessenger()
                    .registerOutgoingPluginChannel(plugin, GuideWireCodec.S2C_CHANNEL);
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(Level.WARNING, "guide outgoing channel registration failed", ex);
        }
    }

    public void stop() {
        if (plugin == null) {
            return;
        }
        try {
            plugin.getServer()
                    .getMessenger()
                    .unregisterOutgoingPluginChannel(plugin, GuideWireCodec.S2C_CHANNEL);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    /**
     * 実行中プレイヤーの現在の進捗スナップショットを Companion 画面へ送る。
     * 未購読時は {@code /guide status} 案内チャットを送り false を返す。例外は投げない。
     */
    public boolean openUiForPlayer(Player player) {
        if (player == null || service == null || messagePort == null) {
            return false;
        }
        try {
            if (!player.getListeningPluginChannels().contains(GuideWireCodec.S2C_CHANNEL)) {
                player.sendMessage(
                        "[冒険ガイド] Companion画面はまだ接続されていません。進捗は /guide status で確認できます。");
                return false;
            }
            byte[] bytes = GuideWireCodec.encode(service.doneSteps(player.getUniqueId()));
            messagePort.send(player, bytes);
            return true;
        } catch (Throwable ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.FINE, "guide S2C send failed", ex);
            }
            return false;
        }
    }
}
