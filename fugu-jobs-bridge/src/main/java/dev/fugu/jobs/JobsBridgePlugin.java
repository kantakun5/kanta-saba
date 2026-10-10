package dev.fugu.jobs;

import dev.fugu.contracts.ids.CurrencyId;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

public final class JobsBridgePlugin extends JavaPlugin {
    private JobsPaymentBridgeListener listener;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        CurrencyId currencyId = new CurrencyId(getConfig().getString("currency-id", "fugu_coin"));
        int scale = getConfig().getInt("currency-scale", 2);
        String reason = getConfig().getString("reason", "jobs_pay");
        boolean logSuccess = getConfig().getBoolean("log-success", false);
        long flushTicks = Math.max(1L, getConfig().getLong("flush-interval-ticks", 1L));
        long reconcileTicks = Math.max(1L, getConfig().getLong("reconcile-delay-ticks", 5L));
        listener =
                new JobsPaymentBridgeListener(
                        this, currencyId, scale, reason, logSuccess, reconcileTicks);
        getServer().getPluginManager().registerEvents(listener, this);
        listener.start(flushTicks);
        if (getServer().getPluginManager().getPlugin("AxMinions") != null) {
            getServer().getPluginManager().registerEvents(new AxSellerDenyListener(getLogger()), this);
            getLogger().info("AxMinions seller give/place denied (S5-4 MVP)");
        }
        getLogger()
                .info(
                        "FuguJobsBridge enabled currency="
                                + currencyId.value()
                                + " scale="
                                + scale
                                + " reason="
                                + reason
                                + " logSuccess="
                                + logSuccess
                                + " flushTicks="
                                + flushTicks
                                + " reconcileTicks="
                                + reconcileTicks
                                + " (per-action SOURCE + Jobs MONEY→0 remainder)");
    }

    @Override
    public void onDisable() {
        if (listener != null) {
            listener.stop();
            listener = null;
        }
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!command.getName().equalsIgnoreCase("fugujobs")) {
            return false;
        }
        if (listener == null) {
            sender.sendMessage("FuguJobsBridge not ready");
            return true;
        }
        var recent = listener.recent();
        synchronized (recent) {
            if (recent.isEmpty()) {
                sender.sendMessage("no jobs_pay posts yet — work a job");
                return true;
            }
            for (String line : recent) {
                sender.sendMessage(line);
            }
        }
        return true;
    }
}
