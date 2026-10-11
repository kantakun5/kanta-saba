package dev.fugu.jobs;

import dev.fugu.api.economy.JobsDailyIncomeService;
import java.time.Duration;
import java.time.Instant;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

/** {@code /tax}: today's Jobs gross, tax, distance to the next bracket, and time until 02:00. */
public final class JobsTaxCommand {
    private JobsTaxCommand() {}

    public static void show(JobsTaxSettings settings, CommandSender sender) {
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
        Instant now = Instant.now();
        JobsDailyIncomeService.Snapshot snap;
        Instant rollover;
        try {
            String day = income.dayKey(now);
            snap = income.get(player.getUniqueId().toString(), day);
            rollover = income.nextRollover(now);
        } catch (RuntimeException ex) {
            player.sendMessage(JobsTaxMessages.unavailable());
            return;
        }
        int scale = settings.scale();
        player.sendMessage(JobsTaxMessages.header());
        if (snap.grossMinor() == 0L) {
            player.sendMessage(JobsTaxMessages.noneYet());
            player.sendMessage(JobsTaxMessages.reset(Duration.between(now, rollover)));
            return;
        }
        player.sendMessage(JobsTaxMessages.gross(JobsTaxMessages.coins(snap.grossMinor(), scale)));
        player.sendMessage(JobsTaxMessages.tax(JobsTaxMessages.coins(snap.taxMinor(), scale)));
        JobsBracketTax.NextStage next = JobsBracketTax.nextStage(snap.grossMinor(), settings.brackets());
        if (next == null) {
            int topRate = settings.brackets().get(settings.brackets().size() - 1).rateBps();
            player.sendMessage(JobsTaxMessages.top(JobsBracketTax.percent(topRate)));
        } else {
            player.sendMessage(
                    JobsTaxMessages.next(
                            JobsTaxMessages.coins(next.remainingMinor(), scale),
                            JobsBracketTax.percent(next.nextRateBps())));
        }
        player.sendMessage(JobsTaxMessages.reset(Duration.between(now, rollover)));
    }
}
