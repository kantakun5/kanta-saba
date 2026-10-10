package dev.fugu.playerux;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Pay + reclaim selected escrow items (D-035). */
public final class DeathKeepService {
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
        if (!escrow.isOpen()) {
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "この escrow は既に処理済みです",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
            return false;
        }
        if (paying.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            return false;
        }
        List<ItemStack> selected = escrow.selectedItems();
        if (selected.isEmpty()) {
            paying.remove(player.getUniqueId());
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "保持するアイテムを選択してください",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
            return false;
        }
        DeathKeepPricing.SelectionQuote quote = pricing.quoteSelection(selected);
        if (quote.totalMinor() <= 0L) {
            paying.remove(player.getUniqueId());
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "料金を計算できません（Oracle停止）",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
            return false;
        }
        String idem = escrow.escrowId() + "-" + System.nanoTime();
        plugin.economy()
                .chargeAsync(
                        player.getUniqueId(),
                        plugin.treasuryUuid(),
                        quote.totalMinor(),
                        "deathkeep",
                        idem,
                        ok -> {
                            paying.remove(player.getUniqueId());
                            if (!ok) {
                                FuguPlayerUxPlugin.syncMessage(
                                        plugin,
                                        player.getUniqueId(),
                                        "§cふぐコインが足りないか、決済に失敗しました");
                                return;
                            }
                            if (!escrow.trySettle()) {
                                FuguPlayerUxPlugin.syncMessage(
                                        plugin,
                                        player.getUniqueId(),
                                        "§e決済は完了しています。アイテムは既に処理済みです");
                                return;
                            }
                            if (player.isOnline()) {
                                giveItems(player, selected);
                                player.closeInventory();
                            } else {
                                store.dropItems(escrow, selected);
                            }
                            store.closeAfterPaid(escrow);
                            FuguPlayerUxPlugin.syncMessage(
                                    plugin,
                                    player.getUniqueId(),
                                    "§a選択した "
                                            + selected.size()
                                            + " 個を "
                                            + pricing.formatMinor(quote.totalMinor())
                                            + " coin で取り戻しました");
                        });
        return true;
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
