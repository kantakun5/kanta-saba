package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 9-slot pet gear inventory. Empty gear slots are gray panes; chrome never saves. */
public final class PetGearGui {
    private final JavaPlugin plugin;
    private final PetGearTexts texts;
    private final PetGearKeys keys;
    private final PetGearSettings settings;
    private final PetGearStore store;
    private final Map<UUID, Holder> openByPet = new HashMap<>();

    public PetGearGui(
            JavaPlugin plugin, PetGearTexts texts, PetGearKeys keys, PetGearSettings settings, PetGearStore store) {
        this.plugin = plugin;
        this.texts = texts;
        this.keys = keys;
        this.settings = settings;
        this.store = store;
    }

    public void open(Player player, Entity pet) {
        if (openByPet.containsKey(pet.getUniqueId())) {
            player.sendMessage(texts.alreadyOpen());
            return;
        }
        ItemStack[] stored;
        try {
            stored = store.read(pet);
        } catch (IllegalStateException ex) {
            plugin.getLogger().warning("Pet gear unreadable for " + pet.getUniqueId() + ": " + ex.getMessage());
            player.sendMessage(texts.unreadable());
            return;
        }
        Holder holder = new Holder(pet.getUniqueId(), player.getUniqueId());
        Inventory inventory = Bukkit.createInventory(holder, PetGearMenu.SIZE, texts.title(pet));
        holder.inventory = inventory;
        for (int slot = 0; slot < PetGearMenu.SIZE; slot++) {
            inventory.setItem(slot, filler());
        }
        for (PetGearSlot slot : PetGearSlot.values()) {
            ItemStack stack = stored[slot.ordinal()];
            if (stack == null || stack.isEmpty()) {
                inventory.setItem(PetGearMenu.raw(slot), placeholder(slot));
            } else {
                inventory.setItem(PetGearMenu.raw(slot), display(stack, slot, pet.getType()));
            }
        }
        refreshSummary(inventory, pet.getType(), stored);
        refreshCarry(inventory, player.getPassengers().contains(pet));
        openByPet.put(pet.getUniqueId(), holder);
        player.openInventory(inventory);
        if (player.getOpenInventory().getTopInventory().getHolder() != holder) {
            openByPet.remove(pet.getUniqueId());
        }
    }

    public Holder session(UUID petId) {
        return openByPet.get(petId);
    }

    public void endSession(UUID petId) {
        openByPet.remove(petId);
    }

    public Collection<Holder> sessions() {
        return List.copyOf(openByPet.values());
    }

    public void clearSessions() {
        openByPet.clear();
    }

    public void refreshOpenCarry(Player player) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        Entity pet = Bukkit.getEntity(holder.petId());
        refreshCarry(holder.inventory, pet != null && player.getPassengers().contains(pet));
    }

    public Exported export(Inventory inventory) {
        ItemStack[] gear = new ItemStack[PetGearSlot.values().length];
        List<ItemStack> rejected = new ArrayList<>();
        for (PetGearSlot slot : PetGearSlot.values()) {
            int raw = PetGearMenu.raw(slot);
            ItemStack item = inventory.getItem(raw);
            if (item == null || item.isEmpty() || isChrome(item)) {
                continue;
            }
            ItemStack clean = strip(item);
            if (clean == null || !PetGearRules.accepts(slot, clean.getType())) {
                if (clean != null) {
                    rejected.add(clean);
                }
                inventory.setItem(raw, placeholder(slot));
                continue;
            }
            gear[slot.ordinal()] = clean;
        }
        return new Exported(gear, List.copyOf(rejected));
    }

    public void clearGear(Inventory inventory) {
        for (PetGearSlot slot : PetGearSlot.values()) {
            inventory.setItem(PetGearMenu.raw(slot), null);
        }
    }

    public void refreshSummary(Inventory inventory, EntityType type, ItemStack[] clean) {
        ItemStack head = at(clean, PetGearSlot.HEAD);
        ItemStack chest = at(clean, PetGearSlot.CHEST);
        ItemStack legs = at(clean, PetGearSlot.LEGS);
        ItemStack weapon = at(clean, PetGearSlot.WEAPON);
        double percent = PetArmorMath.total(
                PetArmorMath.piece(settings, material(head), PetGearSlot.HEAD),
                PetArmorMath.piece(settings, material(chest), PetGearSlot.CHEST),
                PetArmorMath.piece(settings, material(legs), PetGearSlot.LEGS),
                settings.maxReductionPercent());
        boolean hasArmor = head != null || chest != null || legs != null;
        boolean hasWeapon = weapon != null;
        double bonus = 0;
        if (hasWeapon) {
            bonus = PetWeaponMath.appliedBonus(
                    PetGearItems.attackDamage(weapon),
                    settings.weaponDamageFraction(),
                    PetSpecies.weaponBonusApplies(type));
        }
        inventory.setItem(PetGearMenu.SUMMARY, summary(texts.effectLines(hasArmor, percent, hasWeapon, bonus)));
    }

    public void refreshCarry(Inventory inventory, boolean carrying) {
        inventory.setItem(PetGearMenu.CARRY, carryButton(carrying));
    }

    public ItemStack display(ItemStack raw, PetGearSlot slot, EntityType type) {
        ItemStack clean = strip(raw);
        if (clean == null) {
            return placeholder(slot);
        }
        ItemMeta meta = clean.getItemMeta();
        if (meta == null) {
            return clean;
        }
        List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
        double shown =
                slot == PetGearSlot.WEAPON
                        ? PetWeaponMath.appliedBonus(
                                PetGearItems.attackDamage(clean),
                                settings.weaponDamageFraction(),
                                PetSpecies.weaponBonusApplies(type))
                        : PetArmorMath.piece(settings, clean.getType(), slot);
        String text =
                slot == PetGearSlot.WEAPON
                        ? PetGearTexts.weaponPieceLine(shown)
                        : PetGearTexts.armorPieceLine(shown);
        lore.add(PetGearTexts.plain(text, NamedTextColor.GRAY));
        meta.lore(lore);
        meta.getPersistentDataContainer().set(keys.ui, PersistentDataType.BYTE, (byte) 1);
        clean.setItemMeta(meta);
        return clean;
    }

    public ItemStack strip(ItemStack stack) {
        if (stack == null || stack.isEmpty() || isChrome(stack)) {
            return null;
        }
        ItemStack copy = stack.clone();
        if (!copy.hasItemMeta()) {
            return copy;
        }
        ItemMeta meta = copy.getItemMeta();
        boolean ui = meta.getPersistentDataContainer().has(keys.ui, PersistentDataType.BYTE);
        meta.getPersistentDataContainer().remove(keys.ui);
        meta.getPersistentDataContainer().remove(keys.visual);
        if (ui) {
            List<Component> lore = meta.lore();
            if (lore != null && !lore.isEmpty()) {
                lore = new ArrayList<>(lore);
                lore.remove(lore.size() - 1);
                meta.lore(lore.isEmpty() ? null : lore);
            }
        }
        copy.setItemMeta(meta);
        return copy.isEmpty() ? null : copy;
    }

    public boolean isChrome(ItemStack stack) {
        return hasFlag(stack, keys.chrome);
    }

    public boolean isDisplay(ItemStack stack) {
        return hasFlag(stack, keys.ui);
    }

    public boolean isEmptyGear(ItemStack stack) {
        return stack == null || stack.isEmpty() || isChrome(stack);
    }

    public ItemStack placeholder(PetGearSlot slot) {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(PetGearTexts.plain(PetGearTexts.placeholderName(slot), NamedTextColor.GRAY));
        List<Component> lore = new ArrayList<>();
        for (String line : PetGearTexts.placeholderLore(slot)) {
            lore.add(PetGearTexts.plain(line, NamedTextColor.GRAY));
        }
        meta.lore(lore);
        meta.getPersistentDataContainer().set(keys.chrome, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack carryButton(boolean carrying) {
        ItemStack stack = new ItemStack(Material.LEAD);
        ItemMeta meta = stack.getItemMeta();
        if (carrying) {
            meta.displayName(PetGearTexts.plain("下ろす", NamedTextColor.YELLOW));
            meta.lore(List.of(
                    PetGearTexts.plain("クリックで下ろす", NamedTextColor.GRAY),
                    PetGearTexts.plain("（Shift+F でも下ろせる）", NamedTextColor.GRAY)));
        } else {
            meta.displayName(PetGearTexts.plain("抱っこ", NamedTextColor.AQUA));
            meta.lore(List.of(
                    PetGearTexts.plain("クリックで抱っこ", NamedTextColor.GRAY),
                    PetGearTexts.plain("下ろすは Shift+F", NamedTextColor.GRAY)));
        }
        meta.getPersistentDataContainer().set(keys.chrome, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack summary(List<String> lines) {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(PetGearTexts.plain(PetGearTexts.SUMMARY_NAME, NamedTextColor.WHITE));
        List<Component> lore = new ArrayList<>();
        for (String line : lines) {
            lore.add(PetGearTexts.plain(line, NamedTextColor.GRAY));
        }
        meta.lore(lore);
        meta.getPersistentDataContainer().set(keys.chrome, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack filler() {
        ItemStack stack = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(PetGearTexts.plain(" ", NamedTextColor.DARK_GRAY));
        meta.getPersistentDataContainer().set(keys.chrome, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    private static boolean hasFlag(ItemStack stack, org.bukkit.NamespacedKey key) {
        if (stack == null || stack.isEmpty() || key == null || !stack.hasItemMeta()) {
            return false;
        }
        Byte flag = stack.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    private static ItemStack at(ItemStack[] clean, PetGearSlot slot) {
        if (clean == null || slot.ordinal() >= clean.length) {
            return null;
        }
        ItemStack stack = clean[slot.ordinal()];
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        return stack;
    }

    private static Material material(ItemStack stack) {
        return stack == null ? null : stack.getType();
    }

    public static final class Exported {
        private final ItemStack[] gear;
        private final List<ItemStack> rejected;

        Exported(ItemStack[] gear, List<ItemStack> rejected) {
            this.gear = gear;
            this.rejected = rejected;
        }

        public ItemStack[] gear() {
            return gear;
        }

        public ItemStack get(PetGearSlot slot) {
            return gear[slot.ordinal()];
        }

        public List<ItemStack> rejected() {
            return rejected;
        }
    }

    public static final class Holder implements InventoryHolder {
        private final UUID petId;
        private final UUID playerId;
        private Inventory inventory;
        boolean suppressSave;

        Holder(UUID petId, UUID playerId) {
            this.petId = petId;
            this.playerId = playerId;
        }

        public UUID petId() {
            return petId;
        }

        public UUID playerId() {
            return playerId;
        }

        public Inventory inventory() {
            return inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
