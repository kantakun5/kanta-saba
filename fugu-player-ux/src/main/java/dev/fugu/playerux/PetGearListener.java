package dev.fugu.playerux;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Wolf;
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
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Pet gear clicks, damage, death drops, Soul Sanctuary delegation, and fox/wolf weapon visuals.
 * The top inventory is never handled by vanilla. PDC is written before a taken stack is given
 * to the cursor, so a crash cannot leave the same stack in both places.
 */
public final class PetGearListener implements Listener {
    private static final double MAX_INTERACT_DISTANCE_SQ = 24.0d * 24.0d;

    private final JavaPlugin plugin;
    private final PetGearSettings settings;
    private final PetGearStore store;
    private final PetGearGui gui;
    private final PetGearTexts texts;
    private final PetGearKeys keys;
    private final PetRpgService rpgService;
    private final PetHubGui hubGui;
    private final PetCompanionBridge bridge;
    private final Set<UUID> deathHandled = new HashSet<>();

    public PetGearListener(
            JavaPlugin plugin,
            PetGearSettings settings,
            PetGearStore store,
            PetGearGui gui,
            PetGearTexts texts,
            PetGearKeys keys) {
        this(plugin, settings, store, gui, texts, keys, null, null, null);
    }

    public PetGearListener(
            JavaPlugin plugin,
            PetGearSettings settings,
            PetGearStore store,
            PetGearGui gui,
            PetGearTexts texts,
            PetGearKeys keys,
            PetRpgService rpgService,
            PetHubGui hubGui,
            PetCompanionBridge bridge) {
        this.plugin = plugin;
        this.settings = settings;
        this.store = store;
        this.gui = gui;
        this.texts = texts;
        this.keys = keys;
        this.rpgService = rpgService;
        this.hubGui = hubGui;
        this.bridge = bridge;
    }

    public void resyncLoadedFoxes() {
        if (isLedgerBlocked()) {
            // §8.1/§8.5 startup gate: the fox visual resync writes entity PDC, so it must not
            // run while the pet ledger is uninitialized/degraded/held (PDC must not diverge
            // from a blocked ledger). It runs only after pending application at startup.
            return;
        }
        for (var world : Bukkit.getWorlds()) {
            for (Fox fox : world.getEntitiesByClass(Fox.class)) {
                syncFox(fox);
            }
        }
    }

    public void closeAll() {
        closeAll(Bukkit::getEntity, Bukkit::getPlayer);
    }

    /** Package-private seam for tests: same close-all path without Bukkit statics. */
    void closeAll(Function<UUID, Entity> petLookup, Function<UUID, Player> playerLookup) {
        for (PetGearGui.Holder holder : gui.sessions()) {
            Entity pet = petLookup.apply(holder.petId());
            Player player = playerLookup.apply(holder.playerId());
            if (pet != null) {
                persistTo(pet, holder, player);
            } else if (player != null && !isLedgerBlocked()) {
                // Blocked: discard GUI display clones instead of dropping them; the pet's
                // stored gear remains the sole authoritative copy (see persistTo).
                dropExported(player.getLocation(), gui.export(holder.inventory()));
            }
            holder.suppressSave = true;
            if (player != null) {
                player.closeInventory();
            }
        }
        gui.clearSessions();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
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
        if (isLedgerBlocked()
                && decision != PetGearClicks.Decision.CLOSE
                && decision != PetGearClicks.Decision.CANCEL) {
            sendLedgerBlocked(player);
            return;
        }
        switch (decision) {
            case CARRY -> onCarry(player, holder, top);
            case BACK_HUB -> onBackHub(player, holder);
            case BEHAVIOR -> onCycleBehavior(player, holder, top);
            case SIT -> onToggleSit(player, holder, top);
            case BACKPACK -> onToggleBackpack(player, holder, top);
            case TREAT -> onFeedTreat(player, holder, top);
            case CLOSE -> player.closeInventory();
            case GEAR_CURSOR -> onGearCursor(player, holder, top, event.getRawSlot(), event.getCursor());
            case SHIFT_OUT -> onShiftOut(player, holder, top, event.getRawSlot());
            case SHIFT_INTO -> onShiftInto(player, holder, top, event);
            case HOTBAR -> onHotbar(player, holder, top, event.getRawSlot(), event.getHotbarButton());
            case DROP_SLOT -> onDropSlot(player, holder, top, event.getRawSlot());
            case CANCEL, VANILLA -> {}
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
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
                if (!isLedgerBlocked()) {
                    dropExported(player.getLocation(), gui.export(holder.inventory()));
                }
                gui.clearGear(holder.inventory());
            }
        } else {
            persistTo(pet, holder, player);
        }
        gui.endSession(holder.petId());
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onDamaged(EntityDamageEvent event) {
        if (rpgService != null && rpgService.visuals().isInBackpack(event.getEntity())) {
            event.setCancelled(true);
            return;
        }
        if (!settings.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity living) || !isGearPet(living)) {
            return;
        }
        if (!PetGearCombat.armorApplies(event.getCause()) || !store.hasAny(living)) {
            return;
        }
        ItemStack[] gear;
        try {
            gear = store.read(living);
        } catch (IllegalStateException ex) {
            return;
        }
        double next = PetGearCombat.incoming(
                event, piece(gear, PetGearSlot.HEAD), piece(gear, PetGearSlot.CHEST), piece(gear, PetGearSlot.LEGS));
        if (Double.isFinite(next) && next < event.getDamage()) {
            event.setDamage(next);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.NORMAL)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (!settings.enabled() || !PetGearCombat.weaponApplies(event.getCause())) {
            return;
        }
        if (!(event.getDamager() instanceof LivingEntity pet)) {
            return;
        }
        if (!PetSpecies.canHoldWeapon(pet.getType())) {
            return;
        }
        ItemStack weapon = store.readWeapon(pet);
        if (weapon == null) {
            return;
        }
        if (rpgService != null && rpgService.isBleedTick(event.getEntity().getUniqueId())) {
            return;
        }
        double bonus = PetGearItems.weaponBonus(weapon, event.getEntity().getType(), settings.weaponDamageFraction());
        double next = PetGearCombat.outgoing(event.getDamage(), bonus);
        if (Double.isFinite(next) && next > event.getDamage()) {
            event.setDamage(next);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (!isGearPet(entity)) {
            return;
        }
        PetGearGui.Holder holder = gui.session(entity.getUniqueId());
        if (holder == null && !store.hasAny(entity)) {
            return;
        }
        List<ItemStack> preExported = null;
        List<ItemStack> preRejected = List.of();
        if (rpgService != null && rpgService.settings().soulSanctuaryEnabled()) {
            if (holder != null && holder.inventory() != null) {
                PetGearGui.Exported exported = gui.export(holder.inventory());
                preExported = new ArrayList<>(PetGearFox.nonempty(exported.gear()));
                preRejected = exported.rejected();
                preExported.addAll(preRejected);
                store.write(entity, exported.gear());
                gui.clearGear(holder.inventory());
                holder.suppressSave = true;
                Player viewer = Bukkit.getPlayer(holder.playerId());
                closeViewer(holder, viewer);
            }
            if (rpgService.handlePetDeath(event)) {
                dropStacks(entity.getLocation(), preRejected);
                deathHandled.add(entity.getUniqueId());
                UUID ownerId = rpgService.resolveOwner(entity);
                if (bridge != null && ownerId != null) {
                    bridge.notifyOwnerUpdated(ownerId);
                }
                return;
            }
        }
        deathHandled.add(entity.getUniqueId());
        List<ItemStack> gear;
        if (preExported != null) {
            gear = preExported;
            store.clear(entity);
        } else {
            gear = takeGear(entity, holder);
        }
        if (entity instanceof Fox) {
            PetGearFox.removeReleasedCopies(event.getDrops(), gear, keys.visual);
        }
        int count = 0;
        for (ItemStack piece : gear) {
            if (piece != null && !piece.isEmpty() && !hasVanishingCurse(piece)) {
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
        dropStacks(
                entity.getLocation(),
                filterNonVanishing(gear, piece -> !piece.isEmpty() && hasVanishingCurse(piece)));
        if (event.getCause() != EntityRemoveEvent.Cause.DEATH) {
            deathHandled.remove(entity.getUniqueId());
        }
    }

    @EventHandler
    public void onFoxAdd(com.destroystokyo.paper.event.entity.EntityAddToWorldEvent event) {
        if (event.getEntity() instanceof Fox fox) {
            syncFox(fox);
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

    private void onBackHub(Player player, PetGearGui.Holder holder) {
        Entity pet = Bukkit.getEntity(holder.petId());
        if (pet != null) {
            persistTo(pet, holder, player);
        }
        holder.suppressSave = true;
        player.closeInventory();
        gui.endSession(holder.petId());
        PluginTasks.runLater(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (bridge != null && bridge.isCompanionCapable(player)) {
                bridge.openTerminal(player, PetWireCodec.PetSnapshot.TAB_GEAR, holder.petId());
            } else if (hubGui != null) {
                hubGui.open(player);
            }
        }, 1L);
    }

    private void onCycleBehavior(Player player, PetGearGui.Holder holder, Inventory top) {
        Entity pet = livePet(player, holder);
        if (pet == null || rpgService == null) {
            return;
        }
        PetRecord record = rpgService.ensureRegistered(pet, player.getUniqueId());
        PetBehaviorMode next = (record != null ? record.behavior() : PetBehaviorMode.DEFENSIVE).next();
        var res = rpgService.setBehavior(player, pet.getUniqueId(), next);
        player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
        gui.refreshControls(top, player, pet);
        if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
    }

    private void onToggleSit(Player player, PetGearGui.Holder holder, Inventory top) {
        Entity pet = livePet(player, holder);
        if (pet == null || rpgService == null) {
            return;
        }
        var res = rpgService.toggleSit(player, pet.getUniqueId());
        player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.YELLOW : NamedTextColor.RED));
        gui.refreshControls(top, player, pet);
        if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
    }

    private void onCarry(Player player, PetGearGui.Holder holder, Inventory top) {
        Entity pet = livePet(player, holder);
        if (pet == null) {
            return;
        }
        if (rpgService != null) {
            var res = rpgService.carryPet(player, pet.getUniqueId());
            player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.AQUA : NamedTextColor.RED));
            gui.refreshControls(top, player, pet);
            if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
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

    private void onToggleBackpack(Player player, PetGearGui.Holder holder, Inventory top) {
        Entity pet = livePet(player, holder);
        if (pet == null || rpgService == null) {
            return;
        }
        var res = rpgService.backpackPet(player, pet.getUniqueId());
        player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.AQUA : NamedTextColor.RED));
        gui.refreshControls(top, player, pet);
        if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
    }

    private void onFeedTreat(Player player, PetGearGui.Holder holder, Inventory top) {
        Entity pet = livePet(player, holder);
        if (pet == null || rpgService == null) {
            return;
        }
        var res = rpgService.feedTreat(player, pet.getUniqueId());
        player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
        PetGearGui.Exported exported = gui.export(top);
        gui.refreshAll(top, player, pet, exported.gear());
        if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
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
        if (hasBindingCurse(moving)) {
            player.sendMessage(bindingRejected());
            return;
        }
        if (hasVanishingCurse(moving)) {
            player.sendMessage(vanishingRejected());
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
        if (!hotbarEmpty && hasBindingCurse(hotbar)) {
            player.sendMessage(bindingRejected());
            return;
        }
        if (!hotbarEmpty && hasVanishingCurse(hotbar)) {
            player.sendMessage(vanishingRejected());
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

    private boolean isLedgerBlocked() {
        return rpgService != null && !rpgService.isLedgerWritable();
    }

    private void sendLedgerBlocked(Player player) {
        if (player != null) {
            player.sendMessage(
                    PetGearTexts.plain(PetRpgService.LEDGER_BLOCKED_MESSAGE, NamedTextColor.RED));
        }
    }

    private boolean persistTo(Entity pet, PetGearGui.Holder holder, Player player) {
        if (isLedgerBlocked()) {
            // Never write gear PDC or sync ledger attributes, and never drop the exported
            // GUI display clones: the pet's stored gear is still authoritative, so dropping
            // the clones would duplicate the equipment. Discard the export untouched.
            return false;
        }
        PetOperationJournal.OpHandle handle = null;
        if (rpgService != null) {
            // Journal intent + PROCESSING before the gear PDC write (external side effect);
            // CONFIRMED only after the ledger save below.
            handle = rpgService.beginPetOp(
                    "GEAR_PERSIST",
                    pet.getUniqueId(),
                    holder.playerId(),
                    PetOperationJournal.contentHash("GEAR_PERSIST", pet.getUniqueId().toString()),
                    "-",
                    "-");
            if (handle == null || !rpgService.processingPetOp(handle)) {
                return false;
            }
        }
        PetGearGui.Exported exported = gui.export(holder.inventory());
        try {
            store.write(pet, exported.gear());
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger().warning(
                        "Pet gear save failed (" + ex.getClass().getSimpleName() + ")");
            }
            if (handle != null) {
                rpgService.markPetOpUnknown(handle, "GEAR_WRITE_FAILED");
            }
            dropStacks(player != null ? player.getLocation() : pet.getLocation(), exported.rejected());
            return false;
        }
        if (pet instanceof Fox fox) {
            PetGearFox.sync(fox, exported.get(PetGearSlot.WEAPON), keys.visual, true);
        }
        if (rpgService != null) {
            if (pet instanceof Wolf wolf) {
                rpgService.visuals().syncWolfWeapon(wolf, exported.get(PetGearSlot.WEAPON));
            }
            if (pet instanceof LivingEntity living) {
                PetRecord rec = rpgService.ensureRegistered(living, holder.playerId());
                rpgService.syncEntityAttributes(living, rec, exported.gear());
            }
            if (rpgService.visuals().isInBackpack(pet)) {
                rpgService.visuals().notifyBackAccessoryChanged(pet.getWorld());
            }
        }
        if (handle != null && !rpgService.saveAndConfirmPetOp(handle)) {
            // Gear PDC already written but the ledger is not confirmed: UNKNOWN-held, no refresh/drop.
            return false;
        }
        gui.refreshAll(holder.inventory(), player, pet, exported.gear());
        if (bridge != null) {
            bridge.notifyOwnerUpdated(holder.playerId());
        }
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
        if (!PetOwnership.isOwnedBy(pet, player.getUniqueId(), keys.petOwner)) {
            holder.suppressSave = true;
            if (holder.inventory() != null) {
                gui.clearGear(holder.inventory());
            }
            player.closeInventory();
            gui.endSession(holder.petId());
            player.sendMessage(texts.notOwner());
            return null;
        }
        if (!player.getWorld().equals(pet.getWorld())
                || player.getLocation().distanceSquared(pet.getLocation()) > MAX_INTERACT_DISTANCE_SQ) {
            player.sendMessage(texts.tooFar());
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
        if (hasBindingCurse(incoming)) {
            player.sendMessage(bindingRejected());
            return false;
        }
        if (hasVanishingCurse(incoming)) {
            player.sendMessage(vanishingRejected());
            return false;
        }
        return true;
    }

    static boolean hasBindingCurse(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return false;
        }
        if (stack.getEnchantmentLevel(Enchantment.BINDING_CURSE) > 0) {
            return true;
        }
        if (!stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (meta.hasEnchant(Enchantment.BINDING_CURSE)
                || meta.getEnchantLevel(Enchantment.BINDING_CURSE) > 0) {
            return true;
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            Map<Enchantment, Integer> stored = storage.getStoredEnchants();
            if (storage.getStoredEnchantLevel(Enchantment.BINDING_CURSE) > 0
                    || (stored != null && stored.getOrDefault(Enchantment.BINDING_CURSE, 0) > 0)) {
                return true;
            }
        }
        return DeathKeepPricing.hasTrueEnchant(meta.getPersistentDataContainer(), "binding_curse");
    }

    static boolean hasBindingCurse(
            int vanillaBindingLevel,
            int storedBindingLevel,
            PersistentDataContainerView pdc) {
        if (vanillaBindingLevel > 0 || storedBindingLevel > 0) {
            return true;
        }
        return DeathKeepPricing.hasTrueEnchant(pdc, "binding_curse");
    }

    static boolean hasVanishingCurse(ItemStack stack) {
        return DeathKeepListener.hasVanishing(stack);
    }

    static boolean hasVanishingCurse(
            int vanillaVanishingLevel,
            int storedVanishingLevel,
            PersistentDataContainerView pdc) {
        return DeathKeepListener.hasVanishing(vanillaVanishingLevel, storedVanishingLevel, pdc);
    }

    static String equipCurseRejection(boolean hasBinding, boolean hasVanishing) {
        if (hasBinding) {
            return "束縛の呪いが付いたアイテムはペットに装備できません";
        }
        if (hasVanishing) {
            return "消滅の呪いが付いたアイテムはペットに装備できません";
        }
        return null;
    }

    static <T> List<T> filterNonVanishing(
            List<T> items, java.util.function.Predicate<T> isVanishing) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<T> kept = new ArrayList<>(items.size());
        for (T item : items) {
            if (item != null && !isVanishing.test(item)) {
                kept.add(item);
            }
        }
        return kept;
    }

    private static Component bindingRejected() {
        return PetGearTexts.plain(equipCurseRejection(true, false), NamedTextColor.RED);
    }

    private static Component vanishingRejected() {
        return PetGearTexts.plain(equipCurseRejection(false, true), NamedTextColor.RED);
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
