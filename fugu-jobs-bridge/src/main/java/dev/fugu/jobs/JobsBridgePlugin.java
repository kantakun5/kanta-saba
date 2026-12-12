package dev.fugu.jobs;

import dev.fugu.contracts.ids.CurrencyId;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

public final class JobsBridgePlugin extends JavaPlugin {
    private JobsPaymentBridgeListener listener;
    private JobsTaxSettings taxSettings = JobsTaxSettings.disabled(2);
    private TreasuryService treasuryService;
    private TreasuryCommand treasuryCommand;
    private TreasuryCompanionBridge treasuryCompanionBridge;
    private int currencyScale = 2;
    private Runnable hubPanelCleanup;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        migrateB180TaxBrackets();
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
        TreasurySettings.Loaded loadedTreasury =
                TreasurySettings.parse(
                        scale,
                        getConfig().getLong("treasury.goal-major", TreasurySettings.DEFAULT_GOAL_MAJOR),
                        getConfig()
                                .getLong(
                                        "treasury.default-boost-budget-major",
                                        TreasurySettings.DEFAULT_BOOST_BUDGET_MAJOR),
                        getConfig()
                                .getInt(
                                        "treasury.default-boost-bonus-bps",
                                        TreasurySettings.DEFAULT_BOOST_BONUS_BPS),
                        getConfig()
                                .getInt(
                                        "treasury.default-boost-duration-minutes",
                                        TreasurySettings.DEFAULT_BOOST_DURATION_MINUTES),
                        getConfig()
                                .getInt(
                                        "treasury.max-boost-bonus-bps",
                                        TreasurySettings.DEFAULT_MAX_BOOST_BONUS_BPS),
                        getConfig()
                                .getInt(
                                        "treasury.max-boost-duration-minutes",
                                        TreasurySettings.DEFAULT_MAX_BOOST_DURATION_MINUTES),
                        getConfig()
                                .getLong(
                                        "treasury.default-dividend-major",
                                        TreasurySettings.DEFAULT_DIVIDEND_MAJOR),
                        getConfig().getBoolean("treasury.auto-trigger.enabled", false),
                        getConfig().getString("treasury.auto-trigger.mode", "boost"),
                        getConfig()
                                .getLong(
                                        "treasury.auto-trigger.threshold-major",
                                        TreasurySettings.DEFAULT_AUTO_THRESHOLD_MAJOR),
                        getConfig()
                                .getInt(
                                        "treasury.auto-trigger.cooldown-minutes",
                                        TreasurySettings.DEFAULT_AUTO_COOLDOWN_MINUTES));
        for (String warning : loadedTreasury.warnings()) {
            getLogger().warning("treasury config: " + warning);
        }
        TreasuryStateStore treasuryStore =
                new TreasuryStateStore(
                        new File(getDataFolder(), "treasury-state.yml"),
                        getLogger(),
                        loadedTreasury.settings());
        treasuryStore.load();
        treasuryService =
                new TreasuryService(
                        this,
                        currencyId,
                        taxSettings,
                        loadedTreasury.settings(),
                        treasuryStore);
        treasuryService.startAutoTriggerTask(this);
        treasuryCompanionBridge = new TreasuryCompanionBridge(this, taxSettings, treasuryService);
        treasuryCompanionBridge.start();
        getServer().getPluginManager().registerEvents(treasuryCompanionBridge, this);
        treasuryCommand = new TreasuryCommand(this, treasuryService, treasuryCompanionBridge);
        PluginCommand treasuryCmd = getCommand("treasury");
        if (treasuryCmd != null) {
            treasuryCmd.setTabCompleter(treasuryCommand);
        }
        listener =
                new JobsPaymentBridgeListener(
                        this,
                        currencyId,
                        scale,
                        reason,
                        logSuccess,
                        reconcileTicks,
                        taxSettings,
                        treasuryService);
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
        if (treasuryCompanionBridge != null) {
            treasuryCompanionBridge.stop();
            treasuryCompanionBridge = null;
        }
        if (treasuryService != null) {
            treasuryService.stop();
            treasuryService = null;
        }
        treasuryCommand = null;
    }

    public TreasuryService treasuryService() {
        return treasuryService;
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
            return JobsHubPanelBridge.register(this, taxSettings, treasuryService);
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
            if (sender instanceof Player player && treasuryCompanionBridge != null) {
                if (args != null && args.length >= 1 && ("classic".equalsIgnoreCase(args[0]) || "chat".equalsIgnoreCase(args[0]))) {
                    boolean classicNow = treasuryCompanionBridge.toggleClassic(player);
                    player.sendMessage(
                            classicNow
                                    ? "税・国庫をチャット表示モードに切り替えました（もう一度 /tax classic で専用UIに戻せます）"
                                    : "税・国庫を Companion 専用UIモードに戻しました");
                    if (!classicNow && treasuryCompanionBridge.isCompanionCapable(player)) {
                        treasuryCompanionBridge.open(player, TreasuryWireCodec.TAB_OVERVIEW);
                        return true;
                    }
                } else if (treasuryCompanionBridge.isCompanionCapable(player)) {
                    treasuryCompanionBridge.open(player, TreasuryWireCodec.TAB_OVERVIEW);
                    return true;
                }
            }
            JobsTaxCommand.show(this, taxSettings, treasuryService, sender);
            return true;
        }
        if (command.getName().equalsIgnoreCase("treasury")) {
            if (treasuryCommand == null) {
                sender.sendMessage("国庫サービスが準備できていません");
                return true;
            }
            return treasuryCommand.handle(sender, args);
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

    /** One-time B-180 migration: pre-v2 configs still holding old B-121 defaults (20k/80k -> 0/10/20%) migrate to 15k/50k -> 0/5/10%. */
    private void migrateB180TaxBrackets() {
        int ver = getConfig().isSet("config-version") ? getConfig().getInt("config-version", 1) : 1;
        if (ver >= 2) {
            return;
        }
        boolean changed = false;
        if (getConfig().isSet("tax.brackets")) {
            List<Map<String, Object>> rows = bracketRows();
            if (isLegacyB121Brackets(rows)) {
                List<Map<String, Object>> b180 = new ArrayList<>();
                Map<String, Object> b0 = new LinkedHashMap<>();
                b0.put("up-to-major", 15_000);
                b0.put("rate-bps", 0);
                b180.add(b0);
                Map<String, Object> b1 = new LinkedHashMap<>();
                b1.put("up-to-major", 50_000);
                b1.put("rate-bps", 500);
                b180.add(b1);
                Map<String, Object> b2 = new LinkedHashMap<>();
                b2.put("rate-bps", 1_000);
                b180.add(b2);
                getConfig().set("tax.brackets", b180);
                changed = true;
                getLogger().info("FuguJobsBridge migrated legacy B-121 tax.brackets (20k/80k 0/10/20%) -> B-180 (15k/50k 0/5/10%)");
            }
        }
        getConfig().set("config-version", 2);
        if (changed) {
            saveConfig();
        }
    }

    private static boolean isLegacyB121Brackets(List<Map<String, Object>> rows) {
        if (rows.size() != 3) {
            return false;
        }
        return "20000".equals(String.valueOf(rows.get(0).get("up-to-major")))
                && "0".equals(String.valueOf(rows.get(0).get("rate-bps")))
                && "80000".equals(String.valueOf(rows.get(1).get("up-to-major")))
                && "1000".equals(String.valueOf(rows.get(1).get("rate-bps")))
                && rows.get(2).get("up-to-major") == null
                && "2000".equals(String.valueOf(rows.get(2).get("rate-bps")));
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
