package dev.fugu.playerux;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 27-slot (/menu-aligned) pet gear and RPG control inventory. Chrome never saves. */
public final class PetGearGui {
    private final JavaPlugin plugin;
    private final PetGearTexts texts;
    private final PetGearKeys keys;
    private final PetGearSettings settings;
    private final PetGearStore store;
    private final PetRpgService rpgService;
    private final Map<UUID, Holder> openByPet = new HashMap<>();

    public PetGearGui(
            JavaPlugin plugin, PetGearTexts texts, PetGearKeys keys, PetGearSettings settings, PetGearStore store) {
        this(plugin, texts, keys, settings, store, null);
    }

    public PetGearGui(
            JavaPlugin plugin,
            PetGearTexts texts,
            PetGearKeys keys,
            PetGearSettings settings,
            PetGearStore store,
            PetRpgService rpgService) {
        this.plugin = plugin;
        this.texts = texts;
        this.keys = keys;
        this.settings = settings;
        this.store = store;
        this.rpgService = rpgService;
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
        if (rpgService != null && pet instanceof LivingEntity living) {
            rpgService.ensureRegistered(living, player.getUniqueId());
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
        refreshAll(inventory, player, pet, stored);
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
        refreshControls(holder.inventory, player, pet);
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

    public void refreshAll(Inventory inventory, Player player, Entity pet, ItemStack[] clean) {
        if (pet == null) {
            return;
        }
        refreshSummary(inventory, pet.getType(), clean, pet.getUniqueId());
        refreshControls(inventory, player, pet);
    }

    public void refreshSummary(Inventory inventory, EntityType type, ItemStack[] clean) {
        refreshSummary(inventory, type, clean, null);
    }

    private void refreshSummary(Inventory inventory, EntityType type, ItemStack[] clean, UUID petId) {
        ItemStack head = at(clean, PetGearSlot.HEAD);
        ItemStack chest = at(clean, PetGearSlot.CHEST);
        ItemStack legs = at(clean, PetGearSlot.LEGS);
        ItemStack weapon = at(clean, PetGearSlot.WEAPON);
        PetGearItems.ArmorBreakdown ab = PetGearItems.armorBreakdown(head, chest, legs);
        boolean hasArmor = head != null || chest != null || legs != null;
        boolean hasWeapon = weapon != null;
        boolean usable = PetSpecies.canHoldWeapon(type);
        PetGearItems.WeaponBreakdown wb = hasWeapon && usable
                ? PetGearItems.weaponBreakdown(weapon, null, settings.weaponDamageFraction())
                : PetGearItems.WeaponBreakdown.ZERO;

        List<Component> lore = new ArrayList<>();
        for (String line : texts.effectLines(hasArmor, ab.armorPoints(), ab.armorToughness(), hasWeapon, usable, wb.totalBonus())) {
            lore.add(PetGearTexts.plain(line, NamedTextColor.GRAY));
        }
        if (settings.enabled()) {
            lore.add(PetGearTexts.plain("保護EPF: " + ab.epfTotal() + " / 20", NamedTextColor.AQUA));
            if (ab.affixDefensePct() > 0 || ab.affixHealthPct() > 0 || ab.affixKnockbackPct() > 0) {
                lore.add(PetGearTexts.plain(
                        armorAffixSummaryLine(ab.affixDefensePct(), ab.affixHealthPct(), ab.affixKnockbackPct()),
                        NamedTextColor.GOLD));
            }
            if (hasWeapon && usable && wb.affixCritPct() > 0) {
                lore.add(PetGearTexts.plain(weaponAffixSummaryLine(wb.affixCritPct()), NamedTextColor.GOLD));
            }
        }
        PetRecord record = (rpgService != null && petId != null) ? rpgService.registry().getPet(petId) : null;
        if (record != null && rpgService != null) {
            PetRpgSettings rpg = rpgService.settings();
            long now = System.currentTimeMillis();
            int effectiveMaxLv = record.effectiveMaxLevel(rpg.bondMaxLevel());
            int nextXp = PetBuildCatalog.xpToNextAwakenedLevel(record.bondLevel(), effectiveMaxLv);
            PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
            int hpPct = PetRpgMath.bondHpPercent(record.bondLevel(), rpg.bondMaxLevel(), rpg.bondMaxHpBonus()) + bonuses.hpPct();
            int atkPct = PetRpgMath.bondAtkPercent(record.bondLevel(), rpg.bondMaxLevel(), rpg.bondMaxAtkBonus()) + bonuses.atkPct();
            int spdPct = PetRpgMath.bondSpeedPercent(record.bondLevel(), rpg.bondMaxLevel(), rpg.bondMaxSpeedBonus()) + bonuses.speedPct();
            String starTag = record.awakeningStars() > 0 ? " ★" + record.awakeningStars() : "";
            String xpText = nextXp <= 0 ? "MAX" : (record.bondXp() + " / " + nextXp);
            lore.add(PetGearTexts.plain(
                    "絆 Lv." + record.bondLevel() + "/" + effectiveMaxLv + starTag + " (XP " + xpText + ")",
                    NamedTextColor.LIGHT_PURPLE));
            lore.add(PetGearTexts.plain(
                    "性格: " + record.personality().japaneseLabel() + " / 系統: " + record.buildPath().japaneseLabel(),
                    NamedTextColor.YELLOW));
            lore.add(PetGearTexts.plain(
                    "強化合計: HP+" + hpPct + "% / 攻撃+" + atkPct + "% / 速度+" + spdPct + "%",
                    NamedTextColor.GREEN));
        }
        if (rpgService != null && !rpgService.isLedgerWritable()) {
            lore.add(PetGearTexts.plain(
                    "ペット台帳読込異常のため変更不可（表示のみ）", NamedTextColor.RED));
        }
        inventory.setItem(PetGearMenu.SUMMARY, chromeItem(Material.PAPER, PetGearTexts.SUMMARY_NAME, NamedTextColor.WHITE, lore));
        inventory.setItem(PetGearMenu.SKILL_INFO, skillInfoButton(type, record));
    }

    public void refreshControls(Inventory inventory, Player player, Entity pet) {
        boolean carrying = player != null && pet != null && player.getPassengers().contains(pet);
        boolean inBackpack = pet != null && rpgService != null && rpgService.visuals().isInBackpack(pet);
        PetRecord record = (rpgService != null && pet != null) ? rpgService.registry().getPet(pet.getUniqueId()) : null;
        EntityType type = pet != null ? pet.getType() : (record != null ? record.species() : EntityType.WOLF);

        inventory.setItem(PetGearMenu.PET_INFO, petInfoBadge(pet, record, carrying, inBackpack));
        inventory.setItem(PetGearMenu.BACK_HUB, backHubButton());
        inventory.setItem(PetGearMenu.BEHAVIOR, behaviorButton(record));
        inventory.setItem(PetGearMenu.SIT, sitButton(pet, record));
        inventory.setItem(PetGearMenu.CARRY, carryButton(carrying));
        inventory.setItem(PetGearMenu.BACKPACK, backpackButton(type, inBackpack));
        inventory.setItem(PetGearMenu.TREAT, treatButton(type, record));
        inventory.setItem(PetGearMenu.CLOSE, closeButton());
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
        String text;
        if (slot == PetGearSlot.WEAPON && !PetSpecies.canHoldWeapon(type)) {
            text = "このペットは武器を使えない";
        } else if (slot == PetGearSlot.WEAPON) {
            text = PetGearTexts.weaponPieceLine(
                    PetGearItems.weaponBonus(clean, null, settings.weaponDamageFraction()),
                    PetGearItems.situationalWeapon(clean));
        } else {
            PetArmorMath.Stats stats = PetGearItems.armorStats(clean);
            text = PetGearTexts.armorPieceLine(stats.points(), stats.toughness());
        }
        lore.add(PetGearTexts.plain(text, NamedTextColor.GRAY)
                .insertion(EnchantBridgeContract.LORE_INSERTION_PET_GEAR));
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
        List<Component> lore = meta.lore();
        if (lore != null && !lore.isEmpty() && (ui || hasPetGearInsertion(lore))) {
            meta.lore(stripLoreLines(lore, ui));
        }
        copy.setItemMeta(meta);
        return copy.isEmpty() ? null : copy;
    }

    static boolean hasPetGearInsertion(List<Component> lore) {
        if (lore == null) {
            return false;
        }
        for (Component line : lore) {
            if (line != null
                    && EnchantBridgeContract.LORE_INSERTION_PET_GEAR.equals(line.insertion())) {
                return true;
            }
        }
        return false;
    }

    static List<Component> stripLoreLines(List<Component> lore, boolean hadUiFlag) {
        if (lore == null || lore.isEmpty()) {
            return null;
        }
        List<Component> remaining = new ArrayList<>(lore.size());
        boolean removedMarked = false;
        for (Component line : lore) {
            if (line != null
                    && EnchantBridgeContract.LORE_INSERTION_PET_GEAR.equals(line.insertion())) {
                removedMarked = true;
                continue;
            }
            remaining.add(line);
        }
        if (!removedMarked && hadUiFlag && !remaining.isEmpty()) {
            Component last = remaining.get(remaining.size() - 1);
            if (!isProtectedForeignLoreLine(last)) {
                remaining.remove(remaining.size() - 1);
            }
        }
        return remaining.isEmpty() ? null : remaining;
    }

    private static boolean isProtectedForeignLoreLine(Component line) {
        if (line == null) {
            return false;
        }
        String insertion = line.insertion();
        if (EnchantBridgeContract.isBridgeLoreInsertion(insertion)
                || EnchantBridgeContract.isAffixLoreInsertion(insertion)
                || EnchantBridgeContract.isBagLoreInsertion(insertion)) {
            return true;
        }
        String plain = PlainTextComponentSerializer.plainText().serialize(line);
        return EnchantBridgeContract.isLegacyBridgeHeader(plain)
                || EnchantBridgeContract.isLegacyBridgeFooter(plain);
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

    private ItemStack petInfoBadge(Entity pet, PetRecord record, boolean carrying, boolean inBackpack) {
        EntityType type = pet != null ? pet.getType() : (record != null ? record.species() : EntityType.WOLF);
        String name = record != null ? record.name() : PetSpecies.speciesDisplayName(type);
        int lv = record != null ? record.bondLevel() : 1;
        double hp = pet instanceof LivingEntity living ? living.getHealth() : (record != null ? record.lastHp() : 20.0);
        double maxHp = record != null ? record.lastMaxHp() : 20.0;
        if (pet instanceof LivingEntity living) {
            var inst = living.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            if (inst != null) {
                maxHp = inst.getValue();
            }
        }
        String status = inBackpack ? "リュック中" : (carrying ? "抱っこ中" : ((pet instanceof Sittable s && s.isSitting()) ? "おすわり" : "同行中"));
        List<Component> lore = List.of(
                PetGearTexts.plain("種族: " + PetSpecies.speciesDisplayName(type), NamedTextColor.GRAY),
                PetGearTexts.plain("体力: " + PetNumbers.format(hp) + " / " + PetNumbers.format(maxHp) + " HP", NamedTextColor.GREEN),
                PetGearTexts.plain("状態: " + status, NamedTextColor.AQUA));
        return chromeItem(PetSpecies.speciesIconMaterial(type), name + " (Lv." + lv + ")", NamedTextColor.GOLD, lore);
    }

    private ItemStack skillInfoButton(EntityType type, PetRecord record) {
        int lv = record != null ? record.bondLevel() : 1;
        int rank = PetRpgMath.passiveRank(lv);
        String passiveName = PetRpgMath.passiveName(type);
        String rankStr = rank <= 0 ? "未解放 (Rank 0)" : "Rank " + rank + " / 4";
        List<Component> lore = List.of(
                PetGearTexts.plain("ランク: " + rankStr, rank > 0 ? NamedTextColor.AQUA : NamedTextColor.GRAY),
                PetGearTexts.plain(PetRpgMath.passiveDesc(type, rank), NamedTextColor.WHITE),
                PetGearTexts.plain("次強化: " + PetRpgMath.passiveNextUnlock(type, lv), NamedTextColor.GOLD));
        return chromeItem(Material.ENCHANTED_BOOK, "種族スキル — " + passiveName, NamedTextColor.LIGHT_PURPLE, lore);
    }

    private ItemStack backHubButton() {
        return chromeItem(
                Material.OAK_DOOR,
                "管理ハブへ戻る",
                NamedTextColor.YELLOW,
                List.of(PetGearTexts.plain("クリックでペット管理ハブを開く", NamedTextColor.GRAY)));
    }

    private ItemStack behaviorButton(PetRecord record) {
        PetBehaviorMode mode = record != null ? record.behavior() : PetBehaviorMode.DEFENSIVE;
        Material mat = switch (mode) {
            case AGGRESSIVE -> Material.IRON_SWORD;
            case DEFENSIVE -> Material.SHIELD;
            case PASSIVE -> Material.FEATHER;
            case STAY -> Material.CLOCK;
        };
        NamedTextColor color = switch (mode) {
            case AGGRESSIVE -> NamedTextColor.RED;
            case DEFENSIVE -> NamedTextColor.GREEN;
            case PASSIVE -> NamedTextColor.AQUA;
            case STAY -> NamedTextColor.YELLOW;
        };
        return chromeItem(
                mat,
                "行動モード: " + mode.japaneseLabel(),
                color,
                List.of(
                        PetGearTexts.plain("現在: " + mode.japaneseLabel(), NamedTextColor.WHITE),
                        PetGearTexts.plain("クリックで次のモードへ切替", NamedTextColor.GRAY),
                        PetGearTexts.plain("(積極攻撃 → 防衛 → 非戦闘 → 待機)", NamedTextColor.DARK_GRAY)));
    }

    private ItemStack sitButton(Entity pet, PetRecord record) {
        if (!(pet instanceof Sittable sittable)) {
            return chromeItem(
                    Material.GRAY_DYE,
                    "おすわり切替（非対応）",
                    NamedTextColor.DARK_GRAY,
                    List.of(PetGearTexts.plain("この種族はおすわりできません", NamedTextColor.GRAY)));
        }
        boolean sitting = sittable.isSitting();
        return chromeItem(
                Material.OAK_STAIRS,
                sitting ? "立たせる（現在: おすわり）" : "おすわりさせる（現在: 立ち）",
                sitting ? NamedTextColor.YELLOW : NamedTextColor.GREEN,
                List.of(PetGearTexts.plain("クリックでおすわり/立ちを切替", NamedTextColor.GRAY)));
    }

    private ItemStack carryButton(boolean carrying) {
        if (carrying) {
            return chromeItem(
                    Material.LEAD,
                    "下ろす",
                    NamedTextColor.YELLOW,
                    List.of(
                            PetGearTexts.plain("クリックで下ろす", NamedTextColor.GRAY),
                            PetGearTexts.plain("（Shift+F でも下ろせる）", NamedTextColor.GRAY)));
        }
        return chromeItem(
                Material.LEAD,
                "抱っこ",
                NamedTextColor.AQUA,
                List.of(
                        PetGearTexts.plain("クリックで抱っこ", NamedTextColor.GRAY),
                        PetGearTexts.plain("下ろすは Shift+F", NamedTextColor.GRAY)));
    }

    private ItemStack backpackButton(EntityType type, boolean inBackpack) {
        if (!PetSpecies.isBackpackEligible(type)) {
            return chromeItem(
                    Material.GRAY_DYE,
                    "背中リュック（非対応）",
                    NamedTextColor.DARK_GRAY,
                    List.of(PetGearTexts.plain("対応種: 狼・猫・狐・オウム・アレイ・ウーパー・熱帯魚", NamedTextColor.GRAY)));
        }
        return chromeItem(
                Material.BUNDLE,
                inBackpack ? "リュックから下ろす" : "背中リュックに載せる",
                inBackpack ? NamedTextColor.YELLOW : NamedTextColor.AQUA,
                List.of(
                        PetGearTexts.plain(inBackpack ? "現在キャリー／水槽で背中に乗っています" : "キャリー／水槽で安全に背中へ追従します", NamedTextColor.GRAY),
                        PetGearTexts.plain("クリックで切替（Shift+F でも下ろせる）", NamedTextColor.GRAY)));
    }

    private ItemStack treatButton(EntityType type, PetRecord record) {
        int cd = rpgService != null && record != null ? rpgService.remainingTreatCooldownSec(record) : 0;
        String hint = PetSpecies.treatHint(type);
        Material icon = switch (type) {
            case WOLF -> Material.BONE;
            case CAT -> Material.COD;
            case FOX -> Material.SWEET_BERRIES;
            case PARROT -> Material.WHEAT_SEEDS;
            case ALLAY -> Material.AMETHYST_SHARD;
            case AXOLOTL -> Material.TROPICAL_FISH;
            case TROPICAL_FISH -> Material.KELP;
            default -> Material.APPLE;
        };
        List<Component> lore = new ArrayList<>();
        lore.add(PetGearTexts.plain("好物: " + hint, NamedTextColor.WHITE));
        lore.add(PetGearTexts.plain("効果: 絆XP +25 / HP 30% 回復", NamedTextColor.GREEN));
        if (cd > 0) {
            lore.add(PetGearTexts.plain("クールダウン: あと " + cd + " 秒", NamedTextColor.RED));
        } else {
            lore.add(PetGearTexts.plain("クリックで所持品から 1 個給餌", NamedTextColor.AQUA));
        }
        return chromeItem(icon, "おやつをあげる", cd > 0 ? NamedTextColor.GRAY : NamedTextColor.GOLD, lore);
    }

    private ItemStack closeButton() {
        return chromeItem(
                Material.BARRIER,
                "閉じる",
                NamedTextColor.RED,
                List.of(PetGearTexts.plain("クリックで閉じる", NamedTextColor.GRAY)));
    }

    private ItemStack chromeItem(Material mat, String title, NamedTextColor color, List<Component> lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(PetGearTexts.plain(title, color));
        if (lore != null && !lore.isEmpty()) {
            meta.lore(lore);
        }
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

    static String armorAffixSummaryLine(int defensePct, int healthPct, int knockbackPct) {
        return "付加効果: 防御+" + defensePct + "% / HP+" + healthPct + "% / KB耐性+" + knockbackPct + "%";
    }

    static String weaponAffixSummaryLine(int critPct) {
        return "武器付加: 会心 +" + critPct + "% (1.35倍)";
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
