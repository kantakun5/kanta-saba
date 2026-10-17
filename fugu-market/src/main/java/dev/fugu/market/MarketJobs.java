package dev.fugu.market;

import dev.fugu.api.economy.JobsDailyIncomeService;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Today's Jobs gross for the profit cap. A missing service uses gross 0, so the coin floor stands. */
public final class MarketJobs {
    private MarketJobs() {}

    public static long profitCapMinor(UUID player, String dayKey, MarketRules rules) {
        return MarketMath.profitCapMinor(
                rules.capProfitMinor(), grossMinor(player, dayKey), rules.capProfitJobsRatioScaled());
    }

    static long grossMinor(UUID player, String dayKey) {
        if (player == null || dayKey == null || dayKey.isBlank()) {
            return 0L;
        }
        try {
            RegisteredServiceProvider<JobsDailyIncomeService> rsp =
                    Bukkit.getServicesManager().getRegistration(JobsDailyIncomeService.class);
            if (rsp == null || rsp.getProvider() == null) {
                return 0L;
            }
            long gross = rsp.getProvider().get(player.toString(), dayKey).grossMinor();
            return Math.max(0L, gross);
        } catch (RuntimeException ex) {
            return 0L;
        }
    }
}
