package dev.fugu.villager;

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
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BannerMeta;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Sells plain buyback items to a fixed trader for coins and tiny reputation. */
public final class TraderSellService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:source");
    /** B-133: canonical gacha prize tag (BYTE 1). */
    private static final NamespacedKey GACHA_PRIZE_KEY = NamespacedKey.fromString("fugu:gacha_prize");

    private final FuguVillagerBridgePlugin plugin;
    private final TraderCatalog catalog;
    private final CurrencyId currencyId;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public TraderSellService(FuguVillagerBridgePlugin plugin, TraderCatalog catalog) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
    }

    public void sell(Player player, VillagerTradeGui.SellMeta offer, int requestedAmount) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("売却処理中です…");
            return;
        }
        boolean async = false;
        try {
            Entity entity = Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                player.sendMessage("トレーダーが見つかりません");
                return;
            }
            TraderDefinition def = catalog.definition(villager).orElse(null);
            if (def == null) {
                player.sendMessage("トレーダーが見つかりません");
                return;
            }
            TraderBuyback entry;
            if (def.buybackAll()) {
                entry = new TraderBuyback(offer.material());
            } else {
                entry = def.findBuyback(offer.material());
                if (entry == null) {
                    player.sendMessage("このアイテムは買取対象外です");
                    return;
                }
            }
            TraderCatalog.SellQuote live = catalog.sellQuote(player, def, entry).orElse(null);
            if (live == null || live.unitMinor() <= 0L) {
                player.sendMessage("このアイテムは買取できません");
                plugin.tradeGui().refresh(player, villager);
                return;
            }
            if (!catalog.matchesSell(
                    live, offer.unitMinor(), offer.oracleVersion(), offer.source())) {
                player.sendMessage("買取価格が更新されました");
                plugin.tradeGui().refresh(player, villager);
                return;
            }
            int owned = countPlain(player.getInventory(), entry.material());
            int amount = Math.min(Math.max(1, requestedAmount), owned);
            if (amount <= 0) {
                player.sendMessage("買取できるアイテムを持っていません");
                plugin.tradeGui().refresh(player, villager);
                return;
            }
            java.util.List<ItemStack> removedStacks =
                    removePlainStacks(player.getInventory(), entry.material(), amount);
            int removed = 0;
            for (ItemStack s : removedStacks) {
                removed += s.getAmount();
            }
            if (removed <= 0) {
                player.sendMessage("買取できるアイテムを持っていません");
                return;
            }
            long total;
            try {
                total = Math.multiplyExact(live.unitMinor(), (long) removed);
            } catch (ArithmeticException ex) {
                returnStacks(player, removedStacks, player.getLocation());
                player.sendMessage("売却額が大きすぎます");
                return;
            }
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                returnStacks(player, removedStacks, player.getLocation());
                player.sendMessage("FuguCore が利用できません");
                return;
            }
            ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                returnStacks(player, removedStacks, player.getLocation());
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            ControlContext ctx = status.adoptedContext().get();
            CurrencyService currency = currencyRsp.getProvider();
            String period = TraderRestockService.dayKey(Instant.now());
            String idem =
                    "trader-sell-"
                            + period
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + def.id()
                            + "-"
                            + UUID.randomUUID();
            Location dropAt = player.getLocation().clone();
            int removedCount = removed;
            async = true;
            try {
                currency
                        .postSourceRewardAsync(
                                new CurrencyService.PostingRequest(
                                        new IdempotencyKey(idem),
                                        new PlayerId(player.getUniqueId().toString()),
                                        UNUSED_SINK,
                                        Money.ofMinor(currencyId, total),
                                        ctx,
                                        "trader_sell"))
                        .whenComplete(
                                (result, error) -> {
                                    try {
                                        Bukkit.getScheduler()
                                                .runTask(
                                                        plugin,
                                                        () ->
                                                                afterPay(
                                                                        player,
                                                                        villager,
                                                                        def,
                                                                        entry,
                                                                        removedStacks,
                                                                        removedCount,
                                                                        total,
                                                                        period,
                                                                        dropAt,
                                                                        result,
                                                                        error));
                                    } catch (RuntimeException ex) {
                                        inFlight.remove(player.getUniqueId());
                                        boolean paid =
                                                error == null
                                                        && result != null
                                                        && result.errorCode() == FuguErrorCode.OK;
                                        if (!paid && plugin.returnStore() != null) {
                                            if (!plugin.returnStore()
                                                    .enqueueAll(player.getUniqueId(), removedStacks)) {
                                                plugin.getLogger()
                                                        .severe(
                                                                "trader sell return enqueue failed player="
                                                                        + player.getUniqueId());
                                            }
                                        }
                                        plugin.getLogger()
                                                .log(
                                                        Level.WARNING,
                                                        "trader sell callback failed player="
                                                                + player.getUniqueId(),
                                                        ex);
                                    }
                                });
            } catch (RuntimeException ex) {
                async = false;
                returnStacks(player, removedStacks, dropAt);
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "trader sell post failed player=" + player.getUniqueId(),
                                ex);
                player.sendMessage("売却に失敗しました");
            }
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void afterPay(
            Player player,
            AbstractVillager villager,
            TraderDefinition def,
            TraderBuyback entry,
            java.util.List<ItemStack> removedStacks,
            int quantity,
            long totalMinor,
            String period,
            Location dropAt,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            boolean paid =
                    error == null && result != null && result.errorCode() == FuguErrorCode.OK;
            if (!paid) {
                returnStacks(player, removedStacks, dropAt);
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                player.sendMessage("売却のコインを受け取れませんでした: " + code.name());
                return;
            }
            VillagerTradeLogDecision.afterSale(
                            entry.material().getKey().toString(), quantity, totalMinor)
                    .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
            int cap = catalog.progression().sellRepDailyCap();
            int repBefore = catalog.saleRepCount(player, def.id(), period);
            boolean gained = catalog.tryRecordSaleRep(player, def.id(), period, cap);
            int repPoints = 0;
            if (gained) {
                repPoints = catalog.progression().sellRepPerSale();
                if (repPoints > 0) {
                    catalog.addReputation(player, def.id(), repPoints);
                }
            }
            String repText =
                    repPoints > 0
                            ? " / なじみ度 +"
                                    + repPoints
                                    + "（本日 "
                                    + Math.min(cap, repBefore + 1)
                                    + "/"
                                    + cap
                                    + "）"
                            : " / 本日の売却評価は上限（"
                                    + repBefore
                                    + "/"
                                    + cap
                                    + "）";
            player.sendMessage(
                    "売却: "
                            + entry.material().name()
                            + " ×"
                            + quantity
                            + " / +"
                            + plugin.purchaseService().pricing().formatMajor(totalMinor)
                            + " ふぐコイン"
                            + repText);
            plugin.tradeGui().refresh(player, villager);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "trader sell completion failed player=" + player.getUniqueId(),
                            ex);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    static boolean isPlain(ItemStack stack, Material material) {
        if (stack == null || stack.getType() != material || stack.getAmount() <= 0) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return true;
        }
        // B-133: gacha prizes (tagged or legacy) are never plain sellable items.
        if (GACHA_PRIZE_KEY != null) {
            Byte tag =
                    meta.getPersistentDataContainer().get(GACHA_PRIZE_KEY, PersistentDataType.BYTE);
            if (tag != null && tag == (byte) 1) {
                return false;
            }
        }
        if (meta.hasDisplayName()
                || meta.hasLore()
                || !meta.getEnchants().isEmpty()
                || meta instanceof PotionMeta
                || meta instanceof BlockStateMeta
                || meta instanceof BannerMeta
                || meta instanceof FireworkMeta
                || meta instanceof MapMeta
                || meta instanceof BookMeta) {
            return false;
        }
        return true;
    }

    static int countPlain(PlayerInventory inv, Material material) {
        int count = 0;
        for (ItemStack slot : inv.getStorageContents()) {
            if (isPlain(slot, material)) {
                count += slot.getAmount();
            }
        }
        return count;
    }

    static int removePlain(PlayerInventory inv, Material material, int amount) {
        int removed = 0;
        for (ItemStack stack : removePlainStacks(inv, material, amount)) {
            removed += stack.getAmount();
        }
        return removed;
    }

    /**
     * Removes up to {@code amount} plain items of {@code material} while preserving exact cloned
     * stacks (durability/meta/stack sizes) for lossless rollback (BUG-090).
     */
    static java.util.List<ItemStack> removePlainStacks(
            PlayerInventory inv, Material material, int amount) {
        int left = Math.max(0, amount);
        java.util.List<ItemStack> removed = new java.util.ArrayList<>();
        ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack slot = contents[i];
            if (!isPlain(slot, material)) {
                continue;
            }
            int take = Math.min(left, slot.getAmount());
            ItemStack taken = slot.clone();
            taken.setAmount(take);
            removed.add(taken);
            slot.setAmount(slot.getAmount() - take);
            if (slot.getAmount() <= 0) {
                contents[i] = null;
            }
            left -= take;
        }
        inv.setStorageContents(contents);
        return java.util.List.copyOf(removed);
    }

    private void returnStacks(
            Player player, java.util.List<ItemStack> stacks, Location dropAt) {
        if (stacks == null || stacks.isEmpty()) {
            return;
        }
        VillagerReturnStore store = plugin.returnStore();
        if (store != null) {
            if (!store.returnOrStore(player, stacks)) {
                plugin.getLogger()
                        .severe("trader sell returnOrStore persist failed player=" + player.getUniqueId());
            }
            return;
        }
        for (ItemStack stack : stacks) {
            if (stack == null || stack.getAmount() <= 0) {
                continue;
            }
            if (player.isOnline()) {
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
                leftover.values()
                        .forEach(
                                left -> {
                                    if (dropAt != null && dropAt.getWorld() != null) {
                                        dropAt.getWorld().dropItemNaturally(dropAt, left);
                                    }
                                });
            } else if (dropAt != null && dropAt.getWorld() != null) {
                dropAt.getWorld().dropItemNaturally(dropAt, stack.clone());
            }
        }
    }
}
