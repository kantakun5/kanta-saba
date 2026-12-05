package dev.fugu.playerux;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Pay + reclaim selected escrow items (D-035). */
public final class DeathKeepService {
    enum PostChargeDecision {
        FAILED_NO_REFUND,
        REFUND_EXPIRED,
        REFUND_PLAYER_UNAVAILABLE,
        REFUND_ALREADY_SETTLED,
        DELIVER
    }

    private final FuguPlayerUxPlugin plugin;
    private final DeathEscrowStore store;
    private final DeathKeepPricing pricing;
    private final ConcurrentHashMap<UUID, Boolean> paying = new ConcurrentHashMap<>();

    public DeathKeepService(FuguPlayerUxPlugin plugin, DeathEscrowStore store, DeathKeepPricing pricing) {
        this.plugin = plugin;
        this.store = store;
        this.pricing = pricing;
    }

    public boolean isPaying(UUID playerId) {
        return paying.containsKey(playerId);
    }

    public boolean beginPay(Player player, DeathEscrow escrow) {
        if (player == null || escrow == null || !player.isOnline() || player.isDead()) {
            return false;
        }
        if (!escrow.isOpen()) {
            player.sendMessage(Component.text(
                    "この escrow は既に処理済みです", NamedTextColor.RED));
            return false;
        }
        UUID playerId = player.getUniqueId();
        if (paying.putIfAbsent(playerId, Boolean.TRUE) != null) {
            player.sendMessage(Component.text("決済処理中です…", NamedTextColor.RED));
            return false;
        }
        if (!escrow.tryStartPaying()) {
            paying.remove(playerId);
            player.sendMessage(Component.text("決済処理中です…", NamedTextColor.RED));
            return false;
        }
        boolean handed = false;
        try {
            DeathEscrow.SelectionSnapshot snapshot = escrow.snapshotSelection();
            List<ItemStack> selected = snapshot.selected();
            List<ItemStack> unselected = snapshot.unselected();
            if (selected.isEmpty()) {
                player.sendMessage(Component.text(
                        "保持するアイテムを選択してください", NamedTextColor.RED));
                return false;
            }
            DeathKeepPricing.SelectionQuote quote = pricing.quoteSelection(selected);
            if (quote.totalMinor() <= 0L) {
                player.sendMessage(Component.text(
                        "料金を計算できません", NamedTextColor.RED));
                return false;
            }
            String idemSuffix = escrow.escrowId() + "-" + System.nanoTime() + "-" + UUID.randomUUID();
            long chargeMinor = quote.totalMinor();
            plugin.economy()
                    .chargeSinkAsync(
                            playerId,
                            chargeMinor,
                            "death_keep",
                            idemSuffix,
                            ok ->
                                    handlePostCharge(
                                            playerId,
                                            escrow,
                                            selected,
                                            unselected,
                                            chargeMinor,
                                            idemSuffix,
                                            ok));
            handed = true;
            return true;
        } finally {
            if (!handed) {
                escrow.finishPaying();
                paying.remove(playerId);
            }
        }
    }

    private void handlePostCharge(
            UUID playerId,
            DeathEscrow escrow,
            List<ItemStack> selected,
            List<ItemStack> unselected,
            long chargeMinor,
            String idemSuffix,
            boolean chargeOk) {
        escrow.finishPaying();
        paying.remove(playerId);
        if (!chargeOk) {
            FuguPlayerUxPlugin.syncMessage(
                    plugin, playerId, "§cふぐコインが足りないか、決済に失敗しました");
            return;
        }
        Player live = Bukkit.getPlayer(playerId);
        boolean playerAvailable = live != null && live.isOnline() && !live.isDead();
        boolean escrowOpen = escrow.isOpen();
        boolean settled = escrowOpen && playerAvailable && escrow.trySettle();
        PostChargeDecision decision =
                decidePostCharge(true, escrowOpen, playerAvailable, settled);
        switch (decision) {
            case FAILED_NO_REFUND -> FuguPlayerUxPlugin.syncMessage(
                    plugin, playerId, "§cふぐコインが足りないか、決済に失敗しました");
            case REFUND_EXPIRED -> {
                if (escrow.status() == DeathEscrow.Status.OPEN) {
                    store.dropAllAndClose(escrow);
                }
                plugin.economy()
                        .refundSinkAsync(
                                playerId, chargeMinor, "death_keep_refund", "refund-" + idemSuffix);
                FuguPlayerUxPlugin.syncMessage(
                        plugin, playerId, "§e保管期限切れのため決済を全額返金しました");
            }
            case REFUND_PLAYER_UNAVAILABLE -> {
                plugin.economy()
                        .refundSinkAsync(
                                playerId, chargeMinor, "death_keep_refund", "refund-" + idemSuffix);
                if (live != null && live.isOnline()) {
                    live.sendMessage("§e死亡または状態変化のため決済を全額返金しました");
                }
            }
            case REFUND_ALREADY_SETTLED -> {
                plugin.economy()
                        .refundSinkAsync(
                                playerId, chargeMinor, "death_keep_refund", "refund-" + idemSuffix);
                FuguPlayerUxPlugin.syncMessage(
                        plugin, playerId, "§e既に処理済みのため決済を全額返金しました");
            }
            case DELIVER -> {
                giveItems(live, selected);
                store.closeAfterPaid(escrow, unselected);
                live.closeInventory();
                FuguPlayerUxPlugin.syncMessage(
                        plugin,
                        playerId,
                        "§a選択した "
                                + selected.size()
                                + " 個を "
                                + pricing.formatMinor(chargeMinor)
                                + " coin で取り戻しました");
            }
        }
    }

    static PostChargeDecision decidePostCharge(
            boolean chargeOk,
            boolean escrowOpen,
            boolean playerAvailable,
            boolean settled) {
        if (!chargeOk) {
            return PostChargeDecision.FAILED_NO_REFUND;
        }
        if (!escrowOpen) {
            return PostChargeDecision.REFUND_EXPIRED;
        }
        if (!playerAvailable) {
            return PostChargeDecision.REFUND_PLAYER_UNAVAILABLE;
        }
        if (!settled) {
            return PostChargeDecision.REFUND_ALREADY_SETTLED;
        }
        return PostChargeDecision.DELIVER;
    }

    private void giveItems(Player player, List<ItemStack> items) {
        for (ItemStack stack : items) {
            if (DeathKeepPricing.isEmpty(stack)) {
                continue;
            }
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
            for (ItemStack rest : leftover.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), rest);
            }
        }
    }
}
