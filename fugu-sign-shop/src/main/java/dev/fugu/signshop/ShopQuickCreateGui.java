package dev.fugu.signshop;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * 27-slot one-touch GUI for creating a new sign shop (Shift+Left-Click chest/barrel or
 * {@code /fugushop create}) and managing an existing owned shop (Shift+Left-Click own shop or
 * Left-Click own shop in {@link ShopBrowserGui}).
 */
public final class ShopQuickCreateGui {
    static final int SIZE = 27;

    static final int SLOT_MODE = 0;
    static final int SLOT_ORACLE = 2;
    static final int SLOT_PREVIEW = 4;
    static final int SLOT_SWAP_ITEM = 6;
    static final int SLOT_DELETE = 8;

    static final int SLOT_MINUS_LARGE = 10;
    static final int SLOT_MINUS_MED = 11;
    static final int SLOT_MINUS_SMALL = 12;
    static final int SLOT_PRICE_DISPLAY = 13;
    static final int SLOT_PLUS_SMALL = 14;
    static final int SLOT_PLUS_MED = 15;
    static final int SLOT_PLUS_LARGE = 16;

    static final int SLOT_PRESET_10 = 18;
    static final int SLOT_PRESET_50 = 19;
    static final int SLOT_PRESET_100 = 20;
    static final int SLOT_PRESET_500 = 21;
    static final int SLOT_PRESET_1000 = 22;
    static final int SLOT_PRESET_5000 = 23;
    static final int SLOT_CANCEL = 24;
    static final int SLOT_CONFIRM = 26;

    public enum GuiMode {
        CREATE,
        MANAGE
    }

    /** Pure-Java editable price/mode state for unit testing without Bukkit server. */
    static final class SessionState {
        final GuiMode guiMode;
        final UUID existingShopId;
        final String worldName;
        final int chestX;
        final int chestY;
        final int chestZ;
        final int scale;
        ItemStack template;
        ShopMode shopMode;
        PricingMode pricingMode;
        long manualPriceMinor;
        boolean deleteArmed;
        long deleteArmedAtMs;
        boolean submitted;

        SessionState(
                GuiMode guiMode,
                UUID existingShopId,
                String worldName,
                int chestX,
                int chestY,
                int chestZ,
                int scale,
                ItemStack template,
                ShopMode shopMode,
                PricingMode pricingMode,
                long manualPriceMinor) {
            this.guiMode = guiMode;
            this.existingShopId = existingShopId;
            this.worldName = worldName;
            this.chestX = chestX;
            this.chestY = chestY;
            this.chestZ = chestZ;
            this.scale = Math.max(0, scale);
            this.template = template == null ? null : template.clone();
            if (this.template != null) {
                this.template.setAmount(1);
            }
            this.shopMode = shopMode == null ? ShopMode.SELL : shopMode;
            this.pricingMode = pricingMode == null ? PricingMode.MANUAL : pricingMode;
            this.manualPriceMinor = clampManualPrice(manualPriceMinor, this.scale);
            this.deleteArmed = false;
        }

        void toggleShopMode() {
            this.shopMode = this.shopMode == ShopMode.SELL ? ShopMode.BUY : ShopMode.SELL;
            this.deleteArmed = false;
        }

        void toggleOracle(long fallbackOracleMinor) {
            if (this.pricingMode == PricingMode.ORACLE) {
                this.pricingMode = PricingMode.MANUAL;
                if (fallbackOracleMinor > 0L) {
                    this.manualPriceMinor = clampManualPrice(fallbackOracleMinor, scale);
                }
            } else {
                this.pricingMode = PricingMode.ORACLE;
            }
            this.deleteArmed = false;
        }

        void applyMajorDelta(long deltaMajor, long currentOracleMinor) {
            long base =
                    this.pricingMode == PricingMode.ORACLE && currentOracleMinor > 0L
                            ? currentOracleMinor
                            : this.manualPriceMinor;
            long unit = unitMinor(scale);
            long deltaMinor;
            try {
                deltaMinor = Math.multiplyExact(deltaMajor, unit);
            } catch (ArithmeticException ex) {
                deltaMinor = deltaMajor > 0 ? ShopPriceParser.MAX_PRICE_MINOR : -ShopPriceParser.MAX_PRICE_MINOR;
            }
            long next;
            try {
                next = Math.addExact(base, deltaMinor);
            } catch (ArithmeticException ex) {
                next = deltaMinor > 0 ? ShopPriceParser.MAX_PRICE_MINOR : 1L;
            }
            this.pricingMode = PricingMode.MANUAL;
            this.manualPriceMinor = clampManualPrice(next, scale);
            this.deleteArmed = false;
        }

        void setPresetMajor(long major) {
            long unit = unitMinor(scale);
            long minor;
            try {
                minor = Math.multiplyExact(major, unit);
            } catch (ArithmeticException ex) {
                minor = ShopPriceParser.MAX_PRICE_MINOR;
            }
            this.pricingMode = PricingMode.MANUAL;
            this.manualPriceMinor = clampManualPrice(minor, scale);
            this.deleteArmed = false;
        }

        void matchOracleAsManual(long oracleMinor) {
            if (oracleMinor > 0L) {
                this.pricingMode = PricingMode.MANUAL;
                this.manualPriceMinor = clampManualPrice(oracleMinor, scale);
                this.deleteArmed = false;
            }
        }

        static long unitMinor(int scale) {
            long u = 1L;
            for (int i = 0; i < Math.max(0, Math.min(9, scale)); i++) {
                u *= 10L;
            }
            return u;
        }

        static long clampManualPrice(long minor, int scale) {
            long min = unitMinor(scale); // minimum 1 coin for quick buttons
            if (minor < 1L) {
                return Math.min(min, ShopPriceParser.MAX_PRICE_MINOR);
            }
            return Math.min(minor, ShopPriceParser.MAX_PRICE_MINOR);
        }
    }

    private final ShopStore store;
    private final ShopPricing pricing;
    private final ShopSalesLedger salesLedger;
    private final int taxPercent;

    public ShopQuickCreateGui(
            ShopStore store, ShopPricing pricing, ShopSalesLedger salesLedger, int taxPercent) {
        this.store = store;
        this.pricing = pricing;
        this.salesLedger = salesLedger;
        this.taxPercent = ShopTax.clampPercent(taxPercent);
    }

    public void openCreate(Player player, Block chestBlock, ItemStack handItem) {
        if (player == null || chestBlock == null || handItem == null) {
            return;
        }
        ItemStack template = handItem.clone();
        template.setAmount(1);
        int scale = pricing != null ? pricing.scale() : 2;
        OptionalLong oracleOpt =
                pricing != null ? pricing.liveOracleQuoteMinor(template) : OptionalLong.empty();
        PricingMode initialPricing = oracleOpt.isPresent() ? PricingMode.ORACLE : PricingMode.MANUAL;
        long initialManual =
                oracleOpt.isPresent()
                        ? oracleOpt.getAsLong()
                        : 100L * SessionState.unitMinor(scale);
        SessionState state =
                new SessionState(
                        GuiMode.CREATE,
                        null,
                        chestBlock.getWorld().getName(),
                        chestBlock.getX(),
                        chestBlock.getY(),
                        chestBlock.getZ(),
                        scale,
                        template,
                        ShopMode.SELL,
                        initialPricing,
                        initialManual);
        openState(player, state);
    }

    public void openManage(Player player, ShopRecord shop) {
        if (player == null || shop == null) {
            return;
        }
        int scale = pricing != null ? pricing.scale() : 2;
        OptionalLong oracleOpt =
                pricing != null ? pricing.liveOracleQuoteMinor(shop.template()) : OptionalLong.empty();
        long manualBase =
                shop.unitPriceMinor() > 0L
                        ? shop.unitPriceMinor()
                        : oracleOpt.orElse(100L * SessionState.unitMinor(scale));
        SessionState state =
                new SessionState(
                        GuiMode.MANAGE,
                        shop.shopId(),
                        shop.worldName(),
                        shop.chestX(),
                        shop.chestY(),
                        shop.chestZ(),
                        scale,
                        shop.template(),
                        shop.mode(),
                        shop.pricingMode(),
                        manualBase);
        openState(player, state);
    }

    void openState(Player player, SessionState state) {
        Component title =
                state.guiMode == GuiMode.CREATE
                        ? Component.text("看板店 ワンタッチ出店", NamedTextColor.DARK_GRAY, TextDecoration.BOLD)
                        : Component.text("マイ看板店 管理", NamedTextColor.DARK_GRAY, TextDecoration.BOLD);
        Holder holder = new Holder(state);
        Inventory inv = Bukkit.createInventory(holder, SIZE, title);
        holder.inventory = inv;
        paint(player, state, inv);
        player.openInventory(inv);
    }

    void paint(Player player, SessionState state, Inventory inv) {
        ItemStack bg = filler();
        for (int i = 0; i < SIZE; i++) {
            inv.setItem(i, bg);
        }

        OptionalLong oracleOpt =
                pricing != null ? pricing.liveOracleQuoteMinor(state.template) : OptionalLong.empty();
        long effectiveMinor =
                state.pricingMode == PricingMode.ORACLE
                        ? (oracleOpt.isPresent()
                                ? oracleOpt.getAsLong()
                                : (pricing != null
                                        ? pricing.liveOracle(state.template).amountMinor()
                                        : state.manualPriceMinor))
                        : state.manualPriceMinor;
        String effectiveText = ShopPriceParser.formatMinor(effectiveMinor, state.scale);
        String oracleText =
                oracleOpt.isPresent()
                        ? ShopPriceParser.formatMinor(oracleOpt.getAsLong(), state.scale) + " ふぐコイン"
                        : "相場データなし（手動推奨）";

        // Slot 0: Mode toggle
        boolean isSell = state.shopMode == ShopMode.SELL;
        inv.setItem(
                SLOT_MODE,
                button(
                        isSell ? Material.EMERALD : Material.GOLD_INGOT,
                        "モード: " + state.shopMode.label(),
                        state.shopMode.color(),
                        List.of(
                                plain(
                                        isSell
                                                ? "チェストの在庫を他プレイヤーへ販売"
                                                : "他プレイヤーからアイテムを自動買取",
                                        NamedTextColor.GRAY),
                                plain("クリックで 販売 / 買取 を切替", NamedTextColor.YELLOW))));

        // Slot 2: Oracle toggle
        boolean isOracle = state.pricingMode == PricingMode.ORACLE;
        ItemStack oracleBtn =
                button(
                        Material.NETHER_STAR,
                        isOracle ? "▶ ★相場連動 (ON)" : "★相場連動 (OFF)",
                        isOracle ? NamedTextColor.AQUA : NamedTextColor.GRAY,
                        List.of(
                                plain("現在の相場価格: " + oracleText, NamedTextColor.WHITE),
                                plain("ONにすると相場に合わせて自動価格調整", NamedTextColor.GRAY),
                                plain("クリックで 相場連動 / 手動価格 を切替", NamedTextColor.YELLOW)));
        if (isOracle) {
            glint(oracleBtn);
        }
        inv.setItem(SLOT_ORACLE, oracleBtn);

        // Slot 4: Preview item
        inv.setItem(SLOT_PREVIEW, buildPreviewIcon(player, state, effectiveText, oracleText));

        // Manage-only slots: swap item & delete
        if (state.guiMode == GuiMode.MANAGE) {
            inv.setItem(
                    SLOT_SWAP_ITEM,
                    button(
                            Material.ANVIL,
                            "手持ちアイテムに商品変更",
                            NamedTextColor.YELLOW,
                            List.of(
                                    plain("いま右手(メインハンド)に持っている", NamedTextColor.GRAY),
                                    plain("アイテムへ取扱商品を切り替えます", NamedTextColor.GRAY),
                                    plain("クリックで切替（保存ボタンで確定）", NamedTextColor.AQUA))));
            ItemStack delBtn =
                    state.deleteArmed
                            ? button(
                                    Material.REDSTONE_BLOCK,
                                    "⚠ もう一度クリックで完全削除！",
                                    NamedTextColor.RED,
                                    List.of(
                                            plain("看板と浮遊表示を撤去します", NamedTextColor.YELLOW),
                                            plain("チェスト内のアイテムは消えません", NamedTextColor.GRAY)))
                            : button(
                                    Material.TNT,
                                    "この看板店を削除",
                                    NamedTextColor.RED,
                                    List.of(
                                            plain("誤爆防止のため2クリック確認", NamedTextColor.GRAY),
                                            plain("チェスト中身はそのまま残ります", NamedTextColor.GRAY)));
            inv.setItem(SLOT_DELETE, delBtn);
        }

        // Row 1: Fine price adjustments
        inv.setItem(
                SLOT_MINUS_LARGE,
                deltaButton(Material.RED_CONCRETE, "-1,000", "Shift+クリック: -10,000", NamedTextColor.RED));
        inv.setItem(
                SLOT_MINUS_MED,
                deltaButton(Material.RED_STAINED_GLASS_PANE, "-100", "Shift+クリック: -500", NamedTextColor.RED));
        inv.setItem(
                SLOT_MINUS_SMALL,
                deltaButton(Material.ORANGE_STAINED_GLASS_PANE, "-10", "Shift+クリック: -1", NamedTextColor.GOLD));

        List<Component> priceLore = new ArrayList<>();
        priceLore.add(
                plain(
                        "価格方式: " + (isOracle ? "★相場連動 (Oracle自動)" : "手動固定"),
                        isOracle ? NamedTextColor.AQUA : NamedTextColor.WHITE));
        priceLore.add(plain("参考相場: " + oracleText, NamedTextColor.GRAY));
        if (oracleOpt.isPresent()) {
            priceLore.add(plain("クリックで参考相場を手動価格にコピー", NamedTextColor.YELLOW));
        }
        inv.setItem(
                SLOT_PRICE_DISPLAY,
                button(
                        Material.SUNFLOWER,
                        "設定価格: " + effectiveText + " ふぐコイン" + (isOracle ? " ★" : ""),
                        NamedTextColor.GOLD,
                        priceLore));

        inv.setItem(
                SLOT_PLUS_SMALL,
                deltaButton(Material.LIME_STAINED_GLASS_PANE, "+10", "Shift+クリック: +1", NamedTextColor.GREEN));
        inv.setItem(
                SLOT_PLUS_MED,
                deltaButton(Material.GREEN_STAINED_GLASS_PANE, "+100", "Shift+クリック: +500", NamedTextColor.GREEN));
        inv.setItem(
                SLOT_PLUS_LARGE,
                deltaButton(Material.DIAMOND, "+1,000", "Shift+クリック: +10,000", NamedTextColor.AQUA));

        // Row 2: One-click price presets + Cancel + Confirm
        inv.setItem(SLOT_PRESET_10, presetButton(Material.GOLD_NUGGET, 10));
        inv.setItem(SLOT_PRESET_50, presetButton(Material.GOLD_NUGGET, 50));
        inv.setItem(SLOT_PRESET_100, presetButton(Material.GOLD_INGOT, 100));
        inv.setItem(SLOT_PRESET_500, presetButton(Material.GOLD_INGOT, 500));
        inv.setItem(SLOT_PRESET_1000, presetButton(Material.GOLD_BLOCK, 1_000));
        inv.setItem(SLOT_PRESET_5000, presetButton(Material.EMERALD_BLOCK, 5_000));

        inv.setItem(
                SLOT_CANCEL,
                button(
                        Material.BARRIER,
                        "キャンセル",
                        NamedTextColor.RED,
                        List.of(plain("クリックで画面を閉じる", NamedTextColor.GRAY))));

        ItemStack confirmBtn =
                button(
                        Material.LIME_CONCRETE,
                        state.guiMode == GuiMode.CREATE ? "✔ この内容で出店する！" : "✔ 変更を保存する！",
                        NamedTextColor.GREEN,
                        List.of(
                                plain(
                                        ItemNames.japanese(state.template)
                                                + " / "
                                                + state.shopMode.label()
                                                + " / "
                                                + effectiveText
                                                + " ふぐコイン",
                                        NamedTextColor.WHITE),
                                plain(
                                        "手数料: 現地・遠隔一律 " + taxPercent + "%（売上側負担）",
                                        NamedTextColor.GRAY),
                                plain(
                                        state.guiMode == GuiMode.CREATE
                                                ? "看板と浮遊商品表示を自動で設置します"
                                                : "看板とブラウザー表示を即時更新します",
                                        NamedTextColor.AQUA)));
        glint(confirmBtn);
        inv.setItem(SLOT_CONFIRM, confirmBtn);
    }

    private ItemStack buildPreviewIcon(
            Player player, SessionState state, String effectiveText, String oracleText) {
        ItemStack icon =
                (state.template == null || ItemNames.isAir(state.template.getType()))
                        ? new ItemStack(Material.CHEST)
                        : state.template.clone();
        icon.setAmount(1);
        ItemMeta meta = icon.getItemMeta();
        if (meta == null) {
            return icon;
        }
        if (!meta.hasDisplayName()) {
            meta.displayName(plain(ItemNames.japanese(icon), NamedTextColor.WHITE));
        }
        List<Component> lore = new ArrayList<>();
        if (meta.hasLore() && meta.lore() != null) {
            lore.addAll(meta.lore());
        }
        lore.add(plain("────────────", NamedTextColor.DARK_GRAY));
        lore.add(
                plain("モード: ", NamedTextColor.GRAY)
                        .append(plain(state.shopMode.label(), state.shopMode.color())));
        lore.add(
                plain("設定価格: ", NamedTextColor.GRAY)
                        .append(plain(effectiveText + " ふぐコイン", NamedTextColor.GOLD)));
        lore.add(plain("参考相場: " + oracleText, NamedTextColor.GRAY));
        lore.add(
                plain(
                        "税制: 現地・遠隔一律 " + taxPercent + "%（半額国庫 / 半額焼却）",
                        NamedTextColor.GRAY));
        lore.add(
                plain(
                        "チェスト: "
                                + state.worldName
                                + " ("
                                + state.chestX
                                + ", "
                                + state.chestY
                                + ", "
                                + state.chestZ
                                + ")",
                        NamedTextColor.DARK_GRAY));
        if (state.guiMode == GuiMode.MANAGE && store != null && state.existingShopId != null) {
            store.byId(state.existingShopId)
                    .ifPresent(
                            shop -> {
                                int stock = ShopVisuals.stockForSign(shop);
                                String label = shop.mode() == ShopMode.SELL ? "現在の在庫: " : "現在の買取枠: ";
                                lore.add(plain(label + stock + " 個", NamedTextColor.GREEN));
                            });
            if (salesLedger != null && player != null) {
                ShopSalesLedger.OwnerTotals totals = salesLedger.totalsForOwner(player.getUniqueId());
                lore.add(
                        plain(
                                "累計売上: "
                                        + totals.sellCount()
                                        + "件 (+"
                                        + ShopPriceParser.formatMinor(totals.sellNetMinor(), state.scale)
                                        + ")",
                                NamedTextColor.AQUA));
            }
        } else {
            lore.add(plain("※チェストを壊すときはShiftを離して左クリック", NamedTextColor.DARK_GRAY));
        }
        meta.lore(lore);
        icon.setItemMeta(meta);
        return icon;
    }

    ShopPricing pricing() {
        return pricing;
    }

    static void playClick(Player player) {
        if (player != null && Bukkit.getServer() != null) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
        }
    }

    static void playSuccess(Player player) {
        if (player != null && Bukkit.getServer() != null) {
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.3f);
        }
    }

    private static ItemStack deltaButton(
            Material mat, String title, String shiftHint, NamedTextColor color) {
        return button(
                mat,
                title + " コイン",
                color,
                List.of(
                        plain("クリックで " + title + " コイン", NamedTextColor.GRAY),
                        plain(shiftHint, NamedTextColor.DARK_GRAY)));
    }

    private static ItemStack presetButton(Material mat, long major) {
        return button(
                mat,
                String.format("%,d コイン", major),
                NamedTextColor.YELLOW,
                List.of(plain("ワンクリックで価格を " + String.format("%,d", major) + " に設定", NamedTextColor.GRAY)));
    }

    private static void glint(ItemStack stack) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setEnchantmentGlintOverride(true);
            stack.setItemMeta(meta);
        }
    }

    private static ItemStack filler() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack button(
            Material material, String title, NamedTextColor color, List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(plain(title, color));
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    public static final class Holder implements InventoryHolder {
        final SessionState state;
        Inventory inventory;

        Holder(SessionState state) {
            this.state = state;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
