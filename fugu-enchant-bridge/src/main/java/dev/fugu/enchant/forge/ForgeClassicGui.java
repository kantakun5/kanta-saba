package dev.fugu.enchant.forge;

import dev.fugu.enchant.forge.ForgeWireCodec.MaterialChoicePayload;
import dev.fugu.enchant.forge.ForgeWireCodec.PreviewPayload;
import dev.fugu.enchant.forge.ForgeWireCodec.SequencePayload;
import dev.fugu.enchant.forge.ForgeWireCodec.SlotPayload;
import dev.fugu.enchant.forge.ForgeWireCodec.SnapshotPayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Non-mod / {@code /forge classic} 54-slot authentic Minecraft chest GUI fallback for Enchant Forge
 * (keeps {@code companion-required: false} strictly intact).
 */
public final class ForgeClassicGui implements Listener {
    private static final TextColor TITLE_INK = TextColor.color(0x3F3F3F);
    private static final int[] INV_GRID_SLOTS = {
        0, 1, 2, 3, 9, 10, 11, 12, 18, 19, 20, 21, 27, 28, 29, 30, 36, 37, 38, 39
    };
    private static final int[] ENCHANT_CHOICE_SLOTS = {23, 24, 25, 26, 32, 33, 34, 35};
    private static final int SLOT_BASE_DISPLAY = 14;
    private static final int SLOT_ANVIL_ICON = 15;
    private static final int SLOT_MAT_DISPLAY = 16;
    private static final int SLOT_PREVIEW_BOOK = 41;
    private static final int SLOT_SELECT_ALL = 42;
    private static final int SLOT_CLEAR_SEL = 43;
    private static final int SLOT_FORGE_CTA = 44;
    private static final int SLOT_INV_PREV = 45;
    private static final int SLOT_INV_NEXT = 46;
    private static final int SLOT_STATUS_INFO = 49;
    private static final int SLOT_ENCH_PREV = 50;
    private static final int SLOT_ENCH_NEXT = 51;
    private static final int SLOT_RESET_BTN = 52;
    private static final int SLOT_CLOSE_BTN = 53;

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        final Map<Integer, Integer> guiSlotToInvSlot = new HashMap<>();
        final Map<Integer, String> guiSlotToEnchantKey = new HashMap<>();
        String termsFingerprint = "";
        boolean forgingPhase;
        int invPage;
        int enchantPage;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final ForgeSessionService service;

    public ForgeClassicGui(ForgeSessionService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    public void openOrUpdate(Player player, SnapshotPayload snap) {
        if (player == null || !player.isOnline() || snap == null) {
            return;
        }
        Holder holder;
        Inventory inv;
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder existing) {
            holder = existing;
            inv = existing.getInventory();
        } else {
            holder = new Holder();
            inv =
                    Bukkit.createInventory(
                            holder,
                            54,
                            Component.text("エンチャント鍛造 (クラシック)", TITLE_INK)
                                    .decoration(TextDecoration.ITALIC, false));
            holder.inventory = inv;
            render(inv, holder, snap);
            player.openInventory(inv);
            return;
        }
        render(inv, holder, snap);
    }

    private void render(Inventory inv, Holder holder, SnapshotPayload snap) {
        inv.clear();
        holder.guiSlotToInvSlot.clear();
        holder.guiSlotToEnchantKey.clear();
        holder.termsFingerprint = snap.termsFingerprint();
        holder.forgingPhase = "FORGING".equals(snap.phase());

        ItemStack filler = simpleItem(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.DARK_GRAY, List.of());
        for (int i = 0; i < 54; i++) {
            inv.setItem(i, filler);
        }

        // Left 4x5 inventory slots with pagination (left-click = base, right-click = material)
        List<SlotPayload> items = snap.inventorySlots();
        int invPageSize = INV_GRID_SLOTS.length;
        int invMaxPage = Math.max(0, (items.size() - 1) / invPageSize);
        holder.invPage = Math.max(0, Math.min(invMaxPage, holder.invPage));
        int invOffset = holder.invPage * invPageSize;
        for (int i = 0; i < invPageSize; i++) {
            int guiSlot = INV_GRID_SLOTS[i];
            int idx = invOffset + i;
            if (idx < items.size()) {
                SlotPayload s = items.get(idx);
                holder.guiSlotToInvSlot.put(guiSlot, s.slot());
                inv.setItem(guiSlot, buildInventoryTile(s, snap.selectedBaseSlot(), snap.selectedMaterialSlot()));
            } else {
                inv.setItem(guiSlot, null);
            }
        }
        if (invMaxPage > 0) {
            inv.setItem(
                    SLOT_INV_PREV,
                    simpleItem(
                            Material.ARROW,
                            "所持品 前ページ (" + (holder.invPage + 1) + "/" + (invMaxPage + 1) + ")",
                            NamedTextColor.YELLOW,
                            List.of("クリックで前のページへ")));
            inv.setItem(
                    SLOT_INV_NEXT,
                    simpleItem(
                            Material.ARROW,
                            "所持品 次ページ (" + (holder.invPage + 1) + "/" + (invMaxPage + 1) + ")",
                            NamedTextColor.YELLOW,
                            List.of("クリックで次のページへ")));
        }

        // Top right: base <- anvil <- material
        SlotPayload baseEntry = findSlot(items, snap.selectedBaseSlot());
        SlotPayload matEntry = findSlot(items, snap.selectedMaterialSlot());
        inv.setItem(
                SLOT_BASE_DISPLAY,
                baseEntry != null
                        ? buildSelectedSlotItem("ベース装備", baseEntry, NamedTextColor.GOLD)
                        : simpleItem(
                                Material.LIGHT_GRAY_STAINED_GLASS_PANE,
                                "ベース装備：未選択",
                                NamedTextColor.GRAY,
                                List.of("左の所持品を左クリックでセット")));
        inv.setItem(
                SLOT_ANVIL_ICON,
                simpleItem(
                        Material.ANVIL,
                        "エンチャント鍛造",
                        NamedTextColor.GOLD,
                        List.of(
                                "鍛冶スキル Lv." + snap.smithingLevel(),
                                String.format(Locale.US, "成功率補正: +%.1f%%", snap.smithingSuccessBonusPct()),
                                "左クリック=ベース / 右クリック=素材")));
        inv.setItem(
                SLOT_MAT_DISPLAY,
                matEntry != null
                        ? buildSelectedSlotItem("素材アイテム", matEntry, NamedTextColor.AQUA)
                        : simpleItem(
                                Material.LIGHT_GRAY_STAINED_GLASS_PANE,
                                "素材アイテム：未選択",
                                NamedTextColor.GRAY,
                                List.of("左の所持品を右クリックでセット")));

        if ("FORGING".equals(snap.phase()) || ("RESULT".equals(snap.phase()) && snap.sequence() != null)) {
            renderSequenceBar(inv, snap.sequence(), "FORGING".equals(snap.phase()));
        } else {
            // Material enchant choice toggles with pagination
            List<MaterialChoicePayload> choices = snap.materialEnchants();
            int enchPageSize = ENCHANT_CHOICE_SLOTS.length;
            int enchMaxPage = Math.max(0, (choices.size() - 1) / enchPageSize);
            holder.enchantPage = Math.max(0, Math.min(enchMaxPage, holder.enchantPage));
            int enchOffset = holder.enchantPage * enchPageSize;
            for (int i = 0; i < enchPageSize; i++) {
                int guiSlot = ENCHANT_CHOICE_SLOTS[i];
                int idx = enchOffset + i;
                if (idx < choices.size()) {
                    MaterialChoicePayload c = choices.get(idx);
                    holder.guiSlotToEnchantKey.put(guiSlot, c.key());
                    inv.setItem(guiSlot, buildChoiceTile(c, snap.currencyScale()));
                } else {
                    inv.setItem(guiSlot, null);
                }
            }
            if (enchMaxPage > 0) {
                inv.setItem(
                        SLOT_ENCH_PREV,
                        simpleItem(
                                Material.SPECTRAL_ARROW,
                                "エンチャ 前ページ (" + (holder.enchantPage + 1) + "/" + (enchMaxPage + 1) + ")",
                                NamedTextColor.AQUA,
                                List.of("クリックで前のページへ")));
                inv.setItem(
                        SLOT_ENCH_NEXT,
                        simpleItem(
                                Material.SPECTRAL_ARROW,
                                "エンチャ 次ページ (" + (holder.enchantPage + 1) + "/" + (enchMaxPage + 1) + ")",
                                NamedTextColor.AQUA,
                                List.of("クリックで次のページへ")));
            }
        }

        // Preview & controls
        PreviewPayload p = snap.preview();
        List<String> prevLore = new ArrayList<>();
        prevLore.add("選択数: " + p.selectedCount() + "種 / 目標最大 Lv." + p.maxTargetLevel());
        prevLore.add(
                String.format(
                        Locale.US,
                        "成功率: %.1f%% (基礎%.0f%% - 複数%.0f%% + 鍛冶%.1f%%)",
                        p.finalSuccessPct(),
                        p.baseSuccessPct(),
                        p.multiPenaltyPct(),
                        p.smithingBonusPct()));
        prevLore.add(
                String.format(
                        Locale.US, "大成功: %.1f%% / 大失敗: %.1f%%", p.greatSuccessPct(), p.critFailPct()));
        if (p.materialHasCurse()) {
            prevLore.add(
                    String.format(
                            Locale.US,
                            "⚠ 呪い混入率: 成功%.0f%% / 失敗%.0f%% / 大失敗%.0f%%",
                            p.curseRiskSuccessPct(),
                            p.curseRiskFailPct(),
                            p.curseRiskCritFailPct()));
        }
        prevLore.add(
                "費用: "
                        + ForgeMath.formatCoinsJa(p.totalCostMinor(), snap.currencyScale())
                        + " + XP Lv."
                        + p.requiredXpLevels());
        prevLore.add(
                "所持: "
                        + ForgeMath.formatCoinsJa(snap.balanceMinor(), snap.currencyScale())
                        + " / XP Lv."
                        + snap.playerXpLevel());
        inv.setItem(SLOT_PREVIEW_BOOK, simpleItem(Material.BOOK, "鍛造プレビュー", NamedTextColor.YELLOW, prevLore));

        inv.setItem(
                SLOT_SELECT_ALL,
                simpleItem(Material.LIME_DYE, "全選択", NamedTextColor.GREEN, List.of("選択可能なエンチャントを一括選択")));
        inv.setItem(
                SLOT_CLEAR_SEL,
                simpleItem(Material.GRAY_DYE, "選択解除", NamedTextColor.GRAY, List.of("チェックをすべて外す")));

        if (p.canStart() && !"FORGING".equals(snap.phase())) {
            inv.setItem(
                    SLOT_FORGE_CTA,
                    simpleItem(
                            Material.SMITHING_TABLE,
                            "★ 金床で鍛造開始！",
                            NamedTextColor.GOLD,
                            List.of(
                                    "成功率: " + String.format(Locale.US, "%.1f%%", p.finalSuccessPct()),
                                    "費用: " + ForgeMath.formatCoinsJa(p.totalCostMinor(), snap.currencyScale()),
                                    "クリックでカンカン鍛造開始！")));
        } else {
            inv.setItem(
                    SLOT_FORGE_CTA,
                    simpleItem(
                            Material.BARRIER,
                            "鍛造不可",
                            NamedTextColor.RED,
                            List.of(p.blockReason().isEmpty() ? "条件未達" : p.blockReason())));
        }

        inv.setItem(
                SLOT_STATUS_INFO,
                simpleItem(
                        Material.PAPER,
                        snap.notice().isEmpty() ? "エンチャント鍛造" : snap.notice(),
                        snap.noticeError() ? NamedTextColor.RED : NamedTextColor.WHITE,
                        List.of("保険なしガチンコ勝負 / 失敗時 耐久-25%", "大失敗時 対象エンチャ Lv-10%")));
        inv.setItem(
                SLOT_RESET_BTN,
                simpleItem(Material.CLOCK, "準備に戻る", NamedTextColor.YELLOW, List.of("選択をリセットして次を準備")));
        inv.setItem(
                SLOT_CLOSE_BTN,
                simpleItem(Material.OAK_DOOR, "閉じる", NamedTextColor.GRAY, List.of("鍛造画面を閉じます")));
    }

    private void renderSequenceBar(Inventory inv, SequencePayload seq, boolean forging) {
        if (seq == null) {
            return;
        }
        Material barMat =
                forging
                        ? Material.ORANGE_STAINED_GLASS_PANE
                        : switch (seq.outcome()) {
                            case "GREAT_SUCCESS" -> Material.YELLOW_STAINED_GLASS_PANE;
                            case "SUCCESS" -> Material.LIME_STAINED_GLASS_PANE;
                            case "FAIL" -> Material.RED_STAINED_GLASS_PANE;
                            default -> Material.PURPLE_STAINED_GLASS_PANE;
                        };
        String title = forging ? "金床で鍛造中…（ワールドの金床を確認！）" : seq.resultHeadline();
        List<String> lore = List.of(forging ? "成功 vs 失敗 せめぎ合い中！" : seq.resultDetail());
        for (int slot : ENCHANT_CHOICE_SLOTS) {
            inv.setItem(slot, simpleItem(barMat, title, NamedTextColor.GOLD, lore));
        }
    }

    private static ItemStack buildInventoryTile(SlotPayload s, int selBase, int selMat) {
        Material mat = resolveMaterial(s.materialKey());
        List<String> lore = new ArrayList<>();
        lore.add(s.enchantSummary());
        if (s.cursed()) {
            lore.add("⚠ 呪い付き（混入リスクあり）");
        }
        if (s.slot() == selBase) {
            lore.add("▶ ベース装備に選択中");
        } else if (s.slot() == selMat) {
            lore.add("▶ 素材アイテムに選択中");
        } else {
            if (s.baseEligible()) {
                lore.add("左クリック: ベース装備にセット");
            }
            if (s.materialEligible()) {
                lore.add("右クリック: 素材アイテムにセット");
            }
        }
        NamedTextColor col =
                s.slot() == selBase
                        ? NamedTextColor.GOLD
                        : (s.slot() == selMat ? NamedTextColor.AQUA : NamedTextColor.WHITE);
        return simpleItem(mat, s.displayName(), col, lore);
    }

    private static ItemStack buildSelectedSlotItem(String role, SlotPayload s, NamedTextColor col) {
        List<String> lore = List.of(s.enchantSummary(), "クリックで解除");
        return simpleItem(resolveMaterial(s.materialKey()), role + ": " + s.displayName(), col, lore);
    }

    private static ItemStack buildChoiceTile(MaterialChoicePayload c, int scale) {
        Material icon = !c.selectable() ? Material.BARRIER : (c.selected() ? Material.ENCHANTED_BOOK : Material.BOOK);
        NamedTextColor col =
                !c.selectable() ? NamedTextColor.RED : (c.selected() ? NamedTextColor.GREEN : NamedTextColor.WHITE);
        List<String> lore = new ArrayList<>();
        if (c.baseLevel() > 0) {
            lore.add(
                    "合体: Lv." + c.baseLevel() + " + Lv." + c.materialLevel() + " → 通常 Lv." + c.previewNormalLevel());
            lore.add("大成功時: Lv." + c.previewGreatLevel());
        } else {
            lore.add("移植: Lv." + c.materialLevel() + " → 通常 Lv." + c.previewNormalLevel());
            lore.add("大成功時: Lv." + c.previewGreatLevel());
        }
        lore.add("単体費用: " + ForgeMath.formatCoinsJa(c.singleCostMinor(), scale));
        if (!c.selectable()) {
            lore.add("不可: " + c.conflictReason());
        } else {
            lore.add(c.selected() ? "[選択中] クリックで解除" : "[未選択] クリックで選択");
        }
        String prefix = c.selected() ? "☑ " : "☐ ";
        return simpleItem(icon, prefix + c.jaName(), col, lore);
    }

    private static SlotPayload findSlot(List<SlotPayload> slots, int target) {
        if (target < 0) {
            return null;
        }
        for (SlotPayload s : slots) {
            if (s.slot() == target) {
                return s;
            }
        }
        return null;
    }

    private static Material resolveMaterial(String key) {
        if (key != null && !key.isBlank()) {
            NamespacedKey nk = NamespacedKey.fromString(key.toLowerCase(Locale.ROOT));
            if (nk != null) {
                Material m = Registry.MATERIAL.get(nk);
                if (m != null && !m.isAir()) {
                    return m;
                }
            }
        }
        return Material.IRON_SWORD;
    }

    private static ItemStack simpleItem(Material mat, String name, NamedTextColor color, List<String> loreLines) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
            if (loreLines != null && !loreLines.isEmpty()) {
                List<Component> comps = new ArrayList<>(loreLines.size());
                for (String line : loreLines) {
                    comps.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
                }
                meta.lore(comps);
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        return item;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        int raw = event.getRawSlot();
        if (raw == SLOT_CLOSE_BTN) {
            player.closeInventory();
            return;
        }
        if (holder.forgingPhase) {
            return;
        }
        if (raw == SLOT_INV_PREV) {
            holder.invPage = Math.max(0, holder.invPage - 1);
            service.refreshView(player);
            return;
        }
        if (raw == SLOT_INV_NEXT) {
            holder.invPage++;
            service.refreshView(player);
            return;
        }
        if (raw == SLOT_ENCH_PREV) {
            holder.enchantPage = Math.max(0, holder.enchantPage - 1);
            service.refreshView(player);
            return;
        }
        if (raw == SLOT_ENCH_NEXT) {
            holder.enchantPage++;
            service.refreshView(player);
            return;
        }
        if (raw == SLOT_RESET_BTN) {
            holder.invPage = 0;
            holder.enchantPage = 0;
            service.handleResetPrep(player);
            return;
        }
        if (raw == SLOT_BASE_DISPLAY) {
            service.handleClearBase(player);
            return;
        }
        if (raw == SLOT_MAT_DISPLAY) {
            service.handleClearMaterial(player);
            return;
        }
        if (raw == SLOT_SELECT_ALL) {
            service.handleSelectAll(player);
            return;
        }
        if (raw == SLOT_CLEAR_SEL) {
            service.handleClearSelection(player);
            return;
        }
        if (raw == SLOT_FORGE_CTA) {
            service.handleStartForge(player, holder.termsFingerprint);
            return;
        }
        Integer invSlot = holder.guiSlotToInvSlot.get(raw);
        if (invSlot != null) {
            if (event.getClick() == ClickType.RIGHT || event.getClick() == ClickType.SHIFT_RIGHT) {
                service.handleSelectMaterial(player, invSlot);
            } else {
                service.handleSelectBase(player, invSlot);
            }
            return;
        }
        String enchKey = holder.guiSlotToEnchantKey.get(raw);
        if (enchKey != null) {
            service.handleToggleEnchant(player, enchKey);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Holder && event.getPlayer() instanceof Player player) {
            service.onClassicGuiClosed(player);
        }
    }
}
