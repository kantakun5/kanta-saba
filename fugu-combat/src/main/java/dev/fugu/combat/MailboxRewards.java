package dev.fugu.combat;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Skill items go to inventory first, then asynchronously to the FuguCore mailbox when full/offline,
 * with durable pending-rewards.yml fallback if mailbox delivery fails while offline.
 */
public final class MailboxRewards {
    private final JavaPlugin plugin;
    private final File dataFolder;
    private final Logger logger;
    private final CombatConfig config;
    private final File pendingFile;

    public MailboxRewards(JavaPlugin plugin, CombatConfig config) {
        this(plugin, plugin.getDataFolder(), plugin.getLogger(), config);
    }

    MailboxRewards(File dataFolder, Logger logger, CombatConfig config) {
        this(null, dataFolder, logger, config);
    }

    private MailboxRewards(JavaPlugin plugin, File dataFolder, Logger logger, CombatConfig config) {
        this.plugin = plugin;
        this.dataFolder = dataFolder;
        this.logger = logger == null ? Logger.getLogger(MailboxRewards.class.getName()) : logger;
        this.config = config;
        this.pendingFile = new File(dataFolder, "pending-rewards.yml");
    }

    public boolean grantSkillItem(UUID playerId, ItemStack stack, String idempotencyKey) {
        if (playerId == null || stack == null || stack.getType().isAir()) {
            return false;
        }
        ItemStack one = stack.clone();
        one.setAmount(1);
        Player online = Bukkit.getPlayer(playerId);
        if (canReceiveDirectInventory(online)) {
            var leftover = online.getInventory().addItem(one);
            if (leftover.isEmpty()) {
                String name = one.getItemMeta() == null
                        ? one.getType().name()
                        : one.getItemMeta().getDisplayName();
                online.sendMessage("§dスキルアイテムを入手: " + name);
                return true;
            }
            ItemStack overflow = leftover.values().iterator().next();
            return mail(playerId, overflow, idempotencyKey, online);
        }
        return mail(playerId, one, idempotencyKey, online);
    }

    public synchronized void deliverPending(Player player) {
        if (!canReceiveDirectInventory(player) || !pendingFile.isFile()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(pendingFile);
        String key = "pending." + player.getUniqueId();
        List<String> encoded = yaml.getStringList(key);
        if (encoded.isEmpty()) {
            return;
        }
        List<String> remaining = new ArrayList<>();
        int delivered = 0;
        for (String b64 : encoded) {
            try {
                byte[] bytes = Base64.getDecoder().decode(b64);
                ItemStack stack = ItemStack.deserializeBytes(bytes);
                var leftover = player.getInventory().addItem(stack);
                if (leftover.isEmpty()) {
                    delivered++;
                } else {
                    remaining.add(b64);
                }
            } catch (RuntimeException ex) {
                logger.warning("Corrupt pending reward skipped for " + player.getUniqueId() + ": " + ex.getMessage());
            }
        }
        if (delivered > 0 || remaining.size() != encoded.size()) {
            yaml.set(key, remaining.isEmpty() ? null : remaining);
            savePendingYaml(yaml);
        }
        if (delivered > 0) {
            player.sendMessage("§d保留されていた報酬を受け取りました: " + delivered + "件");
        }
    }

    private boolean mail(UUID playerId, ItemStack stack, String idempotencyKey, Player onlineHint) {
        String encoded;
        try {
            encoded = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
        } catch (RuntimeException ex) {
            logger.warning("combat item serialize failed player=" + playerId + ": " + ex.getMessage());
            return fallback(playerId, stack, onlineHint, false);
        }
        OperationService operations = service(OperationService.class);
        ControlContext context = activeContext();
        if (operations == null || context == null) {
            logger.warning("combat mailbox unavailable (Core inactive) player=" + playerId);
            return fallbackWithEncoded(playerId, stack, encoded, onlineHint, true);
        }
        String payload = buildItemRewardPayload(stack.getAmount(), encoded);
        RewardDefinition definition =
                new RewardDefinition(
                        "combat_skill_item", 1, config.currencyId(), 0L, "item", payload);
        RewardGrantService grants = new RewardGrantService(operations);
        CompletableFuture.supplyAsync(
                        () ->
                                grants.grant(
                                        new IdempotencyKey(idempotencyKey),
                                        new PlayerId(playerId.toString()),
                                        definition,
                                        context))
                .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                logger.log(
                                        Level.WARNING,
                                        "combat mailbox async failed player=" + playerId,
                                        error);
                                runMainOrPersist(
                                        playerId,
                                        encoded,
                                        () -> fallbackWithEncoded(playerId, stack, encoded, onlineHint, false));
                                return;
                            }
                            if (result == null || result.errorCode() != FuguErrorCode.OK) {
                                logger.warning(
                                        "combat mailbox grant failed player="
                                                + playerId
                                                + " code="
                                                + (result == null ? "null" : result.errorCode()));
                                runMainOrPersist(
                                        playerId,
                                        encoded,
                                        () -> fallbackWithEncoded(playerId, stack, encoded, onlineHint, false));
                                return;
                            }
                            runMain(
                                    () -> {
                                        Player player =
                                                onlineHint != null && onlineHint.isOnline()
                                                        ? onlineHint
                                                        : Bukkit.getPlayer(playerId);
                                        if (player != null && player.isOnline()) {
                                            player.sendMessage("§dインベントリが満杯のため郵便に送りました: /fugu claim");
                                        }
                                    });
                        });
        return true;
    }

    private boolean fallback(UUID playerId, ItemStack stack, Player onlineHint, boolean coreInactive) {
        Player player =
                onlineHint != null && onlineHint.isOnline()
                        ? onlineHint
                        : Bukkit.getPlayer(playerId);
        if (canDropAtFeet(player)) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack.clone());
            player.sendMessage(
                    coreInactive
                            ? "§e現在経済システム停止中のため郵便が使えず、足元にドロップしました"
                            : "§e郵便が使えないため足元にドロップしました");
            return true;
        }
        return persistPending(playerId, stack);
    }

    private boolean fallbackWithEncoded(
            UUID playerId, ItemStack stack, String encoded, Player onlineHint, boolean coreInactive) {
        Player player =
                onlineHint != null && onlineHint.isOnline()
                        ? onlineHint
                        : Bukkit.getPlayer(playerId);
        if (canDropAtFeet(player)) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack.clone());
            player.sendMessage(
                    coreInactive
                            ? "§e現在経済システム停止中のため郵便が使えず、足元にドロップしました"
                            : "§e郵便が使えないため足元にドロップしました");
            return true;
        }
        return persistPendingEncoded(playerId, encoded);
    }

    private boolean persistPending(UUID playerId, ItemStack stack) {
        try {
            String encoded = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
            return persistPendingEncoded(playerId, encoded);
        } catch (RuntimeException ex) {
            logger.warning("Failed to serialize pending combat reward player=" + playerId + ": " + ex.getMessage());
            return false;
        }
    }

    synchronized boolean persistPendingEncoded(UUID playerId, String encoded) {
        if (playerId == null || encoded == null || encoded.isBlank()) {
            return false;
        }
        try {
            YamlConfiguration yaml = pendingFile.isFile()
                    ? YamlConfiguration.loadConfiguration(pendingFile)
                    : new YamlConfiguration();
            String key = "pending." + playerId;
            List<String> list = new ArrayList<>(yaml.getStringList(key));
            list.add(encoded);
            yaml.set(key, list);
            if (!savePendingYaml(yaml)) {
                return false;
            }
            logger.info("Persisted offline combat reward to pending-rewards.yml player=" + playerId);
            return true;
        } catch (RuntimeException ex) {
            logger.warning("Failed to persist pending combat reward player=" + playerId + ": " + ex.getMessage());
            return false;
        }
    }

    static String buildItemRewardPayload(int amount, String encodedBase64) {
        return "{\"id\":\"fugu:skill_item\",\"count\":"
                + Math.max(1, amount)
                + ",\"item_b64\":\""
                + encodedBase64
                + "\"}";
    }

    static boolean canReceiveDirectInventory(Player player) {
        return player != null
                && canDropAtFeet(player.isOnline(), player.getGameMode() == GameMode.SPECTATOR, player.isDead());
    }

    static boolean canDropAtFeet(Player player) {
        return player != null
                && canDropAtFeet(player.isOnline(), player.getGameMode() == GameMode.SPECTATOR, player.isDead());
    }

    static boolean canDropAtFeet(boolean online, boolean spectator, boolean dead) {
        return online && !spectator && !dead;
    }

    static boolean dispatchOnMain(
            boolean primaryThread,
            boolean pluginEnabled,
            Runnable scheduleMain,
            Runnable runDirect,
            Runnable onFallbackOffMain) {
        if (primaryThread) {
            if (runDirect != null) {
                runDirect.run();
            }
            return true;
        }
        if (pluginEnabled && scheduleMain != null) {
            scheduleMain.run();
            return true;
        }
        if (onFallbackOffMain != null) {
            onFallbackOffMain.run();
        }
        return false;
    }

    private void runMain(Runnable task) {
        if (task == null) {
            return;
        }
        dispatchOnMain(
                Bukkit.getServer() != null && Bukkit.isPrimaryThread(),
                plugin != null && plugin.isEnabled(),
                () -> plugin.getServer().getScheduler().runTask(plugin, task),
                task,
                () -> logger.info("combat mailbox notification skipped off-main (plugin inactive)"));
    }

    private void runMainOrPersist(UUID playerId, String encoded, Runnable task) {
        dispatchOnMain(
                Bukkit.getServer() != null && Bukkit.isPrimaryThread(),
                plugin != null && plugin.isEnabled(),
                () -> plugin.getServer().getScheduler().runTask(plugin, task),
                task,
                () -> {
                    if (!persistPendingEncoded(playerId, encoded)) {
                        logger.warning("combat mailbox off-main fallback persist failed player=" + playerId);
                    }
                });
    }

    private boolean savePendingYaml(YamlConfiguration yaml) {
        Path target = pendingFile.toPath();
        Path temp = target.resolveSibling(pendingFile.getName() + ".tmp");
        try {
            if (dataFolder != null && !dataFolder.exists() && !dataFolder.mkdirs()) {
                logger.warning("pending-rewards.yml directory creation failed: " + dataFolder);
                return false;
            }
            yaml.save(temp.toFile());
            try {
                Files.move(
                        temp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.warning("pending-rewards.yml save failed: " + ex.getMessage());
            return false;
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // best-effort cleanup of temp file
            }
        }
    }

    private ControlContext activeContext() {
        ControlPlaneService plane = service(ControlPlaneService.class);
        if (plane == null || plane.status().localState() != CoreLocalState.ACTIVE) {
            return null;
        }
        return plane.status().adoptedContext().orElse(null);
    }

    private <T> T service(Class<T> type) {
        RegisteredServiceProvider<T> registration =
                Bukkit.getServicesManager().getRegistration(type);
        return registration == null ? null : registration.getProvider();
    }
}
