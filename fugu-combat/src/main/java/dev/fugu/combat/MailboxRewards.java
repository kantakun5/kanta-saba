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
import java.util.Base64;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Skill items go to inventory first, then to the FuguCore mailbox when full/offline. */
public final class MailboxRewards {
    private final Logger logger;
    private final CombatConfig config;
    private final PendingSkillBox pendingBox;

    public MailboxRewards(JavaPlugin plugin, CombatConfig config) {
        this(
                plugin.getLogger(),
                config,
                new PendingSkillBox(plugin.getDataFolder(), plugin.getLogger()));
    }

    /** Test seam: lets a test drive {@link #fallback} without a running Bukkit server. */
    MailboxRewards(Logger logger, CombatConfig config, PendingSkillBox pendingBox) {
        this.logger = logger;
        this.config = config;
        this.pendingBox = pendingBox;
    }

    public int deliverPending(Player player) {
        return pendingBox.deliver(player);
    }

    /**
     * Grants a skill item to inventory, Core mailbox, or durable {@link PendingSkillBox} fallback.
     * Returns {@code true} only when the item is delivered or durably persisted (BUG-032).
     */
    public boolean grantSkillItem(UUID playerId, ItemStack stack, String idempotencyKey) {
        if (playerId == null || stack == null || stack.getType().isAir()) {
            return false;
        }
        ItemStack one = stack.clone();
        one.setAmount(1);
        Player online = Bukkit.getPlayer(playerId);
        if (online != null
                && online.isOnline()
                && online.getGameMode() != GameMode.SPECTATOR) {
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
        return mail(playerId, one, idempotencyKey, null);
    }

    private boolean mail(UUID playerId, ItemStack stack, String idempotencyKey, Player onlineHint) {
        OperationService operations = service(OperationService.class);
        ControlContext context = activeContext();
        if (operations == null || context == null) {
            logger.warning("combat mailbox skipped (Core inactive) player=" + playerId);
            return fallback(playerId, stack, idempotencyKey, onlineHint);
        }
        String payload;
        try {
            String encoded = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
            payload =
                    "{\"id\":\"fugu:skill_item\",\"count\":1,\"item_b64\":\""
                            + encoded
                            + "\"}";
        } catch (RuntimeException ex) {
            logger.warning("combat item serialize failed player=" + playerId + ": " + ex.getMessage());
            return fallback(playerId, stack, idempotencyKey, onlineHint);
        }
        RewardDefinition definition =
                new RewardDefinition(
                        "combat_skill_item", 1, config.currencyId(), 0L, "item", payload);
        OperationService.OperationResult result =
                new RewardGrantService(operations)
                        .grant(
                                new IdempotencyKey(idempotencyKey),
                                new PlayerId(playerId.toString()),
                                definition,
                                context);
        if (result.errorCode() != FuguErrorCode.OK) {
            logger.warning(
                    "combat mailbox grant failed player="
                            + playerId
                            + " code="
                            + result.errorCode());
            return fallback(playerId, stack, idempotencyKey, onlineHint);
        }
        Player player = onlineHint == null ? Bukkit.getPlayer(playerId) : onlineHint;
        if (player != null && player.isOnline()) {
            player.sendMessage("§dインベントリが満杯のため郵便に送りました: /fugu claim");
        }
        return true;
    }

    boolean fallback(UUID playerId, ItemStack stack, String idempotencyKey, Player onlineHint) {
        boolean saved = pendingBox.enqueueOnce(idempotencyKey, playerId, stack);
        Player player = onlineHint == null ? Bukkit.getPlayer(playerId) : onlineHint;
        if (saved) {
            if (player != null && player.isOnline()) {
                player.sendMessage("§e郵便が使えないため報酬箱へ一時保管しました（再ログイン時に自動受取）");
            }
            return true;
        }
        // BUG-032 / P-016: never drop the reward at the player's feet and report success. The
        // caller must not confirm the pity counter or the reward when nothing was persisted.
        logger.warning(
                "combat reward could not be stored (pending box save failed) player=" + playerId);
        if (player != null && player.isOnline()) {
            player.sendMessage("§c報酬の保存に失敗しました。ピティ/報酬は確定せず、次回の撃破で再抽選します");
        }
        return false;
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
