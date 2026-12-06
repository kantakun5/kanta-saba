package dev.fugu.jobs;

import dev.fugu.api.economy.JobsDailyIncomeService;
import java.time.Duration;
import java.time.Instant;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.bukkit.plugin.java.JavaPlugin;

/** {@code /tax}: today's Jobs gross, tax, distance to the next bracket, time until 02:00, and treasury summary. */
public final class JobsTaxCommand {
    private JobsTaxCommand() {}

    public static void show(JobsTaxSettings settings, CommandSender sender) {
        show(null, settings, null, sender);
    }

    public static void show(
            JavaPlugin plugin,
            JobsTaxSettings settings,
            TreasuryService treasury,
            CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(JobsTaxMessages.playersOnly());
            return;
        }
        RegisteredServiceProvider<JobsDailyIncomeService> rsp =
                Bukkit.getServicesManager().getRegistration(JobsDailyIncomeService.class);
        if (rsp == null) {
            player.sendMessage(JobsTaxMessages.unavailable());
            return;
        }
        JobsDailyIncomeService income = rsp.getProvider();
        String playerKey = player.getUniqueId().toString();
        Runnable worker =
                () -> {
                    Instant now = Instant.now();
                    JobsDailyIncomeService.Snapshot snap;
                    Instant rollover;
                    try {
                        String day = income.dayKey(now);
                        snap = income.get(playerKey, day);
                        rollover = income.nextRollover(now);
                    } catch (RuntimeException ex) {
                        deliver(plugin, player, List.of(JobsTaxMessages.unavailable()));
                        return;
                    }
                    OptionalLong treasuryBal =
                            treasury != null ? treasury.readBalanceSync() : OptionalLong.empty();
                    Optional<TreasuryStateStore.ActiveBoost> activeBoost =
                            treasury != null ? treasury.activeBoost() : Optional.empty();
                    long goalMinor =
                            treasury != null
                                    ? treasury.settings().goalMinor()
                                    : TreasurySettings.defaults(settings.scale()).goalMinor();
                    List<String> lines =
                            formatLines(
                                    settings,
                                    snap,
                                    Duration.between(now, rollover),
                                    treasuryBal,
                                    goalMinor,
                                    activeBoost,
                                    now.toEpochMilli());
                    deliver(plugin, player, lines);
                };
        if (plugin != null && plugin.isEnabled()) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, worker);
        } else {
            worker.run();
        }
    }

    static List<String> formatLines(
            JobsTaxSettings settings,
            JobsDailyIncomeService.Snapshot snap,
            Duration untilReset,
            OptionalLong treasuryBalOpt,
            long treasuryGoalMinor,
            Optional<TreasuryStateStore.ActiveBoost> activeBoostOpt,
            long nowMs) {
        int scale = settings.scale();
        List<String> lines = new ArrayList<>();
        lines.add(JobsTaxMessages.header());
        if (snap == null || snap.grossMinor() == 0L) {
            lines.add(JobsTaxMessages.noneYet());
        } else {
            lines.add(JobsTaxMessages.gross(JobsTaxMessages.coins(snap.grossMinor(), scale)));
            lines.add(JobsTaxMessages.tax(JobsTaxMessages.coins(snap.taxMinor(), scale)));
            JobsBracketTax.NextStage next =
                    JobsBracketTax.nextStage(snap.grossMinor(), settings.brackets());
            if (next == null) {
                int topRate = settings.brackets().get(settings.brackets().size() - 1).rateBps();
                lines.add(JobsTaxMessages.top(JobsBracketTax.percent(topRate)));
            } else {
                lines.add(
                        JobsTaxMessages.next(
                                JobsTaxMessages.coins(next.remainingMinor(), scale),
                                JobsBracketTax.percent(next.nextRateBps())));
            }
        }
        lines.add(JobsTaxMessages.reset(untilReset));
        if (treasuryBalOpt != null && treasuryBalOpt.isPresent()) {
            long bal = treasuryBalOpt.getAsLong();
            String gauge = TreasuryStateStore.formatGauge(bal, treasuryGoalMinor, 10);
            lines.add(
                    JobsTaxMessages.treasuryLine(
                            JobsTaxMessages.coins(bal, scale),
                            JobsTaxMessages.coins(treasuryGoalMinor, scale),
                            gauge));
        }
        if (activeBoostOpt != null && activeBoostOpt.isPresent()) {
            TreasuryStateStore.ActiveBoost b = activeBoostOpt.get();
            lines.add(
                    JobsTaxMessages.boostActiveLine(
                            JobsBracketTax.percent(b.bonusBps()),
                            JobsTaxMessages.coins(b.remainingMinor(), scale),
                            b.remainingMinutes(nowMs)));
        }
        lines.add(JobsTaxMessages.serverTaxSummaryLine());
        lines.add(JobsTaxMessages.treasuryHintLine());
        return lines;
    }

    private static void deliver(JavaPlugin plugin, Player player, List<String> lines) {
        Runnable send =
                () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    for (String line : lines) {
                        player.sendMessage(line);
                    }
                };
        if (plugin != null && plugin.isEnabled() && !Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(plugin, send);
        } else {
            send.run();
        }
    }
}
