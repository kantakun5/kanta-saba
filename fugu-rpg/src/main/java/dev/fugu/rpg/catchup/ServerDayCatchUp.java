package dev.fugu.rpg.catchup;

import dev.fugu.api.difficulty.ServerDayQuery;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Operating day from Core. Missing service behaves as day 1 (no catch-up curve). */
public final class ServerDayCatchUp {
    private ServerDayCatchUp() {}

    public static int currentDay() {
        RegisteredServiceProvider<ServerDayQuery> rsp =
                Bukkit.getServicesManager().getRegistration(ServerDayQuery.class);
        if (rsp == null || rsp.getProvider() == null) {
            return 1;
        }
        return Math.max(1, rsp.getProvider().currentDay());
    }
}
