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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Daily delivery: reserve plain items, pay coins, grant tier-scaled reputation and item rewards.
 * Entity-independent so remote /shop trades work identically to world NPC clicks.
 */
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

    public record CompanionDeliveryResult(boolean ok, String message, int repGain) {}

    public void deliver(Player player, TraderGuiHolder holder, String traderId) {
        deliverInternal(player, holder, traderId, null);
    }

    public void deliverCompanion(
            Player player, String traderId, Consumer<CompanionDeliveryResult> onDone) {
        deliverInternal(player, null, traderId, onDone);
    }

    private void deliverInternal(
            Player player,
            TraderGuiHolder holder,
            String traderId,
            Consumer<CompanionDeliveryResult> onDone) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            String msg = "納品処理中です…";
            if (holder != null) player.sendMessage(msg);
            finishDelivery(onDone, false, msg, 0);
            return;
        }
        boolean async = false;
        try {
            TraderDefinition def = catalog.get(traderId).orElse(null);
            if (def == null) {
                String msg = "トレーダーが見つかりません";
                if (holder != null) player.sendMessage(msg);
                finishDelivery(onDone, false, msg, 0);
                return;
            }
            TraderCatalog.DeliveryOffer offer = catalog.deliveryFor(player, def).orElse(null);
            if (offer == null) {
                String msg = "本日の納品はありません";
                if (holder != null) player.sendMessage(msg);
                finishDelivery(onDone, false, msg, 0);
                return;
            }
            if (offer.completed()) {
                String msg = "本日分は納品済みです";
                if (holder != null) {
                    player.sendMessage(msg);
                    plugin.tradeGui().refresh(player, holder);
                }
                finishDelivery(onDone, false, msg, 0);
                return;
            }
            List<ItemStack> required =
                    offer.delivery().require().stream().map(TraderRequirement::stack).toList();
            if (!VillagerBarter.hasItems(player.getInventory(), required)) {
                String msg = "納品するアイテムが足りません（プレーン品のみ）: " + requirementsText(offer);
                if (holder != null) player.sendMessage(msg);
                finishDelivery(onDone, false, msg, 0);
                return;
            }
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null || !catalog.hasStateService()) {
                String msg = "FuguCore が利用できません";
                if (holder != null) player.sendMessage(msg);
                finishDelivery(onDone, false, msg, 0);
                return;
            }
            ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                String msg = "経済が ACTIVE ではありません";
                if (holder != null) player.sendMessage(msg);
                finishDelivery(onDone, false, msg, 0);
                return;
            }
            ControlContext ctx = status.adoptedContext().get();
            CurrencyService currency = currencyRsp.getProvider();

            List<ItemStack> consumed = VillagerBarter.removeItems(player.getInventory(), required);
            if (consumed.isEmpty()) {
                String msg = "納品するアイテムが足りません（プレーン品のみ）: " + requirementsText(offer);
                if (holder != null) player.sendMessage(msg);
                finishDelivery(onDone, false, msg, 0);
                return;
            }
            Location dropAt = player.getLocation().clone();
            String idem =
                    claimDeliveryIdempotencyKey(
                            catalog.hasStateService(),
                            () ->
                                    catalog.completeDelivery(
                                            player,
                                            def.id(),
                                            offer.periodId(),
                                            offer.delivery().key()),
                            () ->
                                    buildDeliveryIdempotencyKey(
                                            offer.periodId(),
                                            player.getUniqueId(),
                                            def.id(),
                                            newDeliveryNonce()));
            if (idem == null) {
                returnItems(player, dropAt, consumed);
                String msg = "本日分は納品済みです";
                if (holder != null) {
                    player.sendMessage(msg);
                    plugin.tradeGui().refresh(player, holder);
                }
                finishDelivery(onDone, false, msg, 0);
                return;
            }
            try {
                async = true;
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
                                (result, error) ->
                                        Bukkit.getScheduler()
                                                .runTask(
                                                        plugin,
                                                        () ->
                                                                afterPay(
                                                                        player,
                                                                        holder,
                                                                        def,
                                                                        offer,
                                                                        consumed,
                                                                        dropAt,
                                                                        idem,
                                                                        ctx,
                                                                        result,
                                                                        error,
                                                                        onDone)));
            } catch (RuntimeException ex) {
                async = false;
                returnItems(player, dropAt, consumed);
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "delivery reward post failed player=" + player.getUniqueId(),
                                ex);
                String msg = "納品の報酬処理に失敗しました";
                if (holder != null) player.sendMessage(msg);
                finishDelivery(onDone, false, msg, 0);
            }
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void afterPay(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            TraderCatalog.DeliveryOffer offer,
            List<ItemStack> consumed,
            Location dropAt,
            String idem,
            ControlContext ctx,
            CurrencyService.PostingResult result,
            Throwable error,
            Consumer<CompanionDeliveryResult> onDone) {
        try {
            boolean paid =
                    error == null
                            && result != null
                            && result.errorCode() == FuguErrorCode.OK;
            if (!paid) {
                returnItems(player, dropAt, consumed);
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                plugin.getLogger()
                        .warning(
                                "delivery reward payout failed after completeDelivery player="
                                        + player.getUniqueId()
                                        + " idem="
                                        + idem
                                        + " code="
                                        + code.name());
                String msg = "納品の報酬を受け取れませんでした: " + code.name();
                if (player.isOnline() && holder != null) {
                    player.sendMessage(msg);
                }
                finishDelivery(onDone, false, msg, 0);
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
            if (player.isOnline()) {
                String okMsg =
                        "納品完了: "
                                + def.displayName()
                                + " / +"
                                + plugin.purchaseService()
                                        .pricing()
                                        .formatMajor(offer.reward().coinsMinor())
                                + " ふぐコイン / なじみ度 +"
                                + offer.reward().rep();
                if (holder != null) {
                    player.sendMessage(okMsg);
                    plugin.tradeGui().refresh(player, holder);
                }
                finishDelivery(onDone, true, okMsg, offer.reward().rep());
            }
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private static void finishDelivery(
            Consumer<CompanionDeliveryResult> cb, boolean ok, String msg, int repGain) {
        if (cb != null) {
            cb.accept(new CompanionDeliveryResult(ok, msg, repGain));
        }
    }

    private void grantItem(Player player, TraderItem item, String idem, ControlContext ctx) {
        ItemStack stack = item.createStack();
        List<ItemStack> remaining = new ArrayList<>();
        if (player.isOnline()) {
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
            if (leftover.isEmpty()) {
                player.sendMessage("アイテム報酬: " + stack.getType().name() + " ×" + stack.getAmount());
                return;
            }
            for (ItemStack rem : leftover.values()) {
                if (rem != null && !InventoryFit.isAir(rem.getType()) && rem.getAmount() > 0) {
                    remaining.add(rem);
                }
            }
        } else if (stack != null && !InventoryFit.isAir(stack.getType()) && stack.getAmount() > 0) {
            remaining.add(stack);
        }
        if (remaining.isEmpty()) {
            return;
        }
        OperationService operations = Bukkit.getServicesManager().load(OperationService.class);
        if (operations == null) {
            for (ItemStack rem : remaining) {
                drop(player, rem);
            }
            return;
        }
        boolean mailedAny = false;
        for (int i = 0; i < remaining.size(); i++) {
            ItemStack rem = remaining.get(i);
            try {
                String encoded = Base64.getEncoder().encodeToString(rem.serializeAsBytes());
                String payload = buildDeliveryMailPayload(rem.getAmount(), encoded);
                String itemIdem = i == 0 ? idem + "-item" : idem + "-item-" + i;
                OperationService.OperationResult granted =
                        operations.executeReward(
                                new OperationService.RewardOperationRequest(
                                        new IdempotencyKey(itemIdem),
                                        new PlayerId(player.getUniqueId().toString()),
                                        Money.ofMinor(currencyId, 0),
                                        "item",
                                        payload,
                                        ctx));
                if (granted.errorCode() == FuguErrorCode.OK) {
                    mailedAny = true;
                } else {
                    drop(player, rem);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "delivery item grant failed player=" + player.getUniqueId(),
                                ex);
                drop(player, rem);
            }
        }
        if (mailedAny && player.isOnline()) {
            player.sendMessage("インベントリが満杯のため郵便に送りました: /fugu claim");
        }
    }

    static String claimDeliveryIdempotencyKey(
            boolean hasStateService,
            BooleanSupplier completeDelivery,
            Supplier<String> keySupplier) {
        if (!hasStateService || completeDelivery == null || keySupplier == null) {
            return null;
        }
        if (!completeDelivery.getAsBoolean()) {
            return null;
        }
        return keySupplier.get();
    }

    static String newDeliveryNonce() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    static String buildDeliveryIdempotencyKey(
            String periodId, UUID playerId, String traderId, String nonce) {
        return "trader-delivery-" + periodId + "-" + playerId + "-" + traderId + "-" + nonce;
    }

    static String buildDeliveryMailPayload(int amount, String encodedB64) {
        String safeB64 = encodedB64 == null ? "" : encodedB64;
        return "{\"id\":\"fugu:trader_delivery\",\"count\":"
                + Math.max(1, amount)
                + ",\"item_b64\":\""
                + safeB64
                + "\"}";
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

    private static void returnItems(Player player, Location dropAt, List<ItemStack> items) {
        for (ItemStack stack : items) {
            if (player.isOnline()) {
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
                leftover.values().forEach(left -> drop(player, left));
            } else if (dropAt != null && dropAt.getWorld() != null) {
                dropAt.getWorld().dropItemNaturally(dropAt, stack.clone());
            }
        }
    }

    private static void drop(Player player, ItemStack stack) {
        if (player.isOnline()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack.clone());
        }
    }
}
