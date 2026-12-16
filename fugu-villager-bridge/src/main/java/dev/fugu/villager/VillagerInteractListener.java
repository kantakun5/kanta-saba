package dev.fugu.villager;

import dev.fugu.api.trader.TraderStateService;
import java.util.OptionalLong;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * Face-to-face fixed-trader interaction. Unlocks go through the authoritative NPC registry +
 * Core encounter TX (B-238 design §5.2): only a registry-matched NPC at the player's exact
 * current position (distance/aliveness/world sampled now, Core-owned connection epoch) can
 * grant remote access, and an unconfirmed outcome stays unknown rather than being inferred.
 */
public final class VillagerInteractListener implements Listener {
    private final FuguVillagerBridgePlugin plugin;

    public VillagerInteractListener(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (!plugin.getConfig().getBoolean("enabled", true)) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (!(event.getRightClicked() instanceof AbstractVillager villager)) {
            return;
        }
        Player player = event.getPlayer();
        event.setCancelled(true);
        var fixed = plugin.traders().definition(villager);
        if (fixed.isPresent()) {
            TraderDefinition def = fixed.get();
            attemptFaceUnlock(player, villager, def, () -> openFixedTrader(player, villager, def));
            return;
        }
        plugin.tradeGui().openVanilla(player, villager, 0);
    }

    private void attemptFaceUnlock(
            Player player, AbstractVillager villager, TraderDefinition def, Runnable afterUnlock) {
        TraderUnlockVerifier verifier = plugin.traderUnlockVerifier();
        TraderAuthorityStore authority = plugin.traderAuthorityStore();
        if (verifier == null || authority == null) {
            // Gate-3 P1-2: no legacy synchronous unlock fallback. Without equipment-orders.db
            // there is no encounter audit and no V15 encounter id, so the unlock is refused
            // (fail-closed); face-to-face trade itself is unaffected.
            player.sendMessage(
                    Component.text(
                            "解放機能が利用できません。管理者に確認してください",
                            NamedTextColor.RED));
            afterUnlock.run();
            return;
        }
        var active = authority.findActive(def.id());
        if (active.isEmpty()
                || !active.get().npcEntityUuid().equals(villager.getUniqueId().toString())) {
            player.sendMessage(
                    Component.text(
                            def.displayName()
                                    + " は正式登録されていないNPCです。管理者に登録を依頼してください",
                            NamedTextColor.RED));
            afterUnlock.run();
            return;
        }
        OptionalLong connectionEpoch = plugin.currentConnectionEpoch(player.getUniqueId());
        if (connectionEpoch.isEmpty()) {
            player.sendMessage(
                    Component.text("接続状態を確認できないため解放できませんでした", NamedTextColor.RED));
            afterUnlock.run();
            return;
        }
        Location playerLoc = player.getLocation();
        Location npcLoc = villager.getLocation();
        boolean sameWorld =
                playerLoc.getWorld() != null
                        && npcLoc.getWorld() != null
                        && playerLoc.getWorld().equals(npcLoc.getWorld());
        double distance = sameWorld ? playerLoc.distance(npcLoc) : Double.MAX_VALUE;
        TraderUnlockVerifier.EncounterRequest request =
                new TraderUnlockVerifier.EncounterRequest(
                        player.getUniqueId(),
                        def.id(),
                        villager.getUniqueId(),
                        active.get().regGen(),
                        connectionEpoch.getAsLong(),
                        npcLoc.getWorld() == null ? "" : npcLoc.getWorld().getName(),
                        npcLoc.getX(),
                        npcLoc.getY(),
                        npcLoc.getZ(),
                        distance,
                        villager.isValid() && !villager.isDead(),
                        sameWorld);
        verifier
                .verifyAsync(request)
                .whenComplete(
                        (outcome, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (player.isOnline()
                                                            && outcome != null
                                                            && outcome.isPresent()) {
                                                        onUnlockOutcome(player, def, outcome.get());
                                                    }
                                                    afterUnlock.run();
                                                }));
    }

    private void onUnlockOutcome(
            Player player, TraderDefinition def, TraderStateService.EncounterOutcome outcome) {
        switch (outcome) {
            case NEWLY_UNLOCKED ->
                    player.sendMessage(
                            Component.text(
                                    def.displayName() + " を /shop から遠隔利用できるようになりました！",
                                    NamedTextColor.GREEN));
            case ALREADY_UNLOCKED -> {
                // Already unlocked previously; no announcement (unchanged legacy behavior).
            }
            case REJECTED_STALE_PRECONDITION ->
                    player.sendMessage(
                            Component.text(
                                    "解放条件が変わっていました。もう一度お話しかけてください",
                                    NamedTextColor.YELLOW));
        }
    }

    private void openFixedTrader(Player player, AbstractVillager villager, TraderDefinition def) {
        if (plugin.shopBridge() != null && plugin.shopBridge().isCompanionCapable(player)) {
            plugin.shopBridge().openTrader(player, def, "BUY", 0);
            return;
        }
        plugin.tradeGui()
                .openTrader(player, villager.getUniqueId(), def, VillagerTradeGui.Tab.BUY, 0);
    }
}
