package dev.fugu.mob;

import dev.fugu.api.difficulty.ServerDayQuery;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Resolves operating-day difficulty for crazy gear scaling. */
final class ServerDayAccess {
    private ServerDayAccess() {}

    static int currentDay() {
        RegisteredServiceProvider<ServerDayQuery> rsp =
                Bukkit.getServicesManager().getRegistration(ServerDayQuery.class);
        if (rsp != null) {
            return Math.max(1, rsp.getProvider().currentDay());
        }
        return 1;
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
        int d = Math.max(1, day);
        int pct = Math.multiplyExact(d - 1, Math.max(0, pctPerDay));
        long scaled = (long) Math.ceil(baseLevel * (100.0 + pct) / 100.0);
        if (scaled > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return Math.max(1, (int) scaled);
    }
}
