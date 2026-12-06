package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Pet gear clicks, damage, death drops, and the fox's mouth item.
 * The top inventory is never handled by vanilla. PDC is written before a taken stack is given
 * to the cursor, so a crash cannot leave the same stack in both places.
 */
public final class PetGearListener implements Listener {
    private final JavaPlugin plugin;
    private final PetGearSettings settings;
    private final PetGearStore store;
    private final PetGearGui gui;
    private final PetGearTexts texts;
    private final PetGearKeys keys;
    private final PetUpgradeStore upgradeStore;
    private final PetUpgradeGui upgradeGui;
    private final Set<UUID> deathHandled = new HashSet<>();

    public PetGearListener(
            JavaPlugin plugin,
            PetGearSettings settings,
            PetGearStore store,
            PetGearGui gui,
            PetGearTexts texts,
            PetGearKeys keys) {
        this(plugin, settings, store, gui, texts, keys, null, null);
    }

    public PetGearListener(
            JavaPlugin plugin,
            PetGearSettings settings,
            PetGearStore store,
            PetGearGui gui,
            PetGearTexts texts,
            PetGearKeys keys,
            PetUpgradeStore upgradeStore,
            PetUpgradeGui upgradeGui) {
        this.plugin = plugin;
        this.settings = settings;
        this.store = store;
        this.gui = gui;
        this.texts = texts;
        this.keys = keys;
        this.upgradeStore = upgradeStore;
        this.upgradeGui = upgradeGui;
    }

    public void resyncLoadedFoxes() {
        resyncLoadedPets();
    }

    public void resyncLoadedPets() {
        for (var world : Bukkit.getWorlds()) {
            for (LivingEntity living : world.getEntitiesByClass(LivingEntity.class)) {
                if (living instanceof Fox fox) {
                    syncFox(fox);
                }
                if (upgradeStore != null && isGearPet(living)) {
                    upgradeStore.applyAttributes(living);
                }
            }
        }
    }

    public void closeAll() {
        for (PetGearGui.Holder holder : gui.sessions()) {
            Entity pet = Bukkit.getEntity(holder.petId());
            Player player = Bukkit.getPlayer(holder.playerId());
            if (pet != null) {
                persistTo(pet, holder, player);
            } else if (player != null) {
                dropExported(player.getLocation(), gui.export(holder.inventory()));
            }
            holder.suppressSave = true;
            if (player != null) {
                player.closeInventory();
            }
        }
        gui.clearSessions();
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof PetGearGui.Holder holder)) {
            return;
        }
        PetGearClicks.Decision decision =
                PetGearClicks.decide(event.getClick(), event.getRawSlot(), top.getSize());
        if (decision == PetGearClicks.Decision.VANILLA) {
            return;
        }
        event.setCancelled(true);
        if (holder.suppressSave) {
            return;
        }
        switch (decision) {
            case CARRY -> onCarry(player, holder, top);
            case UPGRADE -> onUpgrade(player, holder, top);
            case PICKUP_TOGGLE -> onPickupToggle(player, holder, top);
            case GEAR_CURSOR -> onGearCursor(player, holder, top, event.getRawSlot(), event.getCursor());
            case SHIFT_OUT -> onShiftOut(player, holder, top, event.getRawSlot());
            case SHIFT_INTO -> onShiftInto(player, holder, top, event);
            case HOTBAR -> onHotbar(player, holder, top, event.getRawSlot(), event.getHotbarButton());
            case DROP_SLOT -> onDropSlot(player, holder, top, event.getRawSlot());
            case CANCEL, VANILLA -> {}
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof PetGearGui.Holder)) {
            return;
        }
        if (PetGearClicks.dragHitsTop(event.getRawSlots(), top.getSize())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof PetGearGui.Holder holder)) {
            return;
        }
        if (event.getPlayer() instanceof Player player) {
            ItemStack cursor = player.getItemOnCursor();
            if (gui.isDisplay(cursor)) {
                ItemStack clean = gui.strip(cursor);
                player.setItemOnCursor(clean);
            }
        }
        if (holder.suppressSave) {
            gui.endSession(holder.petId());
            return;
        }
        Player player = event.getPlayer() instanceof Player online ? online : null;
        Entity pet = Bukkit.getEntity(holder.petId());
        if (pet == null) {
            if (player != null) {
                dropExported(player.getLocation(), gui.export(holder.inventory()));
                gui.clearGear(holder.inventory());
            }
        } else {
            persistTo(pet, holder, player);
        }
        gui.endSession(holder.petId());
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onDamaged(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof LivingEntity living) || !isGearPet(living)) {
            return;
        }
        if (!PetGearCombat.armorApplies(event.getCause())) {
            return;
        }
        boolean useArmor = settings.enabled() && store.hasAny(living);
        int defenseLv = upgradeStore != null ? upgradeStore.level(living, PetUpgradeType.DEFENSE) : 0;
        if (!useArmor && defenseLv <= 0) {
            return;
        }
        double next = event.getDamage();
        if (useArmor) {
            try {
                ItemStack[] gear = store.read(living);
                next = PetGearCombat.incoming(
                        event,
                        piece(gear, PetGearSlot.HEAD),
                        piece(gear, PetGearSlot.CHEST),
                        piece(gear, PetGearSlot.LEGS));
            } catch (IllegalStateException ignored) {
                next = event.getDamage();
            }
        }
        if (defenseLv > 0) {
            next = upgradeStore.config().applyDefenseReduction(next, defenseLv);
        }
        if (Double.isFinite(next) && next < event.getDamage()) {
            event.setDamage(next);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.NORMAL)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (!PetGearCombat.weaponApplies(event.getCause())) {
            return;
        }
        if (!(event.getDamager() instanceof LivingEntity pet) || !isGearPet(pet)) {
            return;
        }
        double weaponBonus = 0.0d;
        if (settings.enabled() && PetSpecies.canHoldWeapon(pet.getType())) {
            ItemStack weapon = store.readWeapon(pet);
            if (weapon != null) {
                weaponBonus = PetGearItems.weaponBonus(
                        weapon,
                        event.getEntity().getType(),
                        settings.weaponDamageFraction(),
                        settings.weaponEnchantLevelCap());
            }
        }
        double upgradeBonus =
                upgradeStore != null
                        ? upgradeStore.config().attackBonus(upgradeStore.level(pet, PetUpgradeType.ATTACK))
                        : 0.0d;
        double totalBonus = weaponBonus + upgradeBonus;
        if (totalBonus <= 0.0d) {
            return;
        }
        double next = PetGearCombat.outgoing(event.getDamage(), totalBonus);
        if (Double.isFinite(next) && next > event.getDamage()) {
            event.setDamage(next);
        }
    }

    @EventHandler
    public void onDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (!isGearPet(entity)) {
            return;
        }
        PetGearGui.Holder holder = gui.session(entity.getUniqueId());
        if (holder == null && !store.hasAny(entity)) {
            return;
        }
        deathHandled.add(entity.getUniqueId());
        List<ItemStack> gear = takeGear(entity, holder);
        if (entity instanceof Fox) {
            PetGearFox.removeReleasedCopies(event.getDrops(), gear, keys.visual);
        }
        int count = 0;
        for (ItemStack piece : gear) {
            if (piece != null && !piece.isEmpty()) {
                event.getDrops().add(piece);
                count++;
            }
        }
        if (count > 0) {
            tellOwners(entity, count);
        }
    }

    @EventHandler
    public void onRemove(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        if (event.getCause() == EntityRemoveEvent.Cause.DEATH) {
            deathHandled.remove(entity.getUniqueId());
            return;
        }
        PetGearGui.Holder holder = gui.session(entity.getUniqueId());
        if (holder == null) {
            return;
        }
        Player player = Bukkit.getPlayer(holder.playerId());
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            persistTo(entity, holder, player);
            holder.suppressSave = true;
            closeViewer(holder, player);
            return;
        }
        List<ItemStack> gear = takeGear(entity, holder);
        dropStacks(entity.getLocation(), gear);
        if (event.getCause() != EntityRemoveEvent.Cause.DEATH) {
            deathHandled.remove(entity.getUniqueId());
        }
    }

    @EventHandler
    public void onFoxAdd(com.destroystokyo.paper.event.entity.EntityAddToWorldEvent event) {
        Entity entity = event.getEntity();
        if (entity instanceof Fox fox) {
            syncFox(fox);
        }
        if (upgradeStore != null && entity instanceof LivingEntity living && isGearPet(living)) {
            upgradeStore.applyAttributes(living);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onFoxPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Fox fox)) {
            return;
        }
        if (store.readWeapon(fox) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onFoxDrop(EntityDropItemEvent event) {
        if (!(event.getEntity() instanceof Fox fox)) {
            return;
        }
        ItemStack weapon = store.readWeapon(fox);
        if (weapon == null) {
            return;
        }
        ItemStack dropped = event.getItemDrop().getItemStack();
        if (PetGearFox.isVisual(dropped, keys.visual) || dropped.isSimilar(weapon)) {
            event.setCancelled(true);
            if (event.getItemDrop().isValid()) {
                event.getItemDrop().remove();
            }
        }
        PetGearFox.sync(fox, weapon, keys.visual, false);
    }

    private void onUpgrade(Player player, PetGearGui.Holder holder, Inventory top) {
        Entity pet = livePet(player, holder);
        if (pet == null || upgradeGui == null) {
            return;
        }
        persistTo(pet, holder, player);
        player.closeInventory();
        upgradeGui.open(player, pet, true);
    }

    private void onPickupToggle(Player player, PetGearGui.Holder holder, Inventory top) {
        Entity pet = livePet(player, holder);
        if (pet == null || upgradeStore == null) {
            return;
        }
        int pickupLv = upgradeStore.level(pet, PetUpgradeType.PICKUP);
        if (pickupLv <= 0) {
            player.sendMessage(PetGearTexts.plain(
                    "アイテム拾得はまだ解放されていません（隣の「ペット強化」から解放できます）", NamedTextColor.YELLOW));
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.8f);
            return;
        }
        boolean next = !upgradeStore.isPickupEnabled(pet);
        upgradeStore.setPickupEnabled(pet, next);
        gui.refreshPickupToggle(top, pet);
        gui.refreshSummary(top, pet, gui.export(top).gear());
        gui.refreshUpgradeButton(top, pet);
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, next ? 1.3f : 0.8f);
        player.sendMessage(PetGearTexts.plain(
                "ペットのアイテム拾得を " + (next ? "ON" : "OFF") + " にしました",
                next ? NamedTextColor.GREEN : NamedTextColor.GRAY));
    }

    private void onCarry(Player player, PetGearGui.Holder holder, Inventory top) {
        Entity pet = livePet(player, holder);
        if (pet == null) {
            return;
        }
        if (player.getPassengers().contains(pet)) {
            player.removePassenger(pet);
            player.sendMessage(texts.dismounted());
            gui.refreshCarry(top, false);
            return;
        }
        if (!player.getPassengers().isEmpty()) {
            player.sendMessage(texts.handsFull());
            return;
        }
        if (!player.getWorld().equals(pet.getWorld()) || (pet.getVehicle() != null && pet.getVehicle() != player)) {
            player.sendMessage(texts.carryFailed());
            return;
        }
        if (!player.addPassenger(pet)) {
            player.sendMessage(texts.carryFailed());
            return;
        }
        player.sendMessage(texts.carried());
        gui.refreshCarry(top, true);
    }

    private void onGearCursor(
            Player player, PetGearGui.Holder holder, Inventory top, int raw, ItemStack cursor) {
        PetGearSlot slot = PetGearMenu.gearSlot(raw);
        if (slot == null) {
            return;
        }
        Entity pet = livePet(player, holder);
        if (pet == null) {
            return;
        }
        ItemStack current = top.getItem(raw);
        boolean empty = gui.isEmptyGear(current);
        boolean cursorEmpty = cursor == null || cursor.isEmpty();
        if (cursorEmpty && empty) {
            return;
        }
        if (!cursorEmpty && gui.isChrome(cursor)) {
            return;
        }
        if (cursorEmpty) {
            ItemStack clean = gui.strip(current);
            ItemStack previous = current.clone();
            top.setItem(raw, gui.placeholder(slot));
            if (!persistTo(pet, holder, player)) {
                top.setItem(raw, previous);
                player.sendMessage(texts.saveFailed());
                return;
            }
            player.getOpenInventory().setCursor(clean);
            return;
        }
        ItemStack incoming = gui.strip(cursor);
        if (!gearFits(player, pet, slot, incoming)) {
            return;
        }
        ItemStack previousSlot = empty ? null : current.clone();
        ItemStack previousCursor = cursor.clone();
        ItemStack swapped = empty ? null : gui.strip(current);
        top.setItem(raw, gui.display(incoming, slot, pet.getType()));
        player.getOpenInventory().setCursor(null);
        if (!persistTo(pet, holder, player)) {
            top.setItem(raw, previousSlot == null ? gui.placeholder(slot) : previousSlot);
            player.getOpenInventory().setCursor(previousCursor);
            player.sendMessage(texts.saveFailed());
            return;
        }
        if (swapped != null) {
            player.getOpenInventory().setCursor(swapped);
        }
    }

    private void onShiftOut(Player player, PetGearGui.Holder holder, Inventory top, int raw) {
        PetGearSlot slot = PetGearMenu.gearSlot(raw);
        ItemStack current = top.getItem(raw);
        if (slot == null || gui.isEmptyGear(current)) {
            return;
        }
        Entity pet = livePet(player, holder);
        if (pet == null) {
            return;
        }
        ItemStack clean = gui.strip(current);
        if (clean == null) {
            return;
        }
        if (!canFit(player, clean)) {
            player.sendMessage(texts.inventoryFull());
            return;
        }
        ItemStack previous = current.clone();
        top.setItem(raw, gui.placeholder(slot));
        if (!persistTo(pet, holder, player)) {
            top.setItem(raw, previous);
            player.sendMessage(texts.saveFailed());
            return;
        }
        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(clean);
        for (ItemStack left : leftover.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), left);
        }
    }

    private void onShiftInto(Player player, PetGearGui.Holder holder, Inventory top, InventoryClickEvent event) {
        if (event.getClickedInventory() == null) {
            return;
        }
        ItemStack moving = event.getClickedInventory().getItem(event.getSlot());
        if (moving == null || moving.isEmpty() || gui.isChrome(moving)) {
            return;
        }
        PetGearSlot dest = PetGearRules.slotFor(moving.getType());
        if (dest == null) {
            return;
        }
        int raw = PetGearMenu.raw(dest);
        if (!gui.isEmptyGear(top.getItem(raw))) {
            player.sendMessage(texts.slotFull());
            return;
        }
        Entity pet = livePet(player, holder);
        if (pet == null) {
            return;
        }
        if (dest == PetGearSlot.WEAPON && !PetSpecies.canHoldWeapon(pet.getType())) {
            player.sendMessage(texts.weaponSpecies());
            return;
        }
        ItemStack taken = moving.clone();
        event.getClickedInventory().setItem(event.getSlot(), null);
        top.setItem(raw, gui.display(taken, dest, pet.getType()));
        if (!persistTo(pet, holder, player)) {
            top.setItem(raw, gui.placeholder(dest));
            event.getClickedInventory().setItem(event.getSlot(), taken);
            player.sendMessage(texts.saveFailed());
        }
    }

    private void onHotbar(Player player, PetGearGui.Holder holder, Inventory top, int raw, int button) {
        PetGearSlot slot = PetGearMenu.gearSlot(raw);
        if (slot == null || button < 0 || button > 8) {
            return;
        }
        ItemStack current = top.getItem(raw);
        ItemStack hotbar = player.getInventory().getItem(button);
        boolean empty = gui.isEmptyGear(current);
        boolean hotbarEmpty = hotbar == null || hotbar.isEmpty();
        if (empty && hotbarEmpty) {
            return;
        }
        if (!hotbarEmpty && !PetGearRules.accepts(slot, hotbar.getType())) {
            player.sendMessage(texts.rejected(slot));
            return;
        }
        Entity pet = livePet(player, holder);
        if (pet == null) {
            return;
        }
        if (!hotbarEmpty && slot == PetGearSlot.WEAPON && !PetSpecies.canHoldWeapon(pet.getType())) {
            player.sendMessage(texts.weaponSpecies());
            return;
        }
        ItemStack oldHotbar = hotbarEmpty ? null : hotbar.clone();
        ItemStack oldSlot = empty ? null : current.clone();
        ItemStack toPlayer = empty ? null : gui.strip(current);
        player.getInventory().setItem(button, null);
        top.setItem(raw, hotbarEmpty ? gui.placeholder(slot) : gui.display(oldHotbar, slot, pet.getType()));
        if (!persistTo(pet, holder, player)) {
            top.setItem(raw, oldSlot == null ? gui.placeholder(slot) : oldSlot);
            player.getInventory().setItem(button, oldHotbar);
            player.sendMessage(texts.saveFailed());
            return;
        }
        if (toPlayer != null) {
            player.getInventory().setItem(button, toPlayer);
        }
    }

    private void onDropSlot(Player player, PetGearGui.Holder holder, Inventory top, int raw) {
        PetGearSlot slot = PetGearMenu.gearSlot(raw);
        ItemStack current = top.getItem(raw);
        if (slot == null || gui.isEmptyGear(current)) {
            return;
        }
        Entity pet = livePet(player, holder);
        if (pet == null) {
            return;
        }
        ItemStack clean = gui.strip(current);
        ItemStack previous = current.clone();
        top.setItem(raw, gui.placeholder(slot));
        if (!persistTo(pet, holder, player)) {
            top.setItem(raw, previous);
            player.sendMessage(texts.saveFailed());
            return;
        }
        if (clean != null) {
            player.getWorld().dropItemNaturally(player.getLocation(), clean);
        }
    }

    private boolean persistTo(Entity pet, PetGearGui.Holder holder, Player player) {
        PetGearGui.Exported exported = gui.export(holder.inventory());
        try {
            store.write(pet, exported.gear());
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("Pet gear save failed for " + pet.getUniqueId() + ": " + ex.getMessage());
            dropStacks(player != null ? player.getLocation() : pet.getLocation(), exported.rejected());
            return false;
        }
        if (pet instanceof Fox fox) {
            PetGearFox.sync(fox, exported.get(PetGearSlot.WEAPON), keys.visual, true);
        }
        gui.refreshSummary(holder.inventory(), pet, exported.gear());
        if (player != null) {
            gui.refreshCarry(holder.inventory(), player.getPassengers().contains(pet));
        }
        gui.refreshUpgradeButton(holder.inventory(), pet);
        gui.refreshPickupToggle(holder.inventory(), pet);
        dropStacks(player != null ? player.getLocation() : pet.getLocation(), exported.rejected());
        return true;
    }

    private List<ItemStack> takeGear(Entity entity, PetGearGui.Holder holder) {
        List<ItemStack> gear = new ArrayList<>();
        if (holder != null && holder.inventory() != null) {
            PetGearGui.Exported exported = gui.export(holder.inventory());
            gear.addAll(PetGearFox.nonempty(exported.gear()));
            gear.addAll(exported.rejected());
            gui.clearGear(holder.inventory());
            holder.suppressSave = true;
            Player viewer = Bukkit.getPlayer(holder.playerId());
            closeViewer(holder, viewer);
        } else {
            return store.takeAll(entity);
        }
        store.clear(entity);
        return gear;
    }

    private void closeViewer(PetGearGui.Holder holder, Player player) {
        if (player != null && player.getOpenInventory().getTopInventory().getHolder() == holder) {
            player.closeInventory();
        }
        gui.endSession(holder.petId());
    }

    private void tellOwners(Entity pet, int count) {
        Set<UUID> owners = new HashSet<>();
        if (pet instanceof Tameable tameable && tameable.getOwnerUniqueId() != null) {
            owners.add(tameable.getOwnerUniqueId());
        }
        if (pet instanceof Fox fox) {
            if (fox.getFirstTrustedPlayer() != null) {
                owners.add(fox.getFirstTrustedPlayer().getUniqueId());
            }
            if (fox.getSecondTrustedPlayer() != null) {
                owners.add(fox.getSecondTrustedPlayer().getUniqueId());
            }
        }
        var message = texts.died(pet, count);
        for (UUID ownerId : owners) {
            Player owner = Bukkit.getPlayer(ownerId);
            if (owner != null) {
                owner.sendMessage(message);
            }
        }
    }

    private void syncFox(Fox fox) {
        ItemStack weapon = store.readWeapon(fox);
        if (weapon != null) {
            PetGearFox.sync(fox, weapon, keys.visual, true);
        }
    }

    private Entity livePet(Player player, PetGearGui.Holder holder) {
        Entity pet = Bukkit.getEntity(holder.petId());
        if (pet == null || pet.isDead() || !pet.isValid()) {
            player.sendMessage(texts.petGone());
            return null;
        }
        return pet;
    }

    private static boolean isGearPet(Entity entity) {
        if (!(entity instanceof LivingEntity living) || living instanceof AbstractHorse) {
            return false;
        }
        return PetSpecies.canHaveGear(living.getType(), living instanceof Tameable);
    }

    private boolean gearFits(Player player, Entity pet, PetGearSlot slot, ItemStack incoming) {
        if (incoming == null || !PetGearRules.accepts(slot, incoming.getType())) {
            player.sendMessage(texts.rejected(slot));
            return false;
        }
        if (slot == PetGearSlot.WEAPON && !PetSpecies.canHoldWeapon(pet.getType())) {
            player.sendMessage(texts.weaponSpecies());
            return false;
        }
        return true;
    }

    private static ItemStack piece(ItemStack[] gear, PetGearSlot slot) {
        if (gear == null || slot.ordinal() >= gear.length) {
            return null;
        }
        ItemStack stack = gear[slot.ordinal()];
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        return stack;
    }

    private static boolean canFit(Player player, ItemStack stack) {
        ItemStack[] contents = player.getInventory().getStorageContents();
        int[] amounts = new int[contents.length];
        boolean[] similar = new boolean[contents.length];
        for (int i = 0; i < contents.length; i++) {
            ItemStack slot = contents[i];
            if (slot == null || slot.isEmpty()) {
                amounts[i] = 0;
            } else {
                amounts[i] = slot.getAmount();
                similar[i] = slot.isSimilar(stack);
            }
        }
        return PetGearMoves.fits(stack.getAmount(), Math.max(1, stack.getMaxStackSize()), amounts, similar);
    }

    private static void dropExported(Location location, PetGearGui.Exported exported) {
        List<ItemStack> stacks = new ArrayList<>(PetGearFox.nonempty(exported.gear()));
        stacks.addAll(exported.rejected());
        dropStacks(location, stacks);
    }

    private static void dropStacks(Location location, List<ItemStack> stacks) {
        if (location == null || location.getWorld() == null || stacks == null) {
            return;
        }
        for (ItemStack stack : stacks) {
            if (stack != null && !stack.isEmpty()) {
                location.getWorld().dropItemNaturally(location, stack.clone());
            }
        }
    }
}
