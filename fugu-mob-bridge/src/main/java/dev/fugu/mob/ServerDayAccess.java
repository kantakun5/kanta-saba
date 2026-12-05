package dev.fugu.mob;

import dev.fugu.api.difficulty.ServerDayQuery;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Resolves operating-day difficulty for crazy gear scaling. */
final class ServerDayAccess {
    static final int MOB_DAY_CAP = 26;

    private ServerDayAccess() {}

    static int currentDay() {
        RegisteredServiceProvider<ServerDayQuery> rsp =
                Bukkit.getServicesManager().getRegistration(ServerDayQuery.class);
        if (rsp != null) {
            return Math.max(1, rsp.getProvider().currentDay());
        }
        return 1;
    }

    static int cappedDay() {
        return capMobDay(currentDay());
    }

    static int capMobDay(int day) {
        return Math.min(Math.max(1, day), MOB_DAY_CAP);
    }

    static int percentPerDay() {
        RegisteredServiceProvider<ServerDayQuery> rsp =
                Bukkit.getServicesManager().getRegistration(ServerDayQuery.class);
        if (rsp != null) {
            return Math.max(0, rsp.getProvider().percentPerDay());
        }
        return 8;
    }

    /** Scale a base enchant level by +(percentPerDay)% per operating day after Day 1. */
    static int scaleEnchant(int baseLevel, int day, int pctPerDay) {
        if (baseLevel <= 0) {
            return 0;
        }
        long d = Math.max(1L, (long) day);
        long p = Math.max(0L, (long) pctPerDay);
        long pct = (d - 1L) * p;
        double raw = Math.ceil(baseLevel * (100.0 + pct) / 100.0);
        if (!Double.isFinite(raw) || raw >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return Math.max(1, (int) raw);
    }
}
