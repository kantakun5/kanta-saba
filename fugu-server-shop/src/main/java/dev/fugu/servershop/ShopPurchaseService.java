package dev.fugu.servershop;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopPurchaseService {
    private static final AccountId UNUSED = new AccountId("unused:sink");

    private final JavaPlugin plugin;
    private final ShopPricing pricing;
    private final ShopGui gui;
    private final ShopBagCatalog bags;
    private final CurrencyId currencyId;
    private final long debounceMs;
    private final int shiftQty;
    private final SellReturnStore returnStore;
    private final Map<UUID, java.util.List<ItemStack>> unpersistedReturns = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastClickMs = new ConcurrentHashMap<>();

    public ShopPurchaseService(
            JavaPlugin plugin, ShopPricing pricing, ShopGui gui, ShopBagCatalog bags) {
        this.plugin = plugin;
        this.pricing = pricing;
        this.gui = gui;
        this.bags = bags;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.debounceMs = Math.max(50L, plugin.getConfig().getLong("debounce-ms", 400L));
        this.shiftQty = Math.max(1, plugin.getConfig().getInt("shift-click-qty", 16));
        this.returnStore = new SellReturnStore(plugin.getDataFolder(), plugin.getLogger());
    }

    public void deliverPendingReturns(Player player) {
        if (player != null) {
            java.util.List<ItemStack> buffered = unpersistedReturns.remove(player.getUniqueId());
            if (buffered != null && !buffered.isEmpty()) {
                if (!returnStore.enqueueAll(player.getUniqueId(), buffered)) {
                    unpersistedReturns
                            .computeIfAbsent(
                                    player.getUniqueId(),
                                    k -> java.util.Collections.synchronizedList(new java.util.ArrayList<>()))
                            .addAll(buffered);
                }
            }
        }
        int count = returnStore.deliver(player);
        if (count > 0) {
            player.sendMessage(Component.text("保留されていた売却返却アイテム " + count + " 件を返却しました", NamedTextColor.YELLOW));
        }
    }

    private boolean restoreOrPersist(Player player, int slot, ItemStack stack) {
        if (player != null && player.isOnline()) {
            java.util.List<ItemStack> leftover =
                    InventoryFit.restoreToSlotWithLeftover(player.getInventory(), slot, stack);
            if (!leftover.isEmpty()) {
                boolean saved = returnStore.enqueueAll(player.getUniqueId(), leftover);
                if (saved) {
                    player.sendMessage(Component.text("インベントリ満杯分の返却品は次回ログイン時に自動返却されます", NamedTextColor.YELLOW));
                } else {
                    unpersistedReturns
                            .computeIfAbsent(
                                    player.getUniqueId(),
                                    k -> java.util.Collections.synchronizedList(new java.util.ArrayList<>()))
                            .addAll(leftover);
                    plugin.getLogger()
                            .severe(
                                    "server shop sell return persist failed (online leftover) uuid="
                                            + player.getUniqueId());
                }
                return saved;
            }
            return true;
        } else if (player != null) {
            boolean saved = returnStore.enqueue(player.getUniqueId(), stack);
            if (!saved) {
                unpersistedReturns
                        .computeIfAbsent(
                                player.getUniqueId(),
                                k -> java.util.Collections.synchronizedList(new java.util.ArrayList<>()))
                        .add(stack.clone());
                plugin.getLogger()
                        .severe(
                                "server shop sell return persist failed (offline) uuid="
                                        + player.getUniqueId());
            }
            return saved;
        }
        return false;
    }

    public int shiftQty() {
        return shiftQty;
    }

    public void tryBuy(Player player, ShopGui.Holder holder, Material material, int qty, ItemStack clicked) {
        if (!begin(player)) {
            return;
        }
        ShopPricing.Quote quoted = readClickedQuote(material, clicked);
        if (!pricing.matches(material, quoted.buyMinor(), quoted.sellMinor(), quoted.oracleVersion(), quoted.source())) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("価格が更新されました。もう一度選んでください", NamedTextColor.YELLOW));
            gui.refresh(player, holder);
            return;
        }
        if (quoted.buyMinor() < 1L) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("この品は購入できません", NamedTextColor.RED));
            return;
        }
        long total;
        try {
            total = Math.multiplyExact(quoted.buyMinor(), qty);
        } catch (ArithmeticException ex) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("数量が大きすぎます", NamedTextColor.RED));
            return;
        }
        ItemStack give = new ItemStack(material, qty);
        if (!InventoryFit.canFit(player.getInventory(), give)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("インベントリの空きが足りません", NamedTextColor.RED));
            return;
        }
        Optional<Active> eco = economy();
        if (eco.isEmpty()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("経済が ACTIVE ではありません", NamedTextColor.RED));
            return;
        }
        String idem =
                "server-shop-buy-"
                        + player.getUniqueId()
                        + "-"
                        + material.name()
                        + "-"
                        + qty
                        + "-"
                        + System.currentTimeMillis();
        eco.get()
                .currency
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                UNUSED,
                                Money.ofMinor(currencyId, total),
                                eco.get().ctx,
                                "server_shop_buy"))
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        afterBuy(
                                                                player,
                                                                holder,
                                                                material,
                                                                qty,
                                                                total,
                                                                give,
                                                                result,
                                                                error)));
    }

    public void trySell(Player player, ShopGui.Holder holder, Material material, int qty, ItemStack clicked) {
        if (!begin(player)) {
            return;
        }
        ShopPricing.Quote quoted = readClickedQuote(material, clicked);
        if (!pricing.matches(material, quoted.buyMinor(), quoted.sellMinor(), quoted.oracleVersion(), quoted.source())) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("価格が更新されました。もう一度選んでください", NamedTextColor.YELLOW));
            gui.refresh(player, holder);
            return;
        }
        if (!"oracle".equals(quoted.source())) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("この品は買い取れません（Oracle価格なし）", NamedTextColor.RED));
            return;
        }
        if (quoted.sellMinor() < 1L) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("この品は買い取れません", NamedTextColor.RED));
            return;
        }
        ItemStack template = new ItemStack(material);
        int have = InventoryFit.count(player.getInventory(), template);
        int take = Math.min(qty, have);
        if (take < 1) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("持っていません", NamedTextColor.RED));
            return;
        }
        long total;
        try {
            total = Math.multiplyExact(quoted.sellMinor(), take);
        } catch (ArithmeticException ex) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("数量が大きすぎます", NamedTextColor.RED));
            return;
        }
        int removed = InventoryFit.remove(player.getInventory(), template, take);
        if (removed < take) {
            if (removed > 0) {
                player.getInventory().addItem(new ItemStack(material, removed));
            }
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("売却に失敗しました", NamedTextColor.RED));
            return;
        }
        ItemStack restore = new ItemStack(material, take);
        postSell(player, holder, restore, -1, take, total, 0, 0L);
    }

    /** Command path: buy one material without a GUI quote snapshot. */
    public void buyByCommand(Player player, Material material, int qty) {
        if (!begin(player)) {
            return;
        }
        if (!isItem(material) || qty < 1) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("数量が不正です", NamedTextColor.RED));
            return;
        }
        ShopPricing.Quote quoted = pricing.quote(material);
        if (quoted.buyMinor() < 1L) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("この品は購入できません", NamedTextColor.RED));
            return;
        }
        long total;
        try {
            total = Math.multiplyExact(quoted.buyMinor(), qty);
        } catch (ArithmeticException ex) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("数量が大きすぎます", NamedTextColor.RED));
            return;
        }
        ItemStack give = new ItemStack(material, qty);
        if (!InventoryFit.canFit(player.getInventory(), give)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("インベントリの空きが足りません", NamedTextColor.RED));
            return;
        }
        Optional<Active> eco = economy();
        if (eco.isEmpty()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("経済が ACTIVE ではありません", NamedTextColor.RED));
            return;
        }
        String idem =
                "server-shop-buy-cmd-"
                        + player.getUniqueId()
                        + "-"
                        + material.name()
                        + "-"
                        + qty
                        + "-"
                        + System.currentTimeMillis();
        eco.get()
                .currency
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                UNUSED,
                                Money.ofMinor(currencyId, total),
                                eco.get().ctx,
                                "server_shop_buy"))
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        afterBuy(
                                                                player,
                                                                null,
                                                                material,
                                                                qty,
                                                                total,
                                                                give,
                                                                result,
                                                                error)));
    }

    /** Command path: sell plain material from the inventory at the Oracle sell price. */
    public void sellByCommand(Player player, Material material, int qty) {
        if (!begin(player)) {
            return;
        }
        if (!isItem(material) || qty < 1) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("数量が不正です", NamedTextColor.RED));
            return;
        }
        ShopPricing.Quote quoted = pricing.quote(material);
        if (!"oracle".equals(quoted.source())) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("この品は買い取れません（Oracle価格なし）", NamedTextColor.RED));
            return;
        }
        if (quoted.sellMinor() < 1L) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("この品は買い取れません", NamedTextColor.RED));
            return;
        }
        ItemStack template = new ItemStack(material);
        if (ownsGachaPrize(player, material)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopGachaRules.REFUSED_MESSAGE, NamedTextColor.RED));
            return;
        }
        int have = InventoryFit.count(player.getInventory(), template);
        int take = Math.min(qty, have);
        if (take < 1) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("持っていません", NamedTextColor.RED));
            return;
        }
        long total;
        try {
            total = Math.multiplyExact(quoted.sellMinor(), take);
        } catch (ArithmeticException ex) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("数量が大きすぎます", NamedTextColor.RED));
            return;
        }
        int removed = InventoryFit.remove(player.getInventory(), template, take);
        if (removed < take) {
            if (removed > 0) {
                player.getInventory().addItem(new ItemStack(material, removed));
            }
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("売却に失敗しました", NamedTextColor.RED));
            return;
        }
        postSell(player, null, new ItemStack(material, take), -1, take, total, 0, 0L);
    }

    public void tryBuyBag(Player player, ShopGui.Holder holder, String rarity, ItemStack clicked) {
        if (!begin(player)) {
            return;
        }
        if (!BagSoftDep.available()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("バックパック機能が有効ではありません", NamedTextColor.RED));
            return;
        }
        ShopBagCatalog.Listing listing = bags.listing(rarity);
        long buy = gui.readLong(clicked, gui.buyKey(), 0L);
        long sell = gui.readLong(clicked, gui.sellKey(), 0L);
        if (listing == null || !bags.matches(rarity, buy, sell)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("価格が更新されました。もう一度選んでください", NamedTextColor.YELLOW));
            gui.refresh(player, holder);
            return;
        }
        if (listing.buyMinor() < 1L) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("この品は購入できません", NamedTextColor.RED));
            return;
        }
        ItemStack space = new ItemStack(Material.BUNDLE, 1);
        if (!InventoryFit.canFit(player.getInventory(), space)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("インベントリの空きが足りません", NamedTextColor.RED));
            return;
        }
        Optional<Active> eco = economy();
        if (eco.isEmpty()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("経済が ACTIVE ではありません", NamedTextColor.RED));
            return;
        }
        String idem =
                "server-shop-buy-bag-"
                        + player.getUniqueId()
                        + "-"
                        + rarity
                        + "-"
                        + System.currentTimeMillis();
        long total = listing.buyMinor();
        eco.get()
                .currency
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                UNUSED,
                                Money.ofMinor(currencyId, total),
                                eco.get().ctx,
                                "server_shop_buy"))
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> afterBuyBag(player, holder, rarity, total, result, error)));
    }

    public void tryBuyPotion(Player player, ShopGui.Holder holder, String kindId, int qty, ItemStack clicked) {
        if (!begin(player)) {
            return;
        }
        if (holder.mode != ShopGui.Mode.BUY) {
            inFlight.remove(player.getUniqueId());
            if (!ShopPotionRules.allowsSell()) {
                player.sendMessage(Component.text(ShopTexts.cannotSell(), NamedTextColor.RED));
            }
            return;
        }
        if (!PotionSoftDep.available()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.cannotBuy(), NamedTextColor.RED));
            return;
        }
        if (kindId == null || qty < 1) {
            inFlight.remove(player.getUniqueId());
            return;
        }
        if (qty > 99) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.tooMany(), NamedTextColor.RED));
            return;
        }
        long current = ShopPotionRules.buyMinor(PotionSoftDep.priceCoins(kindId), pricing.scale());
        long stamped = gui.readLong(clicked, gui.buyKey(), 0L);
        if (!ShopPotionRules.priceMatches(stamped, current)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.priceChanged(), NamedTextColor.YELLOW));
            gui.refresh(player, holder);
            return;
        }
        ItemStack probe = PotionSoftDep.create(kindId, qty);
        if (probe == null) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.cannotBuy(), NamedTextColor.RED));
            return;
        }
        if (!InventoryFit.canFit(player.getInventory(), probe)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.inventoryFull(), NamedTextColor.RED));
            return;
        }
        Optional<Active> eco = economy();
        if (eco.isEmpty()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.economyDown(), NamedTextColor.RED));
            return;
        }
        long total;
        try {
            total = Math.multiplyExact(current, qty);
        } catch (ArithmeticException ex) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.tooMany(), NamedTextColor.RED));
            return;
        }
        String idem =
                "server-shop-buy-potion-"
                        + player.getUniqueId()
                        + "-"
                        + kindId
                        + "-"
                        + qty
                        + "-"
                        + System.currentTimeMillis();
        eco.get()
                .currency
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                UNUSED,
                                Money.ofMinor(currencyId, total),
                                eco.get().ctx,
                                "server_shop_buy"))
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> afterBuyPotion(player, holder, kindId, qty, total, result, error)));
    }

    public void trySellBagOfRarity(Player player, ShopGui.Holder holder, String rarity, ItemStack clicked) {
        ShopBagCatalog.Listing listing = bags.listing(rarity);
        long buy = gui.readLong(clicked, gui.buyKey(), 0L);
        long sell = gui.readLong(clicked, gui.sellKey(), 0L);
        if (listing == null || !bags.matches(rarity, buy, sell)) {
            player.sendMessage(Component.text("価格が更新されました。もう一度選んでください", NamedTextColor.YELLOW));
            gui.refresh(player, holder);
            return;
        }
        int slot = findEmptyBagSlot(player, rarity);
        if (slot < 0) {
            player.sendMessage(Component.text("空のそのバッグを持っていません", NamedTextColor.RED));
            return;
        }
        trySellPlayerSlot(player, holder, slot, 1);
    }

    public void trySellPlayerSlot(Player player, ShopGui.Holder holder, int slot, int qty) {
        if (!begin(player)) {
            return;
        }
        ItemStack current = player.getInventory().getItem(slot);
        if (current == null || current.getType().isAir() || qty < 1) {
            inFlight.remove(player.getUniqueId());
            return;
        }
        if (ShopGachaRules.isGachaPrize(current)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopGachaRules.REFUSED_MESSAGE, NamedTextColor.RED));
            return;
        }
        if (ShopPotionRules.refusesSell(PotionSoftDep.isFuguPotion(current))) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.cannotSell(), NamedTextColor.RED));
            return;
        }
        if (ShopEnchantments.isNonEmptyContainer(current)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("中身のあるコンテナは買い取れません。空にしてから売ってください", NamedTextColor.RED));
            return;
        }
        if (BagSoftDep.isFilledBag(current)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("中身入りバッグは買い取れません（空なら可）", NamedTextColor.RED));
            return;
        }
        if (BagSoftDep.isBag(current)) {
            sellEmptyBag(player, holder, slot, current);
            return;
        }
        int take = Math.min(qty, current.getAmount());
        ShopPricing.BuybackQuote quoted;
        try {
            quoted = pricing.quoteBuyback(current, take);
        } catch (ArithmeticException ex) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("金額が大きすぎます", NamedTextColor.RED));
            return;
        }
        if (!quoted.priced()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text(ShopTexts.noPrice(), NamedTextColor.RED));
            return;
        }
        if (quoted.totalSellMinor() < 1L) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("この品は買い取れません", NamedTextColor.RED));
            return;
        }
        ItemStack taken = InventoryFit.takeFromSlot(player.getInventory(), slot, take);
        if (taken == null || taken.getAmount() != take) {
            if (taken != null) {
                InventoryFit.restoreToSlot(player.getInventory(), slot, taken);
            }
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("売却に失敗しました", NamedTextColor.RED));
            return;
        }
        long bonusTotal;
        try {
            bonusTotal = Math.multiplyExact(quoted.enchantBonusPerItemMinor(), take);
        } catch (ArithmeticException ex) {
            InventoryFit.restoreToSlot(player.getInventory(), slot, taken);
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("金額が大きすぎます", NamedTextColor.RED));
            return;
        }
        postSell(
                player,
                holder,
                taken,
                slot,
                take,
                quoted.totalSellMinor(),
                quoted.enchantLevels(),
                bonusTotal);
    }

    private void sellEmptyBag(Player player, ShopGui.Holder holder, int slot, ItemStack current) {
        String rarity = BagSoftDep.rarityName(current);
        ShopBagCatalog.Listing listing = bags.listing(rarity);
        if (listing == null || listing.sellMinor() < 1L) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("このバッグは買い取れません", NamedTextColor.RED));
            return;
        }
        ShopPricing.BuybackQuote quoted;
        try {
            quoted = pricing.quoteBuyback(current, 1);
        } catch (ArithmeticException ex) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("金額が大きすぎます", NamedTextColor.RED));
            return;
        }
        long total = ShopBuyback.totalSellMinor(listing.sellMinor(), 1, quoted.enchantBonusPerItemMinor());
        if (total < 1L) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("このバッグは買い取れません", NamedTextColor.RED));
            return;
        }
        ItemStack taken = InventoryFit.takeFromSlot(player.getInventory(), slot, 1);
        if (taken == null || taken.getAmount() != 1) {
            if (taken != null) {
                InventoryFit.restoreToSlot(player.getInventory(), slot, taken);
            }
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("売却に失敗しました", NamedTextColor.RED));
            return;
        }
        postSell(
                player,
                holder,
                taken,
                slot,
                1,
                total,
                quoted.enchantLevels(),
                quoted.enchantBonusPerItemMinor());
    }

    private void postSell(
            Player player,
            ShopGui.Holder holder,
            ItemStack restore,
            int slot,
            int qty,
            long total,
            int enchantLevels,
            long enchantBonusTotal) {
        Optional<Active> eco = economy();
        if (eco.isEmpty()) {
            InventoryFit.restoreToSlot(player.getInventory(), slot, restore);
            inFlight.remove(player.getUniqueId());
            player.sendMessage(Component.text("経済が ACTIVE ではありません", NamedTextColor.RED));
            return;
        }
        String idem =
                "server-shop-sell-"
                        + player.getUniqueId()
                        + "-"
                        + restore.getType().name()
                        + "-"
                        + qty
                        + "-"
                        + System.currentTimeMillis();
        eco.get()
                .currency
                .postSourceRewardAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                UNUSED,
                                Money.ofMinor(currencyId, total),
                                eco.get().ctx,
                                "server_shop_sell"))
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        afterSell(
                                                                player,
                                                                holder,
                                                                restore,
                                                                slot,
                                                                qty,
                                                                total,
                                                                enchantLevels,
                                                                enchantBonusTotal,
                                                                result,
                                                                error)));
    }

    private void afterBuy(
            Player player,
            ShopGui.Holder holder,
            Material material,
            int qty,
            long total,
            ItemStack give,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            boolean chargeOk = error == null && result != null && result.errorCode() == FuguErrorCode.OK;
            boolean online = player.isOnline();
            Optional<ShopTradeLogDecision.Row> logged =
                    ShopTradeLogDecision.buy(chargeOk, online, material.getKey().toString(), qty, total);
            if (!chargeOk) {
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                if (online) {
                    if (code == FuguErrorCode.VALIDATION_FAILED) {
                        player.sendMessage(Component.text("残高が足りません", NamedTextColor.RED));
                    } else {
                        player.sendMessage(Component.text("購入できません: " + code.name(), NamedTextColor.RED));
                    }
                }
                return;
            }
            if (!online) {
                plugin.getLogger().warning("server shop buy committed but player offline — refund uuid=" + player.getUniqueId());
                Optional<Active> eco = economy();
                eco.ifPresent(
                        active ->
                                active.currency.postSourceRewardAsync(
                                        new CurrencyService.PostingRequest(
                                                new IdempotencyKey("server-shop-buy-refund-" + System.nanoTime()),
                                                new PlayerId(player.getUniqueId().toString()),
                                                UNUSED,
                                                Money.ofMinor(currencyId, total),
                                                active.ctx,
                                                "server_shop_buy_refund")));
                return;
            }
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(give);
            if (!leftover.isEmpty()) {
                leftover.values().forEach(stack -> player.getWorld().dropItemNaturally(player.getLocation(), stack));
                player.sendMessage(Component.text("空きが足りず一部を足元に落としました", NamedTextColor.YELLOW));
            }
            player.sendMessage(
                    Component.text(
                            "購入: ",
                            NamedTextColor.GREEN)
                            .append(Component.translatable(material.translationKey()))
                            .append(Component.text(" ×" + qty + "  −" + pricing.formatMinor(total) + " ふぐコイン")));
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.2f);
            gui.refresh(player, holder);
            logged.ifPresent(row -> ItemTradeLogHook.record(plugin, row));
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void afterBuyBag(
            Player player,
            ShopGui.Holder holder,
            String rarity,
            long total,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            if (error != null || result == null || result.errorCode() != FuguErrorCode.OK) {
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                if (player.isOnline()) {
                    if (code == FuguErrorCode.VALIDATION_FAILED) {
                        player.sendMessage(Component.text("残高が足りません", NamedTextColor.RED));
                    } else {
                        player.sendMessage(Component.text("購入できません: " + code.name(), NamedTextColor.RED));
                    }
                }
                return;
            }
            if (!player.isOnline()) {
                plugin.getLogger()
                        .warning("server shop bag buy committed but player offline — refund uuid=" + player.getUniqueId());
                refund(player.getUniqueId(), total);
                return;
            }
            if (!InventoryFit.canFit(player.getInventory(), new ItemStack(Material.BUNDLE, 1))) {
                refund(player.getUniqueId(), total);
                player.sendMessage(Component.text("空きがなくなったので返金しました", NamedTextColor.YELLOW));
                return;
            }
            ItemStack give = BagSoftDep.createEmptyBag(rarity);
            if (give == null) {
                refund(player.getUniqueId(), total);
                player.sendMessage(Component.text("バッグを作れなかったので返金しました", NamedTextColor.RED));
                return;
            }
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(give);
            if (!leftover.isEmpty()) {
                leftover.values().forEach(stack -> player.getWorld().dropItemNaturally(player.getLocation(), stack));
                player.sendMessage(Component.text("空きが足りず足元に落としました", NamedTextColor.YELLOW));
            }
            player.sendMessage(
                    Component.text("購入: ", NamedTextColor.GREEN)
                            .append(BagSoftDep.displayName(rarity))
                            .append(Component.text(" ×1  −" + pricing.formatMinor(total) + " ふぐコイン")));
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.2f);
            gui.refresh(player, holder);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void afterBuyPotion(
            Player player,
            ShopGui.Holder holder,
            String kindId,
            int qty,
            long total,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            if (error != null || result == null || result.errorCode() != FuguErrorCode.OK) {
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                if (player.isOnline()) {
                    if (code == FuguErrorCode.VALIDATION_FAILED) {
                        player.sendMessage(Component.text(ShopTexts.noFunds(), NamedTextColor.RED));
                    } else {
                        player.sendMessage(Component.text(ShopTexts.cannotBuyCode(code.name()), NamedTextColor.RED));
                    }
                }
                return;
            }
            if (!player.isOnline()) {
                plugin.getLogger()
                        .warning(
                                "server shop potion buy committed but player offline — refund uuid="
                                        + player.getUniqueId());
                refund(player.getUniqueId(), total);
                return;
            }
            ItemStack give = PotionSoftDep.create(kindId, qty);
            if (give == null) {
                refund(player.getUniqueId(), total);
                player.sendMessage(Component.text(ShopTexts.cannotBuy(), NamedTextColor.RED));
                return;
            }
            if (!InventoryFit.canFit(player.getInventory(), give)) {
                refund(player.getUniqueId(), total);
                player.sendMessage(Component.text(ShopTexts.refundedFull(), NamedTextColor.YELLOW));
                return;
            }
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(give);
            if (!leftover.isEmpty()) {
                leftover.values().forEach(stack -> player.getWorld().dropItemNaturally(player.getLocation(), stack));
                player.sendMessage(Component.text(ShopTexts.dropped(), NamedTextColor.YELLOW));
            }
            player.sendMessage(
                    Component.text(ShopTexts.boughtPrefix(), NamedTextColor.GREEN)
                            .append(itemName(give))
                            .append(Component.text(ShopTexts.boughtSuffix(qty, pricing.formatMinor(total)))));
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.2f);
            gui.refresh(player, holder);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void afterSell(
            Player player,
            ShopGui.Holder holder,
            ItemStack restore,
            int slot,
            int qty,
            long total,
            int enchantLevels,
            long enchantBonusTotal,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            boolean rewardOk = error == null && result != null && result.errorCode() == FuguErrorCode.OK;
            Optional<ShopTradeLogDecision.Row> logged =
                    ShopTradeLogDecision.sell(rewardOk, restore.getType().getKey().toString(), qty, total);
            if (!rewardOk) {
                boolean saved = restoreOrPersist(player, slot, restore);
                if (player.isOnline()) {
                    if (saved) {
                        player.sendMessage(Component.text("売却に失敗したので返却しました", NamedTextColor.RED));
                    } else {
                        player.sendMessage(
                                Component.text(
                                        "売却に失敗し、一部アイテムの保管にも失敗しました。管理者に連絡してください",
                                        NamedTextColor.RED));
                    }
                } else if (saved) {
                    plugin.getLogger()
                            .info(
                                    "server shop sell failed while player offline; persisted return uuid="
                                            + player.getUniqueId()
                                            + " qty="
                                            + qty);
                }
                return;
            }
            if (BagSoftDep.isBag(restore)) {
                BagSoftDep.retireIfEmpty(restore);
                logged = Optional.empty();
            }
            if (player.isOnline()) {
                Component line =
                        Component.text("売却: ", NamedTextColor.RED)
                                .append(itemName(restore))
                                .append(
                                        Component.text(
                                                " ×" + qty + "  +" + pricing.formatMinor(total) + " ふぐコイン"));
                if (enchantLevels > 0) {
                    line =
                            line.append(
                                    Component.text(
                                            "（エンチャント +"
                                                    + pricing.formatMinor(enchantBonusTotal)
                                                    + "）",
                                            NamedTextColor.GOLD));
                }
                player.sendMessage(line);
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_YES, 0.7f, 1.1f);
                gui.refresh(player, holder);
            }
            logged.ifPresent(row -> ItemTradeLogHook.record(plugin, row));
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private static Component itemName(ItemStack stack) {
        if (stack != null && stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                return meta.displayName();
            }
        }
        return Component.translatable(stack.getType().translationKey());
    }

    private int findEmptyBagSlot(Player player, String rarity) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack stack = contents[i];
            if (BagSoftDep.isEmptyBag(stack)
                    && rarity != null
                    && rarity.equalsIgnoreCase(BagSoftDep.rarityName(stack))) {
                return i;
            }
        }
        return -1;
    }

    private void refund(UUID playerId, long total) {
        Optional<Active> eco = economy();
        eco.ifPresent(
                active ->
                        active.currency.postSourceRewardAsync(
                                new CurrencyService.PostingRequest(
                                        new IdempotencyKey("server-shop-buy-refund-" + System.nanoTime()),
                                        new PlayerId(playerId.toString()),
                                        UNUSED,
                                        Money.ofMinor(currencyId, total),
                                        active.ctx,
                                        "server_shop_buy_refund")));
    }

    private static boolean isItem(Material material) {
        if (material == null || material == Material.AIR) {
            return false;
        }
        try {
            new ItemStack(material);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** B-133: true when the player carries a tagged (or legacy) gacha prize of this material. */
    private static boolean ownsGachaPrize(Player player, Material material) {
        if (player == null || material == null) {
            return false;
        }
        for (ItemStack slot : player.getInventory().getStorageContents()) {
            if (slot != null
                    && slot.getType() == material
                    && ShopGachaRules.isGachaPrize(slot)) {
                return true;
            }
        }
        return false;
    }

    private boolean begin(Player player) {
        long now = System.currentTimeMillis();
        Long prev = lastClickMs.put(player.getUniqueId(), now);
        if (prev != null && now - prev < debounceMs) {
            return false;
        }
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage(Component.text("処理中です…", NamedTextColor.GRAY));
            return false;
        }
        return true;
    }

    private ShopPricing.Quote readClickedQuote(Material material, ItemStack clicked) {
        long buy = gui.readLong(clicked, gui.buyKey(), 0L);
        long sell = gui.readLong(clicked, gui.sellKey(), 0L);
        long ver = gui.readLong(clicked, gui.versionKey(), 0L);
        String src = gui.readSource(clicked);
        return new ShopPricing.Quote(material, material.getKey().toString(), 0L, buy, sell, ver, src);
    }

    private Optional<Active> economy() {
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Active(currencyRsp.getProvider(), status.adoptedContext().get()));
    }

    private record Active(CurrencyService currency, ControlContext ctx) {}
}
