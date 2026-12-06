package dev.fugu.jobs;

import dev.fugu.contracts.ids.CurrencyId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

public final class JobsBridgePlugin extends JavaPlugin {
    private JobsPaymentBridgeListener listener;
    private JobsTaxSettings taxSettings = JobsTaxSettings.disabled(2);
    private int currencyScale = 2;
    private Runnable hubPanelCleanup;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        CurrencyId currencyId = new CurrencyId(getConfig().getString("currency-id", "fugu_coin"));
        int scale = getConfig().getInt("currency-scale", 2);
        currencyScale = scale;
        String reason = getConfig().getString("reason", "jobs_pay");
        boolean logSuccess = getConfig().getBoolean("log-success", false);
        long flushTicks = Math.max(1L, getConfig().getLong("flush-interval-ticks", 1L));
        long reconcileTicks = Math.max(1L, getConfig().getLong("reconcile-delay-ticks", 5L));
        JobsTaxSettings.Loaded loaded =
                JobsTaxSettings.parse(
                        getConfig().getBoolean("tax.enabled", true),
                        getConfig().getInt("tax.treasury-share-bps", 5_000),
                        getConfig().getString("tax.treasury-player-uuid", JobsTaxSettings.DEFAULT_TREASURY),
                        scale,
                        bracketRows());
        for (String warning : loaded.warnings()) {
            getLogger().warning("jobs tax config: " + warning);
        }
        taxSettings = loaded.settings();
        listener =
                new JobsPaymentBridgeListener(
                        this, currencyId, scale, reason, logSuccess, reconcileTicks, taxSettings);
        getServer().getPluginManager().registerEvents(listener, this);
        listener.start(flushTicks);
        hubPanelCleanup = registerHubPanels();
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
                                + " tax="
                                + taxSettings.enabled()
                                + " treasuryBps="
                                + taxSettings.treasuryShareBps()
                                + " (per-action SOURCE + Jobs MONEY→0 remainder)");
    }

    @Override
    public void onDisable() {
        if (hubPanelCleanup != null) {
            try {
                hubPanelCleanup.run();
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable.
            }
            hubPanelCleanup = null;
        }
        if (listener != null) {
            listener.stop();
            listener = null;
        }
    }

    public JobsTaxSettings taxSettings() {
        return taxSettings;
    }

    int currencyScale() {
        return currencyScale;
    }

    List<String> recentPaymentsSnapshot() {
        if (listener == null) {
            return List.of();
        }
        var recent = listener.recent();
        synchronized (recent) {
            return List.copyOf(recent);
        }
    }

    boolean grantFromPanel(UUID playerId, String playerName, long minor) {
        if (listener == null) {
            return false;
        }
        listener.grant(playerId, playerName, minor);
        return true;
    }

    private Runnable registerHubPanels() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isHubPanelApiPresent()) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider not available; skipping jobs companion panels");
            return null;
        }
        try {
            return JobsHubPanelBridge.register(this, taxSettings);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider linkage unavailable; skipping jobs companion panels");
            return null;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = JobsBridgePlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (command.getName().equalsIgnoreCase("tax")) {
            JobsTaxCommand.show(taxSettings, sender);
            return true;
        }
        if (!command.getName().equalsIgnoreCase("fugujobs")) {
            return false;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("grant")) {
            return grant(sender, args);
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

    private boolean grant(CommandSender sender, String[] args) {
        if (listener == null) {
            sender.sendMessage("FuguJobsBridge not ready");
            return true;
        }
        String amountText;
        Player target;
        if (args.length == 2 && sender instanceof Player player) {
            target = player;
            amountText = args[1];
        } else if (args.length == 3) {
            target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage(JobsTaxMessages.grantOffline(args[1]));
                return true;
            }
            amountText = args[2];
        } else {
            sender.sendMessage(JobsTaxMessages.grantUsage());
            return true;
        }
        long minor;
        try {
            minor = JobsBracketTax.parseMajorToMinor(amountText, currencyScale);
        } catch (RuntimeException ex) {
            sender.sendMessage(JobsTaxMessages.grantBadAmount());
            return true;
        }
        listener.grant(target.getUniqueId(), target.getName(), minor);
        sender.sendMessage(
                JobsTaxMessages.grantQueued(target.getName(), JobsTaxMessages.coins(minor, currencyScale)));
        return true;
    }

    private List<Map<String, Object>> bracketRows() {
        if (!getConfig().contains("tax.brackets")) {
            return List.of();
        }
        Object raw = getConfig().get("tax.brackets");
        if (!(raw instanceof List<?> list)) {
            return List.of(Map.of("rate-bps", "not-a-list"));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                return List.of(Map.of("rate-bps", "not-a-list"));
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                row.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            rows.add(row);
        }
        return rows;
    }
}
