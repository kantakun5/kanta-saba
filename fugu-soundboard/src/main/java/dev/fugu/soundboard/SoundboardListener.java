package dev.fugu.soundboard;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Assigned horns use a silent instrument ({@link SilentHorn}) so the client prediction of
 * {@code InstrumentItem.use} has volume 0 and skips playback. This listener still cancels the
 * air-use so the server does not broadcast that silent sound ({@code entity_sound_effect} within
 * 16 blocks) or start the vanilla cooldown. The chosen sound is a positioned {@code sound_effect}.
 */
final class SoundboardListener implements Listener {
    private final FuguSoundboardPlugin plugin;

    SoundboardListener(FuguSoundboardPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onUse(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (action == Action.RIGHT_CLICK_BLOCK
                && event.getClickedBlock() != null
                && event.getClickedBlock().getType().isInteractable()) {
            return;
        }
        if (event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        SoundboardRuntime runtime = plugin.runtime();
        if (runtime == null) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        EquipmentSlot hand = event.getHand();
        if (hand == null) {
            return;
        }
        ItemStack stack = handItem(player, hand);
        if (stack.getType() != Material.GOAT_HORN) {
            return;
        }
        String key = runtime.horns.readSound(stack);
        if (key == null) {
            return;
        }
        if (!runtime.known(key)) {
            runtime.horns.restore(stack);
            putHand(player, hand, stack);
            return;
        }
        event.setCancelled(true);
        event.setUseItemInHand(Event.Result.DENY);
        player.clearActiveItem();
        if (!runtime.repeats.accept(player.getUniqueId(), System.currentTimeMillis(), runtime.settings.repeatWindowMillis)) {
            return;
        }
        String sound = runtime.playback.sound(runtime.byKey, key);
        if (sound == null) {
            return;
        }
        runtime.playback.playToListeners(player, sound);
    }

    @EventHandler(ignoreCancelled = false)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof SoundboardGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        SoundboardRuntime runtime = plugin.runtime();
        if (runtime == null) {
            return;
        }
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        String pageAction = runtime.gui.pageAction(event.getCurrentItem());
        if (pageAction != null) {
            if ("close".equals(pageAction)) {
                player.closeInventory();
                plugin.getServer()
                        .getScheduler()
                        .runTask(
                                plugin,
                                () -> {
                                    if (player.isOnline()
                                            && plugin.getServer()
                                                    .getPluginManager()
                                                    .isPluginEnabled("FuguCommandHub")) {
                                        player.performCommand("menu");
                                    }
                                });
                return;
            }
            int delta = "prev".equals(pageAction) ? -1 : "next".equals(pageAction) ? 1 : 0;
            if (delta != 0) {
                ItemStack stack = handItem(player, holder.horn());
                String currentKey =
                        stack != null && stack.getType() == Material.GOAT_HORN
                                ? runtime.horns.readSound(stack)
                                : null;
                runtime.gui.turnPage(
                        player,
                        delta,
                        runtime.sounds,
                        currentKey,
                        runtime.horns.volumeSelf(player),
                        runtime.horns.volumeOthers(player));
            }
            return;
        }
        String target = runtime.gui.volumeTarget(event.getCurrentItem());
        if (target != null) {
            ClickType click = event.getClick();
            if (click == ClickType.LEFT || click == ClickType.SHIFT_LEFT) {
                changeVolume(player, runtime, holder, target, PlayerVolumes.GUI_STEP);
            } else if (click == ClickType.RIGHT || click == ClickType.SHIFT_RIGHT) {
                changeVolume(player, runtime, holder, target, -PlayerVolumes.GUI_STEP);
            }
            return;
        }
        String key = runtime.gui.soundKey(event.getCurrentItem());
        if (key == null || !runtime.known(key)) {
            return;
        }
        if (event.getClick().isLeftClick()) {
            assign(player, runtime, holder.horn(), key);
            return;
        }
        if (event.getClick().isRightClick()) {
            String sound = runtime.playback.sound(runtime.byKey, key);
            if (sound != null) {
                runtime.playback.preview(player, sound);
            }
        }
    }

    @EventHandler(ignoreCancelled = false)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof SoundboardGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = false)
    public void onCreative(InventoryCreativeEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof SoundboardGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        SoundboardRuntime runtime = plugin.runtime();
        if (runtime != null) {
            runtime.repeats.forget(event.getPlayer().getUniqueId());
        }
    }

    private void assign(Player player, SoundboardRuntime runtime, HeldHorn horn, String key) {
        if (horn == null) {
            player.sendMessage(SoundboardMessages.failure(SoundboardTexts.needHorn()));
            return;
        }
        ItemStack stack = handItem(player, horn);
        if (stack.getType() != Material.GOAT_HORN) {
            player.sendMessage(SoundboardMessages.failure(SoundboardTexts.needHorn()));
            return;
        }
        if (!runtime.horns.assign(stack, key)) {
            player.sendMessage(SoundboardMessages.failure(SoundboardTexts.needHorn()));
            return;
        }
        putHand(player, horn, stack);
        player.sendMessage(SoundboardMessages.success(SoundboardTexts.assigned(displayName(runtime, key))));
        runtime.gui.refresh(
                player,
                runtime.sounds,
                key,
                runtime.horns.volumeSelf(player),
                runtime.horns.volumeOthers(player));
    }

    private void changeVolume(
            Player player, SoundboardRuntime runtime, SoundboardGui.Holder holder, String target, int delta) {
        int min = runtime.settings.minVolume;
        int max = runtime.settings.maxVolume;
        boolean self = "self".equals(target);
        int current = self ? runtime.horns.volumeSelf(player) : runtime.horns.volumeOthers(player);
        int next = PlayerVolumes.step(current, delta, min, max);
        if (self) {
            runtime.horns.setSelf(player, next);
            player.sendMessage(SoundboardMessages.success(
                    next == 0 ? SoundboardTexts.volumeMutedSelf() : SoundboardTexts.volumeSetSelf(next)));
        } else {
            runtime.horns.setOthers(player, next);
            player.sendMessage(SoundboardMessages.success(
                    next == 0 ? SoundboardTexts.volumeMutedOthers() : SoundboardTexts.volumeSetOthers(next)));
        }
        ItemStack stack = handItem(player, holder.horn());
        String currentKey = stack.getType() == Material.GOAT_HORN ? runtime.horns.readSound(stack) : null;
        runtime.gui.refresh(
                player,
                runtime.sounds,
                currentKey,
                runtime.horns.volumeSelf(player),
                runtime.horns.volumeOthers(player));
    }

    private static ItemStack handItem(Player player, EquipmentSlot hand) {
        if (hand == EquipmentSlot.OFF_HAND) {
            return player.getInventory().getItemInOffHand();
        }
        return player.getInventory().getItemInMainHand();
    }

    private static ItemStack handItem(Player player, HeldHorn horn) {
        if (horn == null) {
            return ItemStack.empty();
        }
        if (horn.hand == EquipmentSlot.OFF_HAND) {
            return player.getInventory().getItemInOffHand();
        }
        ItemStack stack = player.getInventory().getItem(horn.hotbarSlot);
        return stack == null ? ItemStack.empty() : stack;
    }

    private static void putHand(Player player, EquipmentSlot hand, ItemStack stack) {
        if (hand == EquipmentSlot.OFF_HAND) {
            player.getInventory().setItemInOffHand(stack);
        } else {
            player.getInventory().setItemInMainHand(stack);
        }
    }

    private static void putHand(Player player, HeldHorn horn, ItemStack stack) {
        if (horn.hand == EquipmentSlot.OFF_HAND) {
            player.getInventory().setItemInOffHand(stack);
        } else {
            player.getInventory().setItem(horn.hotbarSlot, stack);
        }
    }

    private static String displayName(SoundboardRuntime runtime, String key) {
        String custom = runtime.custom.displayName(key);
        return custom == null || custom.isBlank() ? SoundboardTexts.displayName(key) : custom;
    }
}
