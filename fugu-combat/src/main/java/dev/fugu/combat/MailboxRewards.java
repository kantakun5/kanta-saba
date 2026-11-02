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
    private final JavaPlugin plugin;
    private final Logger logger;
    private final CombatConfig config;

    public MailboxRewards(JavaPlugin plugin, CombatConfig config) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.config = config;
    }

    public void grantSkillItem(UUID playerId, ItemStack stack, String idempotencyKey) {
        if (playerId == null || stack == null || stack.getType().isAir()) {
            return;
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
                return;
            }
            ItemStack overflow = leftover.values().iterator().next();
            mail(playerId, overflow, idempotencyKey, online);
            return;
        }
        mail(playerId, one, idempotencyKey, null);
    }

    private void mail(UUID playerId, ItemStack stack, String idempotencyKey, Player onlineHint) {
        OperationService operations = service(OperationService.class);
        ControlContext context = activeContext();
        if (operations == null || context == null) {
            logger.warning("combat mailbox skipped (Core inactive) player=" + playerId);
            fallback(playerId, stack, onlineHint);
            return;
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
            fallback(playerId, stack, onlineHint);
            return;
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
            fallback(playerId, stack, onlineHint);
            return;
        }
        Player player = onlineHint == null ? Bukkit.getPlayer(playerId) : onlineHint;
        if (player != null && player.isOnline()) {
            player.sendMessage("§dインベントリが満杯のため郵便に送りました: /fugu claim");
        }
    }

    private void fallback(UUID playerId, ItemStack stack, Player onlineHint) {
        Player player = onlineHint == null ? Bukkit.getPlayer(playerId) : onlineHint;
        if (player != null && player.isOnline()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack.clone());
            player.sendMessage("§e郵便が使えないため足元にドロップしました");
        } else {
            logger.warning("combat reward lost (offline and Core inactive) player=" + playerId);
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
