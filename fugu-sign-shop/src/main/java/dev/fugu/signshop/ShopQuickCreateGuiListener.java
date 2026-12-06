package dev.fugu.signshop;

import java.util.OptionalLong;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

/** Click/drag handler for {@link ShopQuickCreateGui}; cancels all item movement. */
public final class ShopQuickCreateGuiListener implements Listener {
    private final SignShopPlugin plugin;
    private final ShopQuickCreateGui gui;

    public ShopQuickCreateGuiListener(SignShopPlugin plugin, ShopQuickCreateGui gui) {
        this.plugin = plugin;
        this.gui = gui;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof ShopQuickCreateGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        ClickType click = event.getClick();
        if (click != ClickType.LEFT
                && click != ClickType.RIGHT
                && click != ClickType.SHIFT_LEFT
                && click != ClickType.SHIFT_RIGHT) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        boolean shift = click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT;
        ShopQuickCreateGui.SessionState state = holder.state;
        if (state.submitted) {
            return;
        }
        OptionalLong oracleOpt =
                gui.pricing() != null
                        ? gui.pricing().liveOracleQuoteMinor(state.template)
                        : OptionalLong.empty();
        long oracleMinor = oracleOpt.orElse(0L);

        int slot = event.getSlot();
        if (slot != ShopQuickCreateGui.SLOT_DELETE && state.deleteArmed) {
            state.deleteArmed = false;
            state.deleteArmedAtMs = 0L;
        }
        switch (slot) {
            case ShopQuickCreateGui.SLOT_MODE -> {
                state.toggleShopMode();
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_ORACLE -> {
                state.toggleOracle(oracleMinor);
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_PRICE_DISPLAY -> {
                if (oracleMinor > 0L) {
                    state.matchOracleAsManual(oracleMinor);
                    ShopQuickCreateGui.playClick(player);
                    repaint(player, holder);
                }
            }
            case ShopQuickCreateGui.SLOT_MINUS_LARGE -> {
                state.applyMajorDelta(shift ? -10_000L : -1_000L, oracleMinor);
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_MINUS_MED -> {
                state.applyMajorDelta(shift ? -500L : -100L, oracleMinor);
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_MINUS_SMALL -> {
                state.applyMajorDelta(shift ? -1L : -10L, oracleMinor);
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_PLUS_SMALL -> {
                state.applyMajorDelta(shift ? 1L : 10L, oracleMinor);
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_PLUS_MED -> {
                state.applyMajorDelta(shift ? 500L : 100L, oracleMinor);
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_PLUS_LARGE -> {
                state.applyMajorDelta(shift ? 10_000L : 1_000L, oracleMinor);
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_PRESET_10 -> applyPreset(player, holder, 10L);
            case ShopQuickCreateGui.SLOT_PRESET_50 -> applyPreset(player, holder, 50L);
            case ShopQuickCreateGui.SLOT_PRESET_100 -> applyPreset(player, holder, 100L);
            case ShopQuickCreateGui.SLOT_PRESET_500 -> applyPreset(player, holder, 500L);
            case ShopQuickCreateGui.SLOT_PRESET_1000 -> applyPreset(player, holder, 1_000L);
            case ShopQuickCreateGui.SLOT_PRESET_5000 -> applyPreset(player, holder, 5_000L);
            case ShopQuickCreateGui.SLOT_SWAP_ITEM -> {
                if (state.guiMode != ShopQuickCreateGui.GuiMode.MANAGE) {
                    return;
                }
                ItemStack hand = player.getInventory().getItemInMainHand();
                if (hand == null || ItemNames.isAir(hand.getType())) {
                    player.sendMessage("変更先のアイテムをメインハンドに持ってください");
                    return;
                }
                String reject = ShopItemRules.rejectReason(hand);
                if (reject != null) {
                    player.sendMessage(reject);
                    return;
                }
                ItemStack next = hand.clone();
                next.setAmount(1);
                state.template = next;
                state.deleteArmed = false;
                ShopQuickCreateGui.playClick(player);
                repaint(player, holder);
            }
            case ShopQuickCreateGui.SLOT_DELETE -> {
                if (state.guiMode != ShopQuickCreateGui.GuiMode.MANAGE) {
                    return;
                }
                long now = System.currentTimeMillis();
                if (!state.deleteArmed || (now - state.deleteArmedAtMs) > 5_000L) {
                    state.deleteArmed = true;
                    state.deleteArmedAtMs = now;
                    ShopQuickCreateGui.playClick(player);
                    repaint(player, holder);
                    return;
                }
                if ((now - state.deleteArmedAtMs) < 300L) {
                    return;
                }
                state.submitted = true;
                ShopQuickCreateGui.playClick(player);
                runNextTick(
                        player,
                        () -> {
                            player.closeInventory();
                            if (plugin != null && state.existingShopId != null) {
                                plugin.deleteShopFromGui(player, state.existingShopId);
                            }
                        });
            }
            case ShopQuickCreateGui.SLOT_CANCEL -> {
                state.submitted = true;
                ShopQuickCreateGui.playClick(player);
                runNextTick(player, player::closeInventory);
            }
            case ShopQuickCreateGui.SLOT_CONFIRM -> {
                state.submitted = true;
                runNextTick(
                        player,
                        () -> {
                            player.closeInventory();
                            if (plugin == null) {
                                return;
                            }
                            boolean ok =
                                    state.guiMode == ShopQuickCreateGui.GuiMode.CREATE
                                            ? plugin.createShopFromGui(player, state)
                                            : plugin.updateShopFromGui(player, state);
                            if (ok) {
                                ShopQuickCreateGui.playSuccess(player);
                            }
                        });
            }
            default -> {}
        }
    }

    private void applyPreset(Player player, ShopQuickCreateGui.Holder holder, long major) {
        holder.state.setPresetMajor(major);
        ShopQuickCreateGui.playClick(player);
        repaint(player, holder);
    }

    private void repaint(Player player, ShopQuickCreateGui.Holder holder) {
        if (holder.inventory != null) {
            gui.paint(player, holder.state, holder.inventory);
        }
    }

    private void runNextTick(Player player, Runnable action) {
        if (plugin == null) {
            if (player.isOnline()) {
                action.run();
            }
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                action.run();
                            }
                        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ShopQuickCreateGui.Holder) {
            event.setCancelled(true);
        }
    }
}
