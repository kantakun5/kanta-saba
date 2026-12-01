package dev.fugu.villager;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Daily delivery: reserve items, pay coins, grant tier-scaled reputation and item rewards. */
public final class TraderDeliveryService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:source");

    private final FuguVillagerBridgePlugin plugin;
    private final TraderCatalog catalog;
    private final CurrencyId currencyId;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public TraderDeliveryService(FuguVillagerBridgePlugin plugin, TraderCatalog catalog) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
    }

    public void deliver(Player player, UUID villagerId) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("納品処理中です…");
            return;
        }
        boolean async = false;
        try {
            Entity entity = Bukkit.getEntity(villagerId);
            if (!(entity instanceof Villager villager) || !villager.isValid()) {
                player.sendMessage("トレーダーが見つかりません");
                return;
            }
            TraderDefinition def = catalog.definition(villager).orElse(null);
            if (def == null) {
                player.sendMessage("トレーダーが見つかりません");
                return;
            }
            TraderCatalog.DeliveryOffer offer = catalog.deliveryFor(player, def).orElse(null);
            if (offer == null) {
                player.sendMessage("本日の納品はありません");
                return;
            }
            if (offer.completed()) {
                player.sendMessage("本日分は納品済みです");
                plugin.tradeGui().refresh(player, villager);
                return;
            }
            List<ItemStack> required =
                    offer.delivery().require().stream().map(TraderRequirement::stack).toList();
            if (!VillagerBarter.hasItems(player.getInventory(), required)) {
                player.sendMessage("納品するアイテムが足りません: " + requirementsText(offer));
                return;
            }
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                player.sendMessage("FuguCore が利用できません");
                return;
            }
            ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            ControlContext ctx = status.adoptedContext().get();
            CurrencyService currency = currencyRsp.getProvider();

            var removedOpt = VillagerBarter.tryRemoveAndCapture(player.getInventory(), required);
            if (removedOpt.isEmpty()) {
                player.sendMessage("納品するアイテムが足りません: " + requirementsText(offer));
                return;
            }
            List<ItemStack> removedStacks = removedOpt.get();
            String idem =
                    "trader-delivery-"
                            + offer.periodId()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + def.id();
            async = true;
            try {
                currency
                        .postSourceRewardAsync(
                                new CurrencyService.PostingRequest(
                                        new IdempotencyKey(idem),
                                        new PlayerId(player.getUniqueId().toString()),
                                        UNUSED_SINK,
                                        Money.ofMinor(currencyId, offer.reward().coinsMinor()),
                                        ctx,
                                        "trader_delivery"))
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
                                                                        offer,
                                                                        removedStacks,
                                                                        idem,
                                                                        ctx,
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
                                                                "trader delivery return enqueue failed player="
                                                                        + player.getUniqueId());
                                            }
                                        }
                                        plugin.getLogger()
                                                .log(
                                                        Level.WARNING,
                                                        "trader delivery callback failed player="
                                                                + player.getUniqueId(),
                                                        ex);
                                    }
                                });
            } catch (RuntimeException ex) {
                async = false;
                returnItems(player, villager, removedStacks);
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "trader delivery post failed player=" + player.getUniqueId(),
                                ex);
                player.sendMessage("納品の報酬処理に失敗しました");
            }
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void afterPay(
            Player player,
            Villager villager,
            TraderDefinition def,
            TraderCatalog.DeliveryOffer offer,
            List<ItemStack> required,
            String idem,
            ControlContext ctx,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            boolean paid =
                    error == null
                            && result != null
                            && result.errorCode() == FuguErrorCode.OK;
            if (!paid) {
                returnItems(player, villager, required);
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                player.sendMessage("納品の報酬を受け取れませんでした: " + code.name());
                return;
            }
            boolean completed =
                    catalog.completeDelivery(
                            player,
                            def.id(),
                            offer.periodId(),
                            offer.delivery().key());
            if (!completed) {
                // The same delivery was already completed. The coin posting is idempotent, so
                // return the reserved items and do not grant reputation/items again.
                returnItems(player, villager, required);
                player.sendMessage("本日分は納品済みです");
                return;
            }
            if (offer.reward().rep() > 0) {
                catalog.addReputation(player, def.id(), offer.reward().rep());
            }
            if (offer.reward().item() != null) {
                grantItem(player, offer.reward().item(), idem, ctx);
            }
            var daily = plugin.dailyProgress();
            if (daily != null) {
                daily.onObjective(
                        new PlayerId(player.getUniqueId().toString()), "deliver_items", 1);
            }
            player.sendMessage(
                    "納品完了: "
                            + def.displayName()
                            + " / +"
                            + plugin.purchaseService()
                                    .pricing()
                                    .formatMajor(offer.reward().coinsMinor())
                            + " ふぐコイン / なじみ度 +"
                            + offer.reward().rep());
            plugin.tradeGui().refresh(player, villager);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void grantItem(Player player, TraderItem item, String idem, ControlContext ctx) {
        ItemStack stack = item.createStack();
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
        if (leftover.isEmpty()) {
            player.sendMessage("アイテム報酬: " + stack.getType().name() + " ×" + stack.getAmount());
            return;
        }
        List<ItemStack> overflowList = List.copyOf(leftover.values());
        ItemStack overflow = overflowList.get(0);
        OperationService operations = Bukkit.getServicesManager().load(OperationService.class);
        if (operations != null) {
            try {
                String encoded = Base64.getEncoder().encodeToString(overflow.serializeAsBytes());
                String payload =
                        "{\"id\":\"fugu:trader_delivery\",\"count\":1,\"item_b64\":\""
                                + encoded
                                + "\"}";
                OperationService.OperationResult granted =
                        operations.executeReward(
                                new OperationService.RewardOperationRequest(
                                        new IdempotencyKey(idem + "-item"),
                                        new PlayerId(player.getUniqueId().toString()),
                                        Money.ofMinor(currencyId, 0),
                                        "item",
                                        payload,
                                        ctx));
                if (granted.errorCode() == FuguErrorCode.OK) {
                    player.sendMessage("インベントリが満杯のため郵便に送りました: /fugu claim");
                    return;
                }
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(Level.WARNING, "delivery item grant failed player=" + player.getUniqueId(), ex);
            }
        }
        VillagerReturnStore store = plugin.returnStore();
        if (store != null && store.enqueueAll(player.getUniqueId(), overflowList)) {
            player.sendMessage("インベントリが満杯のため返却箱に保管しました（空きを作って再ログインすると自動で受け取れます）");
            return;
        }
        plugin.getLogger().severe("delivery reward fallback failed player=" + player.getUniqueId());
        for (ItemStack itemLeft : overflowList) {
            drop(player, itemLeft);
        }
    }

    private static String requirementsText(TraderCatalog.DeliveryOffer offer) {
        StringBuilder sb = new StringBuilder();
        for (TraderRequirement req : offer.delivery().require()) {
            if (sb.length() > 0) {
                sb.append(" + ");
            }
            sb.append(req.material().name()).append("×").append(req.amount());
        }
        return sb.toString();
    }

    private void returnItems(Player player, Villager villager, List<ItemStack> required) {
        VillagerReturnStore store = plugin.returnStore();
        if (store != null) {
            if (!store.returnOrStore(player, required)) {
                plugin.getLogger()
                        .severe("trader delivery returnOrStore persist failed player=" + player.getUniqueId());
            }
            return;
        }
        for (ItemStack stack : required) {
            if (player.isOnline()) {
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
                leftover.values().forEach(left -> drop(player, left));
            } else if (villager != null && villager.getWorld() != null) {
                villager.getWorld().dropItemNaturally(villager.getLocation(), stack.clone());
            }
        }
    }

    private static void drop(Player player, ItemStack stack) {
        if (player.isOnline()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack.clone());
        }
    }
}
