package dev.fugu.playerux.onboarding;

import java.util.List;
import java.util.UUID;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * {@code /onboarding [status|guide|hide|show]} (permission {@code fugu.onboarding.use}).
 * No reset subcommand exists by design: progress, reward eligibility and lifetime flags are
 * never initialized from chat.
 */
public final class OnboardingCommand implements CommandExecutor, TabCompleter {

    private final OnboardingService service;
    private final OnboardingBukkitBridge bridge;

    public OnboardingCommand(OnboardingService service, OnboardingBukkitBridge bridge) {
        this.service = service;
        this.bridge = bridge;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("このコマンドはプレイヤー専用です。");
            return true;
        }
        if (!service.enabled()) {
            player.sendMessage("オンボーディングは現在無効です。");
            return true;
        }
        UUID playerId = player.getUniqueId();
        service.ensurePlayer(playerId, player.hasPlayedBefore());
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(java.util.Locale.ROOT);
        switch (sub) {
            case "status" -> sendStatus(player);
            case "guide" -> sendGuide(player);
            case "hide" -> {
                service.setHudHidden(playerId, true);
                player.sendMessage("ミニHUDを非表示にしました（/onboarding show で再表示）。");
            }
            case "show" -> {
                service.setHudHidden(playerId, false);
                player.sendMessage("ミニHUDを表示しました。");
            }
            default -> player.sendMessage("使い方: /onboarding [status|guide|hide|show]");
        }
        return true;
    }

    private void sendStatus(Player player) {
        service
                .store()
                .get(player.getUniqueId())
                .ifPresentOrElse(
                        state -> {
                            player.sendMessage("§6最初の一歩 §7の進捗");
                            player.sendMessage(
                                    (state.stepMenu() ? "§a✓" : "§7□") + " §fふぐメニューを開く（Hキー）");
                            player.sendMessage(
                                    (state.stepTrader() ? "§a✓" : "§7□")
                                            + " §f街の商人を1人解放する（初期スポーンの街）");
                            player.sendMessage(
                                    (state.stepCombat() ? "§a✓" : "§7□")
                                            + " §f職を選んで戦闘モードを試す（Gキー）");
                            player.sendMessage("§7報酬状態: §f" + rewardLabel(state.rewardState()));
                            if (!state.allStepsDone()) {
                                OnboardingService.Capabilities caps = service.capabilities();
                                if (!caps.tradersAvailable()) {
                                    player.sendMessage("§7商人機能が利用できません（案内のみ表示中）。");
                                }
                                if (!caps.combatAvailable()) {
                                    player.sendMessage("§7戦闘機能が利用できません（案内のみ表示中）。");
                                }
                            }
                            player.sendMessage("§7表示切替: /onboarding hide|show");
                        },
                        () -> player.sendMessage("進捗データがまだありません。"));
    }

    static String rewardLabel(OnboardingState.RewardState state) {
        return switch (state) {
            case NONE -> "未達成";
            case PENDING -> "発行中";
            case ISSUED -> "発行済み";
            case FAILED_STOP -> "停止中（要確認）";
        };
    }

    private void sendGuide(Player player) {
        UUID playerId = player.getUniqueId();
        if (player.getListeningPluginChannels().contains(OnboardingWireCodec.S2C_CHANNEL)) {
            // 再表示のみ: 進捗・報酬資格・生涯フラグは初期化しない（replay ack は消費しない）。
            bridge.sendSnapshotNow(player);
            bridge.sendWelcomeOfferNow(player, OnboardingWireCodec.WELCOME_REASON_REPLAY);
            player.sendMessage("ようこそガイドを表示しました。");
            return;
        }
        player.sendMessage("ようこそ！ふぐサーバーへ");
        player.sendMessage("§fHキー: ふぐメニュー / Gキー: 戦闘モード（キー設定で変更できます）");
        OnboardingService.Capabilities caps = service.capabilities();
        if (caps.tradersAvailable()) {
            player.sendMessage("§f初期スポーンの街で商人たちに話しかけよう！");
        }
        player.sendMessage("§7ミニ目標は /onboarding hide で非表示にできます。進捗: /onboarding status");
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(java.util.Locale.ROOT);
        List<String> out = new java.util.ArrayList<>();
        for (String candidate : List.of("status", "guide", "hide", "show")) {
            if (candidate.startsWith(prefix)) {
                out.add(candidate);
            }
        }
        return out;
    }
}
