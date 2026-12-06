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
import org.bukkit.plugin.RegisteredServiceProvider;

/** Sells plain buyback items to a fixed trader for coins and tiny reputation. */
public final class TraderSellService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:source");

    private final FuguVillagerBridgePlugin plugin;
    private final TraderCatalog catalog;
    private final BuybackPolicy buybackPolicy;
    private final CurrencyId currencyId;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public TraderSellService(
            FuguVillagerBridgePlugin plugin, TraderCatalog catalog, BuybackPolicy buybackPolicy) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.buybackPolicy = buybackPolicy;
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
            // B-132: the black market's buyback-all still goes through the shared policy.
            // The seven theme traders keep their explicit lists (no policy) by design.
            if (def.buybackAll() && !buybackPolicy.allows(entry.material().name())) {
                plugin.getLogger()
                        .info(
                                "buyback refused material="
                                        + entry.material().name()
                                        + " path=blackmarket");
                player.sendMessage("このアイテムは買取対象外です");
                plugin.tradeGui().refresh(player, villager);
                return;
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
            int removed = removePlain(player.getInventory(), entry.material(), amount);
            if (removed <= 0) {
                player.sendMessage("買取できるアイテムを持っていません");
                return;
            }
            long total;
            try {
                total = Math.multiplyExact(live.unitMinor(), (long) removed);
            } catch (ArithmeticException ex) {
                returnPlain(player, entry.material(), removed);
                player.sendMessage("売却額が大きすぎます");
                return;
            }
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                returnPlain(player, entry.material(), removed);
                player.sendMessage("FuguCore が利用できません");
                return;
            }
            ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                returnPlain(player, entry.material(), removed);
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
                                (result, error) ->
                                        Bukkit.getScheduler()
                                                .runTask(
                                                        plugin,
                                                        () ->
                                                                afterPay(
                                                                        player,
                                                                        villager,
                                                                        def,
                                                                        entry,
                                                                        removed,
                                                                        total,
                                                                        period,
                                                                        dropAt,
                                                                        result,
                                                                        error)));
            } catch (RuntimeException ex) {
                async = false;
                returnPlain(player, entry.material(), removed, dropAt);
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
                returnPlain(player, entry.material(), quantity, dropAt);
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
        int left = Math.max(0, amount);
        int removed = 0;
        ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack slot = contents[i];
            if (!isPlain(slot, material)) {
                continue;
            }
            int take = Math.min(left, slot.getAmount());
            slot.setAmount(slot.getAmount() - take);
            if (slot.getAmount() <= 0) {
                contents[i] = null;
            }
            left -= take;
            removed += take;
        }
        inv.setStorageContents(contents);
        return removed;
    }

    private void returnPlain(Player player, Material material, int amount) {
        returnPlain(player, material, amount, player.getLocation());
    }

    private void returnPlain(Player player, Material material, int amount, Location dropAt) {
        if (amount <= 0) {
            return;
        }
        ItemStack stack = new ItemStack(material, amount);
        if (player.isOnline()) {
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
            leftover.values()
                    .forEach(
                            left -> {
                                if (dropAt.getWorld() != null) {
                                    dropAt.getWorld().dropItemNaturally(dropAt, left);
                                }
                            });
            return;
        }
        if (dropAt.getWorld() != null) {
            dropAt.getWorld().dropItemNaturally(dropAt, stack);
        }
    }
}
