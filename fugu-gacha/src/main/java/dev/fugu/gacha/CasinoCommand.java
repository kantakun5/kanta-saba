package dev.fugu.gacha;

import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** Unified {@code /casino} entry command supporting Companion Lounge + vanilla 54-slot fallback. */
public final class CasinoCommand implements CommandExecutor, TabCompleter {
    private final CasinoCompanionBridge bridge;
    private final CasinoHubGui hubGui;
    private final CrashGui crashGui;
    private final RouletteGui rouletteGui;
    private final BlackjackGui blackjackGui;
    private final CoinflipGui coinflipGui;
    private final CasinoStatsStore statsStore;
    private final CasinoWagerGate wagerGate;
    private final int scale;

    public CasinoCommand(
            CasinoCompanionBridge bridge,
            CasinoHubGui hubGui,
            CrashGui crashGui,
            RouletteGui rouletteGui,
            BlackjackGui blackjackGui,
            CoinflipGui coinflipGui,
            CasinoStatsStore statsStore,
            CasinoWagerGate wagerGate,
            int scale) {
        this.bridge = bridge;
        this.hubGui = hubGui;
        this.crashGui = crashGui;
        this.rouletteGui = rouletteGui;
        this.blackjackGui = blackjackGui;
        this.coinflipGui = coinflipGui;
        this.statsStore = statsStore;
        this.wagerGate = wagerGate;
        this.scale = scale;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("fugu.casino.use")) {
            sender.sendMessage(Component.text("権限がありません (fugu.casino.use)", NamedTextColor.RED));
            return true;
        }
        if (!(sender instanceof Player player)) {
            long jp = statsStore == null ? 0L : statsStore.getJackpotPoolMinor();
            sender.sendMessage("Fugu Casino Jackpot Pool = " + BlackjackMath.formatMinor(jp, scale));
            return true;
        }
        if (args.length > 0) {
            String sub = args[0].trim().toLowerCase(Locale.ROOT);
            if ("classic".equals(sub)) {
                boolean nowClassic = bridge.toggleClassic(player);
                player.sendMessage(
                        nowClassic
                                ? "§e[CASINO] §fクラシック（バニラチェストUI）に切り替えました"
                                : "§a[CASINO] §fCompanion ネオンラウンジUIを有効にしました");
                return true;
            }
            if ("stats".equals(sub) || "stat".equals(sub) || "jackpot".equals(sub) || "jp".equals(sub)) {
                sendStats(player);
                return true;
            }
            String game = CasinoCompanionBridge.normalizeGame(sub);
            if (bridge.isCompanionCapable(player)) {
                bridge.open(player, game);
                return true;
            }
            switch (game) {
                case "CRASH" -> crashGui.open(player);
                case "ROULETTE" -> rouletteGui.open(player);
                case "BLACKJACK" -> blackjackGui.open(player);
                case "COINFLIP" -> coinflipGui.open(player);
                default -> hubGui.open(player);
            }
            return true;
        }
        if (bridge.isCompanionCapable(player)) {
            bridge.open(player, "LOBBY");
        } else {
            hubGui.open(player);
        }
        return true;
    }

    public void sendStats(Player player) {
        CasinoStatsStore.PlayerStats st =
                statsStore == null ? CasinoStatsStore.PlayerStats.EMPTY : statsStore.getStats(player.getUniqueId());
        long jp = statsStore == null ? 0L : statsStore.getJackpotPoolMinor();
        CasinoWagerGate.BudgetView budget = wagerGate.budget(player.getUniqueId());
        player.sendMessage("§6✦ === FUGU VIP CASINO 戦績 === ✦");
        player.sendMessage(
                "§eプログレッシブ JACKPOT: §6" + BlackjackMath.formatMinor(jp, scale) + " コイン");
        player.sendMessage(
                "§a今日の残り賭け枠: §f"
                        + BlackjackMath.formatMinor(budget.remainingMinor(), scale)
                        + " / "
                        + BlackjackMath.formatMinor(budget.limitMinor(), scale)
                        + " コイン");
        player.sendMessage(
                "§bプレイ数: §f"
                        + st.gamesPlayed()
                        + "  §a勝: §f"
                        + st.wins()
                        + "  §c敗: §f"
                        + st.losses()
                        + "  §d連勝: §f"
                        + st.currentStreak()
                        + " (最高 " + st.bestStreak() + ")");
        player.sendMessage(
                "§e最大払戻: §f"
                        + BlackjackMath.formatMinor(st.bestPayoutMinor(), scale)
                        + " コイン  §6JP獲得: §f"
                        + st.jackpotWins()
                        + "回");
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String p = args[0].toLowerCase(Locale.ROOT);
            return List.of("crash", "roulette", "blackjack", "slot", "coinflip", "stats", "classic")
                    .stream()
                    .filter(s -> s.startsWith(p))
                    .toList();
        }
        return List.of();
    }
}
