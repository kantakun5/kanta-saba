package dev.fugu.gacha;

import dev.fugu.api.economy.JobsDailyIncomeService;
import java.time.Instant;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Reads today's jobs gross. A missing or failing service uses the 1,000-coin floor, not an open cap. */
final class BukkitJobsGross implements CasinoWagerGate.JobsGrossSource {
    private final Logger logger;
    private final Supplier<JobsDailyIncomeService> lookup;

    BukkitJobsGross(Logger logger) {
        this(logger, BukkitJobsGross::lookupLive);
    }

    BukkitJobsGross(Logger logger, Supplier<JobsDailyIncomeService> lookup) {
        this.logger = logger;
        this.lookup = lookup;
    }

    @Override
    public String dayKey(Instant instant) {
        JobsDailyIncomeService service = lookup.get();
        if (service == null) {
            return CasinoDay.dayKey(instant);
        }
        try {
            String key = service.dayKey(instant);
            if (key == null || key.isBlank()) {
                return CasinoDay.dayKey(instant);
            }
            return key;
        } catch (RuntimeException ex) {
            logger.warning("casino dayKey failed: " + ex.getMessage());
            return CasinoDay.dayKey(instant);
        }
    }

    @Override
    public long grossMinor(String playerId, String dayKey) {
        JobsDailyIncomeService service = lookup.get();
        if (service == null) {
            return 0L;
        }
        try {
            JobsDailyIncomeService.Snapshot snapshot = service.get(playerId, dayKey);
            if (snapshot == null) {
                return 0L;
            }
            return Math.max(0L, snapshot.grossMinor());
        } catch (RuntimeException ex) {
            logger.warning("casino jobs gross failed: " + ex.getMessage());
            return 0L;
        }
    }

    private static JobsDailyIncomeService lookupLive() {
        RegisteredServiceProvider<JobsDailyIncomeService> rsp =
                Bukkit.getServicesManager().getRegistration(JobsDailyIncomeService.class);
        if (rsp == null) {
            return null;
        }
        return rsp.getProvider();
    }
}
