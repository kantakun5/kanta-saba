package dev.fugu.raid;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Vanilla 27-slot chest GUI for the in-raid Wandering Peddler following {@code
 * MINECRAFT-UI-DESIGN-SYSTEM.md} §5 (B-173).
 */
public final class RaidPeddlerGui {
    public static final int GUI_SIZE = 27;
    public static final Component TITLE =
            Component.text("迷宮の行商人", NamedTextColor.GOLD)
                    .decoration(TextDecoration.BOLD, true);
    public static final NamespacedKey OFFER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:peddler_offer"));

    public static final String OFFER_TACTICAL_PACK = "tactical_pack";
    public static final String OFFER_SONAR_SYRINGE = "sonar_syringe";
    public static final String OFFER_RAID_KEY = "raid_key";
    public static final String OFFER_PARTY_BUFF = "party_buff";

    public static final int SLOT_INFO = 4;
    public static final int SLOT_OFFER_TACTICAL_PACK = 10;
    public static final int SLOT_OFFER_SONAR_SYRINGE = 12;
    public static final int SLOT_OFFER_RAID_KEY = 14;
    public static final int SLOT_OFFER_PARTY_BUFF = 16;
    public static final int SLOT_CLOSE = 26;

    public record OfferSpec(
            String id,
            int slot,
            Material icon,
            String title,
            String detail,
            long minArtifactCoins,
            int maxStock,
            int requiredFreeSlots) {}

    public static final List<OfferSpec> OFFERS =
            List.of(
                    new OfferSpec(
                            OFFER_TACTICAL_PACK,
                            SLOT_OFFER_TACTICAL_PACK,
                            Material.GLISTERING_MELON_SLICE,
                            "応急回復キット ×2 ＋ スモークボム ×1",
                            "緊急回復とタゲ切り煙幕の戦術パック",
                            1_000L,
                            2,
                            3),
                    new OfferSpec(
                            OFFER_SONAR_SYRINGE,
                            SLOT_OFFER_SONAR_SYRINGE,
                            Material.RECOVERY_COMPASS,
                            "探知ソナー ×1 ＋ 蘇生注射器 ×1",
                            "探索支援と味方即時蘇生の高級パック",
                            2_000L,
                            2,
                            2),
                    new OfferSpec(
                            OFFER_RAID_KEY,
                            SLOT_OFFER_RAID_KEY,
                            Material.TRIPWIRE_HOOK,
                            "レイド鍵 ×1",
                            "施錠金庫や予備脱出を即時解錠できる鍵",
                            3_000L,
                            1,
                            1),
                    new OfferSpec(
                            OFFER_PARTY_BUFF,
                            SLOT_OFFER_PARTY_BUFF,
                            Material.BEACON,
                            "パーティ戦術バフ（3分間）",
                            "耐性I ＋ 移動速度I ＋ 攻撃力上昇I（レイド内全員・180秒）",
                            2_500L,
                            1,
                            0));

    private RaidPeddlerGui() {}

    public static OfferSpec offerById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (OfferSpec offer : OFFERS) {
            if (offer.id().equals(id)) {
                return offer;
            }
        }
        return null;
    }

    public static void open(
            Player player, String runId, Map<String, Integer> remainingStockByOffer) {
        if (player == null || runId == null || runId.isBlank()) {
            return;
        }
        RaidPeddlerHolder holder = new RaidPeddlerHolder(player.getUniqueId(), runId);
        Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, TITLE);
        holder.setInventory(inv);
        populateInventory(inv, remainingStockByOffer);
        player.openInventory(inv);
    }

    public static void populateInventory(
            Inventory inv, Map<String, Integer> remainingStockByOffer) {
        Objects.requireNonNull(inv, "inv");
        ItemStack filler = RaidLobbyGui.fillerPane();
        for (int i = 0; i < GUI_SIZE; i++) {
            inv.setItem(i, filler);
        }
        inv.setItem(
                SLOT_INFO,
                buildButton(
                        Material.COMPASS,
                        "",
                        "迷宮の行商人の取引所",
                        NamedTextColor.YELLOW,
                        List.of(
                                "現在のランで入手した未抽出の鑑定お宝 1点と交換",
                                "条件を満たす中で最も鑑定額が低いお宝から自動消費します",
                                "ラン単位の在庫限り（持ち帰り不可の戦術物資）"),
                        false));

        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        for (OfferSpec offer : OFFERS) {
            int stock =
                    remainingStockByOffer != null
                            ? Math.max(0, remainingStockByOffer.getOrDefault(offer.id(), 0))
                            : offer.maxStock();
            boolean available = stock > 0;
            List<String> lore = new ArrayList<>();
            lore.add(offer.detail());
            lore.add("交換条件: 未抽出の鑑定お宝 1点 (¥" + nf.format(offer.minArtifactCoins()) + " 以上)");
            lore.add(available ? "残り在庫: " + stock + " / " + offer.maxStock() : "売り切れ（このランの在庫なし）");
            lore.add(available ? "クリックで物々交換" : "交換不可");
            NamespacedKey iconModel = available ? offerIconModel(offer.id()) : null;
            inv.setItem(
                    offer.slot(),
                    buildButton(
                            available ? offer.icon() : Material.GRAY_DYE,
                            iconModel,
                            available ? offer.id() : "",
                            offer.title(),
                            available ? NamedTextColor.GREEN : NamedTextColor.DARK_GRAY,
                            lore,
                            available && iconModel == null));
        }

        inv.setItem(
                SLOT_CLOSE,
                buildButton(
                        Material.BARRIER,
                        "close",
                        "閉じる",
                        NamedTextColor.RED,
                        List.of("取引画面を閉じます"),
                        false));
    }

    public static String readOfferAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null
                ? null
                : meta.getPersistentDataContainer().get(OFFER_KEY, PersistentDataType.STRING);
    }

    /**
     * Finds the cheapest eligible unextracted current-run artifact slot ({@code 0..35} for storage,
     * or {@code -1} for offhand, or {@code Integer.MIN_VALUE} if none qualifies).
     */
    public static int findCheapestEligibleArtifactSlot(
            ItemStack[] storage, ItemStack offHand, String activeRunId, long minValueMinor) {
        int bestSlot = Integer.MIN_VALUE;
        long bestMinor = Long.MAX_VALUE;
        if (storage != null) {
            for (int i = 0; i < storage.length; i++) {
                long val = RaidArtifactItems.readCurrentRunArtifactValueMinor(storage[i], activeRunId);
                if (val >= minValueMinor && val < bestMinor) {
                    bestMinor = val;
                    bestSlot = i;
                }
            }
        }
        long offVal = RaidArtifactItems.readCurrentRunArtifactValueMinor(offHand, activeRunId);
        if (offVal >= minValueMinor && offVal < bestMinor) {
            bestSlot = -1;
        }
        return bestSlot;
    }

    static NamespacedKey offerIconModel(String offerId) {
        if (offerId == null) {
            return null;
        }
        return switch (offerId) {
            case OFFER_TACTICAL_PACK -> RaidItemModels.TACTICAL_MEDKIT;
            case OFFER_SONAR_SYRINGE -> RaidItemModels.TACTICAL_SONAR_COMPASS;
            case OFFER_RAID_KEY -> RaidItemModels.RAID_KEY;
            default -> null;
        };
    }

    private static ItemStack buildButton(
            Material material,
            String offerAction,
            String title,
            NamedTextColor color,
            List<String> loreLines,
            boolean glint) {
        return buildButton(material, null, offerAction, title, color, loreLines, glint);
    }

    private static ItemStack buildButton(
            Material material,
            NamespacedKey iconModel,
            String offerAction,
            String title,
            NamedTextColor color,
            List<String> loreLines,
            boolean glint) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>(loreLines.size());
            for (String line : loreLines) {
                lore.add(
                        Component.text(line, NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            if (iconModel != null) {
                RaidItemModels.apply(meta, iconModel);
            }
            if (glint) {
                meta.setEnchantmentGlintOverride(true);
            }
            if (offerAction != null && !offerAction.isBlank()) {
                meta.getPersistentDataContainer()
                        .set(OFFER_KEY, PersistentDataType.STRING, offerAction);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
