package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiFunction;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Coin / ticket pull: D-028 level + D-027 reel + D-031 prize. */
public final class GachaPullService implements GachaTicketShopService {
    public static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    public static final long TICKET_SHOP_COST_MINOR = 10_000L;
    public static final int TICKET_SHOP_DAILY_CAP = 5;
    public static final String GAME_MODE_REJECT_MESSAGE =
            "§cガチャはサバイバル／アドベンチャーモードでのみ利用できます";

    @FunctionalInterface
    interface PrizeBuilder {
        GachaPrizePool.Prize build(Material material, Enchantment enchant, int level);
    }

    private final Plugin plugin;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final GachaLevelBands bands;
    private final GachaPityStore pity;
    private final GachaPrizePool prizes;
    private final GachaPendingStore pending;
    private final GachaTicketShopStore shop;
    private final GachaSessionStore sessions;
    private final GachaCompensationStore compensations;
    private final GachaRerollCosts rerollCosts;
    private final GokujoPrizePool gokujoPrizes;
    private final GokujoWinStore gokujoWins;
    private final PrizeBuilder prizeBuilder;
    private final BiFunction<GachaTicketItems.Rarity, Integer, ItemStack> ticketFactory;
    private final PurchaseGuard ticketPurchases = new PurchaseGuard();
    private final Set<UUID> coinPullInFlight = ConcurrentHashMap.newKeySet();
    private final Set<UUID> rerollInFlight = ConcurrentHashMap.newKeySet();
    private final Set<String> refundInFlight = ConcurrentHashMap.newKeySet();
    private final Set<String> intentRecoveryInFlight = ConcurrentHashMap.newKeySet();
    private GachaReelGui reelGui;
    private BukkitTask compensationTask;

    public GachaPullService(JavaPlugin plugin) {
        this(
                plugin,
                new GachaPendingStore(plugin.getDataFolder(), plugin.getLogger()),
                new GachaTicketShopStore(plugin.getDataFolder(), plugin.getLogger()),
                new GachaSessionStore(plugin.getDataFolder(), plugin.getLogger()),
                new GachaCompensationStore(plugin.getDataFolder(), plugin.getLogger()),
                GachaPrizePool.createDefault(),
                null,
                GachaTicketItems::create);
    }

    GachaPullService(
            Plugin plugin,
            GachaPendingStore pending,
            GachaTicketShopStore shop,
            GachaSessionStore sessions,
            GachaCompensationStore compensations,
            GachaPrizePool prizes,
            PrizeBuilder prizeBuilder,
            BiFunction<GachaTicketItems.Rarity, Integer, ItemStack> ticketFactory) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.treasury =
                UUID.fromString(
                        plugin.getConfig()
                                .getString(
                                        "treasury-player-uuid",
                                        "00000000-0000-0000-0000-000000000001"));
        this.bands = GachaLevelBands.fromConfig(plugin.getConfig());
        this.pity =
                new GachaPityStore(
                        plugin.getDataFolder(),
                        plugin.getLogger(),
                        plugin.getConfig()
                                .getInt("pity-threshold", GachaLevelBands.DEFAULT_PITY_THRESHOLD));
        this.prizes = prizes != null ? prizes : (prizeBuilder != null ? null : GachaPrizePool.createDefault());
        this.pending = Objects.requireNonNull(pending, "pending");
        this.shop = Objects.requireNonNull(shop, "shop");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.compensations = Objects.requireNonNull(compensations, "compensations");
        this.rerollCosts = GachaRerollCosts.fromConfig(plugin.getConfig());
        this.gokujoPrizes = GokujoPrizePool.fromConfig(plugin.getConfig());
        this.gokujoWins = new GokujoWinStore(plugin.getDataFolder(), plugin.getLogger());
        this.prizeBuilder = prizeBuilder != null ? prizeBuilder : this.prizes::buildPrize;
        this.ticketFactory = ticketFactory != null ? ticketFactory : GachaTicketItems::create;
        plugin.getLogger()
                .info(
                        "gacha prize pool items="
                                + (this.prizes == null ? 0 : this.prizes.itemCount())
                                + " enchants="
                                + (this.prizes == null ? 0 : this.prizes.enchantCount())
                                + " sessions="
                                + this.sessions.size()
                                + " compensations="
                                + this.compensations.allRefunds().size()
                                + " gokujoWin%="
                                + gokujoPrizes.winChancePercent());
    }

    public void start() {
        if (compensationTask != null) {
            return;
        }
        compensationTask =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(
                                plugin,
                                this::retryPendingCompensations,
                                40L,
                                200L);
    }

    public void shutdown() {
        if (compensationTask != null) {
            compensationTask.cancel();
            compensationTask = null;
        }
        pity.save();
        pending.save();
        sessions.save();
        gokujoWins.save();
        compensations.save();
        shop.save();
    }

    public List<String> itemIds() {
        return prizes.itemIds();
    }

    public void setReelGui(GachaReelGui reelGui) {
        this.reelGui = reelGui;
    }

    public GachaLevelBands bands() {
        return bands;
    }

    public GachaPityStore pity() {
        return pity;
    }

    public GachaSessionStore sessions() {
        return sessions;
    }

    public GachaPendingStore pending() {
        return pending;
    }

    GachaCompensationStore compensations() {
        return compensations;
    }

    GachaTicketShopStore shop() {
        return shop;
    }

    public GokujoWinStore gokujoWins() {
        return gokujoWins;
    }

    public GokujoPrizePool gokujoPrizes() {
        return gokujoPrizes;
    }

    public List<String> oddsLines() {
        List<String> lines = new java.util.ArrayList<>(bands.oddsLines(pity.threshold()));
        lines.add("§7抽選順: アイテム → エンチャ → レベル（相性不問・帯内均等）");
        lines.add(
                "§7プール: "
                        + prizes.itemCount()
                        + " アイテム × "
                        + prizes.enchantCount()
                        + " エンチャ");
        lines.add(
                "§7コモン店: "
                        + rerollCosts.formatCoin(TICKET_SHOP_COST_MINOR)
                        + " / 日次"
                        + TICKET_SHOP_DAILY_CAP
                        + "枚 — /gacha buy");
        lines.addAll(gokujoPrizes.oddsLines());
        lines.add(
                "§7再抽選: 土基準 アイテム"
                        + rerollCosts.formatCoin(
                                rerollCosts.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.ITEM))
                        + " / エンチャ"
                        + rerollCosts.formatCoin(
                                rerollCosts.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.ENCHANT))
                        + " / Lv"
                        + rerollCosts.formatCoin(
                                rerollCosts.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.LEVEL))
                        + " ×レア倍率・開封1回 / 無料スピン "
                        + freeSpinChancePercent()
                        + "%");
        return lines;
    }

    public void deliverOrPending(Player player, ItemStack stack) {
        if (player == null || stack == null || stack.getType().isAir()) {
            return;
        }
        deliverOrPendingWithToken(player, "direct:" + UUID.randomUUID(), stack);
    }

    boolean deliverOrPendingWithToken(Player player, String token, ItemStack stack) {
        if (player == null || stack == null || stack.getType().isAir()) {
            return false;
        }
        String cleanToken =
                token == null || token.isBlank() ? "direct:" + UUID.randomUUID() : token;
        if (player.isOnline()) {
            GachaDeliveryMarker.DeliveryOutcome outcome =
                    GachaDeliveryMarker.deliverOnceCrashAtomic(
                            player, cleanToken, stack, () -> true, plugin.getLogger());
            if (outcome == GachaDeliveryMarker.DeliveryOutcome.DELIVERED
                    || outcome == GachaDeliveryMarker.DeliveryOutcome.ALREADY_DELIVERED_CLEANED) {
                return true;
            }
        }
        if (!pending.enqueue(player.getUniqueId(), cleanToken, stack)) {
            plugin.getLogger()
                    .severe(
                            "pending enqueue failed player="
                                    + player.getUniqueId()
                                    + " token="
                                    + cleanToken);
            return false;
        }
        int n = pending.size(player.getUniqueId());
        if (n > 0 && player.isOnline()) {
            player.sendMessage("§eインベントリ満杯または保存保留§r — 未受取 " + n + " 件 → /gacha claim");
        }
        return true;
    }

    /** Deliver ticket stack and play Epic+ acquire fanfare when applicable. */
    public void deliverTicket(Player player, GachaTicketItems.Rarity rarity, int amount) {
        deliverTicket(player, rarity, amount, true);
    }

    public void deliverTicket(
            Player player, GachaTicketItems.Rarity rarity, int amount, boolean fanfare) {
        if (player == null || rarity == null || amount < 1) {
            return;
        }
        deliverOrPending(player, ticketFactory.apply(rarity, amount));
        LifeNotes.ticket(player.getUniqueId(), player.getName(), rarity);
        if (fanfare) {
            GachaFx.ticketAcquired(player, rarity, plugin);
        }
    }

    public int claimPending(Player player) {
        int n = pending.deliver(player);
        if (n > 0) {
            player.sendMessage("§aガチャ未受取§r " + n + " 件を受け取りました");
        } else if (pending.size(player.getUniqueId()) > 0) {
            player.sendMessage("空きが足りません（未受取 " + pending.size(player.getUniqueId()) + " 件）");
        } else {
            player.sendMessage("未受取はありません");
        }
        return n;
    }

    public void buyCommonTicket(Player player, int amount) {
        buyCommonTicket(player, amount, null);
    }

    public void buyCommonTicket(Player player, int amount, Runnable after) {
        if (player == null) {
            if (after != null) {
                after.run();
            }
            return;
        }
        if (!coinPullAllowed(player.getGameMode())) {
            player.sendMessage(GAME_MODE_REJECT_MESSAGE);
            if (after != null) {
                after.run();
            }
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!ticketPurchases.enter(playerId)) {
            player.sendMessage("§e購入処理中です§r — 少し待ってからもう一度");
            if (after != null) {
                after.run();
            }
            return;
        }
        boolean handedOff = false;
        try {
            if (amount < 1 || amount > TICKET_SHOP_DAILY_CAP) {
                player.sendMessage("枚数は 1.." + TICKET_SHOP_DAILY_CAP);
                return;
            }
            String period = currentPeriodId();
            int bought = shop.boughtToday(playerId, period);
            if (bought + amount > TICKET_SHOP_DAILY_CAP) {
                player.sendMessage(
                        "日次上限 "
                                + TICKET_SHOP_DAILY_CAP
                                + "（今日 "
                                + bought
                                + "/"
                                + TICKET_SHOP_DAILY_CAP
                                + "）");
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
            Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
            if (ctxOpt.isEmpty()) {
                player.sendMessage("経済が有効ではありません");
                return;
            }
            ControlContext ctx = ctxOpt.get();
            CurrencyService currency = currencyRsp.getProvider();
            long cost = TICKET_SHOP_COST_MINOR * amount;
            String idem = "gacha-shop-" + playerId + "-" + period + "-" + (bought + amount);
            CompletableFuture<ShopCaptureResult> purchase =
                    currency
                            .holdFundsAsync(
                                    new CurrencyService.HoldRequest(
                                            new IdempotencyKey(idem),
                                            new PlayerId(playerId.toString()),
                                            new PlayerId(treasury.toString()),
                                            Money.ofMinor(currencyId, cost),
                                            ctx,
                                            "gacha_ticket_shop",
                                            Optional.empty()))
                            .thenCompose(
                                    hold -> {
                                        if (hold == null
                                                || hold.errorCode() != FuguErrorCode.OK
                                                || hold.operationId().isEmpty()) {
                                            return CompletableFuture.completedFuture(
                                                    ShopCaptureResult.failed());
                                        }
                                        return currency
                                                .captureHoldAsync(
                                                        new CurrencyService.CaptureRequest(
                                                                new IdempotencyKey(
                                                                        "gacha-shop-cap-" + idem),
                                                                hold.operationId().get(),
                                                                ctx))
                                                .thenApply(
                                                        cap -> {
                                                            if (cap != null
                                                                    && cap.errorCode()
                                                                            == FuguErrorCode.OK) {
                                                                return ShopCaptureResult.ok(
                                                                        hold.operationId().get(),
                                                                        cap.replay());
                                                            }
                                                            releaseQuiet(
                                                                    currency,
                                                                    ctx,
                                                                    hold.operationId().get(),
                                                                    "gacha-shop-rel-" + idem);
                                                            return ShopCaptureResult.failed();
                                                        });
                                    });
            purchase.whenComplete(
                    (capResult, err) ->
                            Bukkit.getScheduler()
                                    .runTask(
                                            plugin,
                                            () -> {
                                                try {
                                                    if (err != null
                                                            || capResult == null
                                                            || !capResult.ok()) {
                                                        player.sendMessage("購入失敗（残高不足など）");
                                                        return;
                                                    }
                                                    String purchaseOpId = capResult.opId().value();
                                                    String purchaseToken =
                                                            "ticket-shop:" + purchaseOpId;
                                                    String refundIdem =
                                                            "gacha-shop-refund-" + purchaseOpId;
                                                    ItemStack tickets =
                                                            ticketFactory.apply(
                                                                    GachaTicketItems.Rarity.COMMON,
                                                                    amount);
                                                    if (capResult.replay()) {
                                                        if (GachaDeliveryMarker.hasToken(
                                                                player, purchaseToken)) {
                                                            if (pending.hasToken(
                                                                    playerId, purchaseToken)) {
                                                                pending.deliver(player);
                                                            }
                                                            plugin.getLogger()
                                                                    .warning(
                                                                            "ticket-shop capture replay already delivered player="
                                                                                    + playerId
                                                                                    + " op="
                                                                                    + purchaseOpId
                                                                                    + " — skipping duplicate ticket delivery");
                                                            if (player.isOnline()) {
                                                                player.sendMessage(
                                                                        "§e既に処理済みの購入です（重複交付を防止しました）");
                                                            }
                                                            return;
                                                        }
                                                        if (compensations.hasRefund(refundIdem)) {
                                                            retryPendingCompensations();
                                                            if (player.isOnline()) {
                                                                player.sendMessage(
                                                                        "§e既に処理済みの購入です（重複交付を防止・返金確認中）");
                                                            }
                                                            return;
                                                        }
                                                        if (pending.hasToken(playerId, purchaseToken)
                                                                || shop.hasPurchaseOp(purchaseOpId)) {
                                                            if (!pending.hasToken(
                                                                            playerId, purchaseToken)
                                                                    && !pending.enqueue(
                                                                            playerId,
                                                                            purchaseToken,
                                                                            tickets)) {
                                                                plugin.getLogger()
                                                                        .severe(
                                                                                "ticket-shop replay pending enqueue failed player="
                                                                                        + playerId
                                                                                        + " op="
                                                                                        + purchaseOpId);
                                                                if (player.isOnline()) {
                                                                    player.sendMessage(
                                                                            "§c未受取チケットの再登録に失敗しました（再試行してください）");
                                                                }
                                                                return;
                                                            }
                                                            if (player.isOnline()) {
                                                                pending.deliver(player);
                                                                if (pending.hasToken(
                                                                        playerId, purchaseToken)) {
                                                                    player.sendMessage(
                                                                            "§eインベントリ満杯または保存保留§r — 未受取 "
                                                                                    + pending.size(
                                                                                            playerId)
                                                                                    + " 件 → /gacha claim");
                                                                } else {
                                                                    player.sendMessage(
                                                                            "§a未完了だったチケット購入の交付を完了しました");
                                                                }
                                                            }
                                                            return;
                                                        }
                                                        plugin.getLogger()
                                                                .warning(
                                                                        "ticket-shop capture replay without shop record player="
                                                                                + playerId
                                                                                + " op="
                                                                                + purchaseOpId
                                                                                + " — enqueuing refund compensation");
                                                        enqueueAndAttemptRefund(
                                                                currency,
                                                                ctx,
                                                                refundIdem,
                                                                playerId,
                                                                cost,
                                                                "gacha_ticket_shop_replay_unrecorded");
                                                        if (player.isOnline()) {
                                                            player.sendMessage(
                                                                    "§e既に処理済みの購入です（重複交付を防止しました）");
                                                        }
                                                        return;
                                                    }
                                                    if (!shop.recordPurchaseAtomic(
                                                            playerId,
                                                            period,
                                                            amount,
                                                            purchaseOpId)) {
                                                        plugin.getLogger()
                                                                .severe(
                                                                        "ticket-shop.yml save failed after capture player="
                                                                                + playerId
                                                                                + " op="
                                                                                + purchaseOpId);
                                                        enqueueAndAttemptRefund(
                                                                currency,
                                                                ctx,
                                                                refundIdem,
                                                                playerId,
                                                                cost,
                                                                "gacha_ticket_shop_save_failed");
                                                        if (player.isOnline()) {
                                                            player.sendMessage(
                                                                    "§c購入記録の保存に失敗したためチケットを交付せず返金処理を行います");
                                                        }
                                                        return;
                                                    }
                                                    if (!pending.enqueue(
                                                            playerId, purchaseToken, tickets)) {
                                                        plugin.getLogger()
                                                                .severe(
                                                                        "pending-prizes.yml save failed after ticket-shop save player="
                                                                                + playerId
                                                                                + " op="
                                                                                + purchaseOpId);
                                                        shop.rollbackPurchaseAtomic(
                                                                playerId,
                                                                period,
                                                                amount,
                                                                purchaseOpId);
                                                        enqueueAndAttemptRefund(
                                                                currency,
                                                                ctx,
                                                                refundIdem,
                                                                playerId,
                                                                cost,
                                                                "gacha_ticket_shop_pending_save_failed");
                                                        if (player.isOnline()) {
                                                            player.sendMessage(
                                                                    "§cチケット保管記録の保存に失敗したため返金処理を行います");
                                                        }
                                                        return;
                                                    }
                                                    if (player.isOnline()) {
                                                        pending.deliver(player);
                                                        if (pending.hasToken(
                                                                playerId, purchaseToken)) {
                                                            player.sendMessage(
                                                                    "§eインベントリ満杯または保存保留§r — 未受取 "
                                                                            + pending.size(
                                                                                    playerId)
                                                                            + " 件 → /gacha claim");
                                                        }
                                                        player.sendMessage(
                                                                "§a"
                                                                        + GachaJaNames.ticketRarity(
                                                                                GachaTicketItems
                                                                                        .Rarity
                                                                                        .COMMON)
                                                                        + "§rチケット×"
                                                                        + amount
                                                                        + " 購入（今日 "
                                                                        + shop.boughtToday(
                                                                                playerId, period)
                                                                        + "/"
                                                                        + TICKET_SHOP_DAILY_CAP
                                                                        + "）");
                                                    }
                                                } finally {
                                                    ticketPurchases.leave(playerId);
                                                    if (after != null) {
                                                        after.run();
                                                    }
                                                }
                                            }));
            handedOff = true;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .warning(
                            "gacha ticket purchase failed player="
                                    + playerId
                                    + " error="
                                    + ex.getClass().getSimpleName());
            player.sendMessage("購入失敗（処理エラー）");
        } finally {
            if (!handedOff) {
                ticketPurchases.leave(playerId);
                if (after != null) {
                    after.run();
                }
            }
        }
    }

    @Override
    public void buyCommonTickets(Player player, int amount) {
        buyCommonTicket(player, amount);
    }

    @Override
    public void buyCommonTickets(Player player, int amount, Runnable after) {
        buyCommonTicket(player, amount, after);
    }

    @Override
    public int boughtToday(UUID playerId) {
        return shop.boughtToday(playerId, currentPeriodId());
    }

    @Override
    public int dailyCap() {
        return TICKET_SHOP_DAILY_CAP;
    }

    @Override
    public long unitCostMinor() {
        return TICKET_SHOP_COST_MINOR;
    }

    @Override
    public String formatMinor(long minor) {
        return rerollCosts.formatCoin(minor).replace(" coin", "");
    }

    public long pullCostMinor() {
        return plugin.getConfig().getLong("common-pull-cost-minor", 10_000L);
    }

    public String formatCoin(long minor) {
        return rerollCosts.formatCoin(minor);
    }

    /** B-133: coin gacha is survival/adventure only (no pull count limit by design). */
    static boolean coinPullAllowed(GameMode mode) {
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    public void pullCommon(Player player) {
        if (player == null) {
            return;
        }
        if (!coinPullAllowed(player.getGameMode())) {
            player.sendMessage(GAME_MODE_REJECT_MESSAGE);
            return;
        }
        long cost = plugin.getConfig().getLong("common-pull-cost-minor", 10_000L);
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            player.sendMessage("FuguCore が利用できません");
            return;
        }
        Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
        if (ctxOpt.isEmpty()) {
            player.sendMessage("経済が有効ではありません");
            return;
        }
        UUID playerId = player.getUniqueId();
        if (sessions.get(playerId) != null) {
            player.sendMessage("未完了のガチャがあります — /gacha resume");
            return;
        }
        if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
            player.sendMessage("§cインベントリに空きがありません（開封には空きスロットが必要）");
            return;
        }
        if (!coinPullInFlight.add(playerId)) {
            player.sendMessage("ガチャ処理中です…");
            return;
        }
        ControlContext ctx = ctxOpt.get();
        CurrencyService currency = currencyRsp.getProvider();
        String idem = "gacha-common-" + playerId + "-" + UUID.randomUUID();
        player.sendMessage("ガチャ抽選中…");
        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(playerId.toString()),
                                new PlayerId(treasury.toString()),
                                Money.ofMinor(currencyId, cost),
                                ctx,
                                "gacha_common",
                                Optional.empty()))
                .thenCompose(
                        hold -> {
                            if (hold == null
                                    || hold.errorCode() != FuguErrorCode.OK
                                    || hold.operationId().isEmpty()) {
                                return CompletableFuture.completedFuture(Held.fail("残高不足または仮押さえ失敗"));
                            }
                            return CompletableFuture.completedFuture(
                                    Held.ok(hold.operationId().get(), GachaTicketItems.Rarity.COMMON));
                        })
                .whenComplete(
                        (held, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> settleCoinPull(player, currency, ctx, cost, held, err)));
    }

    public void pullWithTicket(Player player, EquipmentSlot hand, String ticketRarityName) {
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (controlRsp == null) {
            player.sendMessage("FuguCore が利用できません");
            return;
        }
        if (activeContext(controlRsp.getProvider()).isEmpty()) {
            player.sendMessage("経済が有効ではありません");
            return;
        }
        if (sessions.get(player.getUniqueId()) != null) {
            player.sendMessage("未完了のガチャがあります — /gacha resume");
            return;
        }
        Optional<GachaTicketItems.Rarity> ticketRarity = GachaTicketItems.Rarity.parse(ticketRarityName);
        if (ticketRarity.isEmpty()) {
            player.sendMessage("不明なチケットレア: " + ticketRarityName);
            return;
        }
        if (ticketRarity.get() == GachaTicketItems.Rarity.GOKUJO) {
            pullGokujo(player, hand);
            return;
        }
        if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
            player.sendMessage("§cインベントリに空きがありません（開封には空きスロットが必要）");
            return;
        }
        ItemStack held = player.getInventory().getItem(hand);
        Optional<String> pdc = GachaTicketPdc.readRarityName(held);
        if (pdc.isEmpty() || !pdc.get().equalsIgnoreCase(ticketRarityName)) {
            player.sendMessage("ガチャチケットが見つかりません");
            return;
        }
        if (!consumeOneTicket(player, hand)) {
            player.sendMessage("ガチャチケットの消費に失敗しました");
            return;
        }
        if (!beginSession(player, ticketRarity.get(), false)) {
            plugin.getLogger()
                    .severe("sessions.yml save failed on ticket pull player=" + player.getUniqueId());
            deliverOrPending(player, ticketFactory.apply(ticketRarity.get(), 1));
            player.sendMessage("§cガチャ結果の保存に失敗したためチケットを返却しました");
        }
    }

    /** Real-world prize ticket: 0.0001% gate then prize roll; miss otherwise. */
    public void pullGokujo(Player player, EquipmentSlot hand) {
        ItemStack held = player.getInventory().getItem(hand);
        Optional<String> pdc = GachaTicketPdc.readRarityName(held);
        if (pdc.isEmpty() || !pdc.get().equalsIgnoreCase("GOKUJO")) {
            player.sendMessage("極上チケットが見つかりません");
            return;
        }
        if (!consumeOneTicket(player, hand)) {
            player.sendMessage("極上チケットの消費に失敗しました");
            return;
        }
        player.sendMessage("§c極上ガチャ§7を開封中…");
        boolean hit =
                plugin.getConfig().getBoolean("gokujo.debug-always-hit", false)
                        || gokujoPrizes.rollHit();
        if (!hit) {
            GachaFx.gokujoMiss(player, gokujoPrizes.winChanceLabel());
            plugin.getLogger().info("gokujo MISS player=" + player.getName());
            return;
        }
        GokujoPrizePool.Prize prize = gokujoPrizes.rollPrize();
        Optional<GokujoWinStore.Claim> recorded =
                gokujoWins.recordWin(player.getUniqueId(), player.getName(), prize);
        if (recorded.isEmpty()) {
            player.sendMessage(
                    "§c景品の記録に失敗しました。管理者に連絡してください（チケットは消費済み）");
            plugin.getLogger()
                    .severe(
                            "GOKUJO WIN NOT RECORDED player="
                                    + player.getName()
                                    + " prize="
                                    + prize.id());
            return;
        }
        GokujoWinStore.Claim claim = recorded.get();
        GachaFx.gokujoWin(player, prize.label(), plugin);
        player.sendMessage(
                "§6✦ 極上当選§r: §e"
                        + prize.label()
                        + "§r — 管理者が発送します（claim §f"
                        + claim.claimId()
                        + "§r）");
        player.sendMessage("§7Discord / 鯖主に連絡し、受取方法を確認してください。");
        Bukkit.broadcast(
                Component.text(
                        "✦ " + player.getName() + " が極上ガチャで「" + prize.label() + "」を当てた！",
                        NamedTextColor.GOLD));
        plugin.getLogger()
                .warning(
                        "GOKUJO WIN claim="
                                + claim.claimId()
                                + " player="
                                + player.getName()
                                + " prize="
                                + prize.id()
                                + " ("
                                + prize.label()
                                + ")");
        for (Player op : Bukkit.getOnlinePlayers()) {
            if (op.isOp()) {
                op.sendMessage(
                        "§c[極上当選] §e"
                                + player.getName()
                                + " §7→ §f"
                                + prize.label()
                                + " §8(claim "
                                + claim.claimId()
                                + ") §7/gacha gokujo fulfill "
                                + claim.claimId());
            }
        }
    }

    public List<String> gokujoListLines(boolean openOnly) {
        List<GokujoWinStore.Claim> claims =
                openOnly ? gokujoWins.listOpen() : gokujoWins.listAll();
        List<String> lines = new java.util.ArrayList<>();
        if (claims.isEmpty()) {
            lines.add(openOnly ? "§7未発送の極上当選はありません" : "§7極上当選記録はありません");
            return lines;
        }
        for (GokujoWinStore.Claim c : claims) {
            String status = c.fulfilled() ? "§a発送済" : "§c未発送";
            lines.add(
                    "§f"
                            + c.claimId()
                            + " §7"
                            + c.playerName()
                            + " §e"
                            + c.prizeLabel()
                            + " "
                            + status);
        }
        return lines;
    }

    public boolean fulfillGokujo(String claimId, String by, String note) {
        Optional<GokujoWinStore.Claim> before = gokujoWins.get(claimId);
        if (before.isEmpty()) {
            return false;
        }
        if (before.get().fulfilled()) {
            return true;
        }
        Optional<GokujoWinStore.Claim> fulfilled = gokujoWins.fulfill(claimId, by, note);
        if (fulfilled.isEmpty()) {
            plugin.getLogger().severe("gokujo FULFILL NOT RECORDED claim=" + claimId);
            return false;
        }
        Player online = Bukkit.getPlayer(before.get().playerId());
        if (online != null && online.isOnline()) {
            online.sendMessage(
                    "§a極上景品「§e"
                            + before.get().prizeLabel()
                            + "§a」の発送が完了として記録されました（claim "
                            + claimId
                            + "）");
        }
        plugin.getLogger()
                .info(
                        "gokujo FULFILL claim="
                                + claimId
                                + " by="
                                + by
                                + " prize="
                                + before.get().prizeId());
        return true;
    }

    public void resume(Player player) {
        GachaSessionStore.Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("再開できるガチャはありません");
            return;
        }
        if (plugin.getConfig().getBoolean("reel-gui-enabled", true) && reelGui != null) {
            reelGui.open(player, session);
        } else {
            finalizeSession(player);
        }
    }

    /** Remind online players about durable session / pending after join or reload. */
    public void remindIfNeeded(Player player) {
        if (sessions.get(player.getUniqueId()) != null) {
            player.sendMessage("§e未完了のガチャがあります — /gacha resume");
        }
        int pendingCount = pending.size(player.getUniqueId());
        if (pendingCount > 0) {
            player.sendMessage("§eガチャ未受取 " + pendingCount + " 件 — /gacha claim");
        }
    }

    public void finalizeSession(Player player) {
        if (player == null || rerollInFlight.contains(player.getUniqueId())) {
            return;
        }
        GachaSessionStore.ClaimResult result = sessions.deliverAndTake(player, pending);
        switch (result.status()) {
            case NONE, ALREADY_DELIVERED_CLEANED -> {
                // Nothing new to announce or grant
            }
            case SAVE_FAILED -> {
                if (player.isOnline()) {
                    player.sendMessage("§c景品の保存に失敗しました。/gacha resume で再度お試しください");
                }
            }
            case ENQUEUED_PENDING -> {
                int n = pending.size(player.getUniqueId());
                if (n > 0 && player.isOnline()) {
                    player.sendMessage("§eインベントリ満杯§r — 未受取 " + n + " 件 → /gacha claim");
                }
                announce(player, result.session());
                GachaFx.claim(player);
                tryGrantFreeSpin(player, result.session());
            }
            case DELIVERED -> {
                announce(player, result.session());
                GachaFx.claim(player);
                tryGrantFreeSpin(player, result.session());
            }
        }
    }

    public boolean rerollEnabled() {
        return plugin.getConfig().getBoolean("reroll-enabled", true);
    }

    public GachaRerollCosts rerollCosts() {
        return rerollCosts;
    }

    public long rerollCostMinor(GachaTicketItems.Rarity rarity, GachaRerollMode mode) {
        return rerollCosts.cost(rarity, mode);
    }

    public double freeSpinChancePercent() {
        return Math.max(0.0, plugin.getConfig().getDouble("free-spin-chance-percent", 3.0));
    }

    /** Charge rarity-scaled coin once, then reroll full or one reel and replay the GUI. */
    public void requestReroll(Player player, GachaRerollMode mode) {
        Objects.requireNonNull(mode, "mode");
        if (!rerollEnabled()) {
            player.sendMessage("再抽選は無効です");
            return;
        }
        GachaSessionStore.Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.revealed()) {
            player.sendMessage("再抽選できる結果がありません");
            return;
        }
        if (session.rerollUsed()) {
            player.sendMessage("この開封の再抽選は使用済みです");
            return;
        }
        Optional<GachaTicketItems.Rarity> rarityOpt = GachaTicketItems.Rarity.parse(session.ticketRarity());
        if (rarityOpt.isEmpty()) {
            player.sendMessage("不明なチケットレアです");
            return;
        }
        GachaTicketItems.Rarity rarity = rarityOpt.get();
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            player.sendMessage("FuguCore が利用できません");
            return;
        }
        Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
        if (ctxOpt.isEmpty()) {
            player.sendMessage("経済が有効ではありません");
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!rerollInFlight.add(playerId)) {
            player.sendMessage("再抽選処理中です…");
            return;
        }
        ControlContext ctx = ctxOpt.get();
        CurrencyService currency = currencyRsp.getProvider();
        long cost = rerollCostMinor(rarity, mode);
        String idem =
                "gacha-reroll-"
                        + playerId
                        + "-"
                        + session.createdAtMs()
                        + "-"
                        + mode.name();
        player.sendMessage(
                "§d再抽選中…（"
                        + GachaJaNames.ticketRarity(rarity)
                        + " / "
                        + rerollCosts.formatCoin(cost)
                        + "）");
        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(playerId.toString()),
                                new PlayerId(treasury.toString()),
                                Money.ofMinor(currencyId, cost),
                                ctx,
                                "gacha_reroll",
                                Optional.empty()))
                .thenCompose(
                        hold -> {
                            if (hold == null
                                    || hold.errorCode() != FuguErrorCode.OK
                                    || hold.operationId().isEmpty()) {
                                return CompletableFuture.completedFuture(Optional.<OperationId>empty());
                            }
                            OperationId holdOp = hold.operationId().get();
                            String releaseKey = "gacha-reroll-rel-" + idem;
                            String refundKey = "gacha-reroll-refund-" + holdOp.value();
                            GachaCompensationStore.RerollIntent intent =
                                    new GachaCompensationStore.RerollIntent(
                                            holdOp.value(),
                                            playerId,
                                            cost,
                                            session.createdAtMs(),
                                            mode.name(),
                                            releaseKey,
                                            refundKey,
                                            System.currentTimeMillis());
                            if (!compensations.recordRerollIntent(intent)) {
                                plugin.getLogger()
                                        .severe(
                                                "pending-compensations.yml save failed before reroll capture op="
                                                        + holdOp.value());
                                releaseQuiet(currency, ctx, holdOp, releaseKey);
                                return CompletableFuture.completedFuture(Optional.<OperationId>empty());
                            }
                            return currency
                                    .captureHoldAsync(
                                            new CurrencyService.CaptureRequest(
                                                    new IdempotencyKey("gacha-reroll-cap-" + idem),
                                                    holdOp,
                                                    ctx))
                                    .thenApply(
                                            cap -> {
                                                if (cap != null && cap.errorCode() == FuguErrorCode.OK) {
                                                    return Optional.of(holdOp);
                                                }
                                                releaseIntentHold(
                                                        currency,
                                                        ctx,
                                                        holdOp,
                                                        releaseKey);
                                                return Optional.<OperationId>empty();
                                            });
                        })
                .whenComplete(
                        (op, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    rerollInFlight.remove(playerId);
                                                    if (err != null || op == null || op.isEmpty()) {
                                                        player.sendMessage("再抽選失敗（残高不足など）");
                                                        if (reelGui != null) {
                                                            reelGui.backToReveal(player);
                                                        }
                                                        return;
                                                    }
                                                    OperationId opId = op.get();
                                                    GachaSessionStore.Session live =
                                                            sessions.get(playerId);
                                                    if (live == null || live.rerollUsed()) {
                                                        refundReroll(
                                                                currency,
                                                                ctx,
                                                                playerId,
                                                                cost,
                                                                opId);
                                                        player.sendMessage("再抽選対象が終了済みのため返金処理を行います");
                                                        return;
                                                    }
                                                    if (!applyReroll(player, mode)) {
                                                        refundReroll(
                                                                currency,
                                                                ctx,
                                                                playerId,
                                                                cost,
                                                                opId);
                                                        player.sendMessage("§c再抽選結果の保存に失敗したため返金処理を行います");
                                                        return;
                                                    }
                                                    compensations.removeRerollIntent(opId.value());
                                                }));
    }

    boolean applyReroll(Player player, GachaRerollMode mode) {
        GachaSessionStore.Session session = sessions.get(player.getUniqueId());
        if (session == null || session.rerollUsed()) {
            player.sendMessage("再抽選できる結果がありません");
            return false;
        }
        Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(session.ticketRarity());
        if (rarity.isEmpty()) {
            player.sendMessage("不明なチケットレアです");
            return false;
        }
        GachaSessionStore.Session next = rerollSession(session, rarity.get(), mode);
        if (!sessions.put(next)) {
            plugin.getLogger()
                    .severe("sessions.yml save failed on reroll player=" + player.getUniqueId());
            return false;
        }
        GachaFx.rerollStart(player);
        player.sendMessage(
                "§d再抽選§r → "
                        + switch (mode) {
                            case FULL -> "全部";
                            case ITEM -> "アイテム";
                            case ENCHANT -> "エンチャ";
                            case LEVEL -> "レベル";
                        });
        if (plugin.getConfig().getBoolean("reel-gui-enabled", true) && reelGui != null) {
            reelGui.replayAfterReroll(player, next);
        }
        return true;
    }

    GachaSessionStore.Session rerollSession(
            GachaSessionStore.Session session,
            GachaTicketItems.Rarity rarity,
            GachaRerollMode mode) {
        Material material;
        Enchantment enchant;
        int level = session.level();
        boolean upside = session.upside();
        switch (mode) {
            case FULL -> {
                material = prizes == null ? Material.DIAMOND_SWORD : prizes.rollItem();
                enchant = prizes == null ? null : prizes.rollEnchant();
                GachaLevelBands.LevelRoll lr = bands.roll(rarity, false);
                level = lr.level();
                upside = lr.upside();
            }
            case ITEM -> {
                material = prizes == null ? Material.DIAMOND_SWORD : prizes.rollItem();
                enchant = resolveSessionEnchant(session);
                if (enchant == null && prizes != null) {
                    enchant = prizes.rollEnchant();
                }
            }
            case ENCHANT -> {
                try {
                    material = Material.valueOf(session.materialName());
                } catch (IllegalArgumentException ex) {
                    material = prizes == null ? Material.DIAMOND_SWORD : prizes.rollItem();
                }
                enchant = prizes == null ? null : prizes.rollEnchant();
            }
            case LEVEL -> {
                try {
                    material = Material.valueOf(session.materialName());
                } catch (IllegalArgumentException ex) {
                    material = prizes == null ? Material.DIAMOND_SWORD : prizes.rollItem();
                }
                enchant = resolveSessionEnchant(session);
                if (enchant == null && prizes != null) {
                    enchant = prizes.rollEnchant();
                }
                GachaLevelBands.LevelRoll lr = bands.roll(rarity, false);
                level = lr.level();
                upside = lr.upside();
            }
            default -> throw new IllegalStateException("mode=" + mode);
        }
        GachaPrizePool.Prize prize = prizeBuilder.build(material, enchant, level);
        return session.withResult(
                level,
                upside,
                prize.materialName(),
                prize.enchantLabel(),
                prize.enchantKey(),
                prize.stack(),
                true);
    }

    private static Enchantment resolveSessionEnchant(GachaSessionStore.Session session) {
        ItemStack prize = session.prize();
        if (prize != null && prize.hasItemMeta() && !prize.getItemMeta().getEnchants().isEmpty()) {
            return prize.getItemMeta().getEnchants().keySet().iterator().next();
        }
        return null;
    }

    private void tryGrantFreeSpin(Player player, GachaSessionStore.Session finished) {
        if (finished.freeSpin()) {
            return; // no chain free-spins
        }
        double chance = freeSpinChancePercent();
        if (chance <= 0.0 || !player.isOnline()) {
            return;
        }
        if (ThreadLocalRandom.current().nextDouble() * 100.0 >= chance) {
            return;
        }
        Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(finished.ticketRarity());
        if (rarity.isEmpty()) {
            return;
        }
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            if (sessions.get(player.getUniqueId()) != null) {
                                return;
                            }
                            if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
                                player.sendMessage("§6幸運の無料ガチャが発生したけど、空きスロットがないためスキップ");
                                return;
                            }
                            GachaFx.freeSpin(player);
                            player.sendMessage("§6✦ 幸運！チケットなしでもう1回まわす！");
                            player.showTitle(
                                    Title.title(
                                            Component.text("無料スピン！", NamedTextColor.GOLD),
                                            Component.text("チケット消費なし", NamedTextColor.YELLOW)));
                            beginSession(player, rarity.get(), true);
                        });
    }

    boolean beginSession(Player player, GachaTicketItems.Rarity ticketRarity, boolean freeSpin) {
        UUID playerId = player.getUniqueId();
        boolean force = pity.shouldForceUpside(playerId, ticketRarity);
        GachaLevelBands.LevelRoll levelRoll = bands.roll(ticketRarity, force);
        var material = prizes == null ? Material.DIAMOND_SWORD : prizes.rollItem();
        var enchant = prizes == null ? null : prizes.rollEnchant();
        GachaPrizePool.Prize prize = prizeBuilder.build(material, enchant, levelRoll.level());
        GachaSessionStore.Session session =
                new GachaSessionStore.Session(
                        playerId,
                        ticketRarity.name(),
                        levelRoll.level(),
                        levelRoll.upside(),
                        force && levelRoll.upside(),
                        prize.materialName(),
                        prize.enchantLabel(),
                        prize.enchantKey(),
                        prize.stack(),
                        System.currentTimeMillis(),
                        false,
                        false,
                        freeSpin);
        if (!sessions.put(session)) {
            return false;
        }
        pity.afterRoll(playerId, ticketRarity, levelRoll.upside());
        if (LifeNotes.rareTicket(ticketRarity)) {
            LifeNotes.rarePull(playerId, player.getName());
        }
        if (!player.isOnline()) {
            plugin.getLogger()
                    .info(
                            "gacha session stored offline player="
                                    + playerId
                                    + " rarity="
                                    + ticketRarity.name());
            return true;
        }
        if (plugin.getConfig().getBoolean("reel-gui-enabled", true) && reelGui != null) {
            reelGui.open(player, session);
        } else {
            finalizeSession(player);
        }
        return true;
    }

    private void settleCoinPull(
            Player player,
            CurrencyService currency,
            ControlContext ctx,
            long cost,
            Held held,
            Throwable err) {
        UUID playerId = player.getUniqueId();
        if (err != null || held == null || !held.ok) {
            coinPullInFlight.remove(playerId);
            if (player.isOnline()) {
                player.sendMessage(
                        "ガチャ失敗: "
                                + (err != null
                                        ? err.getMessage()
                                        : held == null ? "?" : held.message));
            }
            return;
        }
        currency
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(
                                new IdempotencyKey("gacha-cap-" + held.holdOp.value()),
                                held.holdOp,
                                ctx))
                .whenComplete(
                        (cap, capErr) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    try {
                                                        if (capErr != null
                                                                || cap == null
                                                                || cap.errorCode()
                                                                        != FuguErrorCode.OK) {
                                                            releaseQuiet(
                                                                    currency,
                                                                    ctx,
                                                                    held.holdOp,
                                                                    "gacha-rel-"
                                                                            + held.holdOp.value());
                                                            if (player.isOnline()) {
                                                                player.sendMessage(
                                                                        "ガチャ失敗: 支払い確定に失敗");
                                                            }
                                                            return;
                                                        }
                                                        if (!beginSession(player, held.ticketRarity, false)) {
                                                            plugin.getLogger()
                                                                    .severe(
                                                                            "sessions.yml save failed after coin capture player="
                                                                                    + playerId
                                                                                    + " op="
                                                                                    + held.holdOp.value());
                                                            enqueueAndAttemptRefund(
                                                                    currency,
                                                                    ctx,
                                                                    "gacha-pull-refund-"
                                                                            + held.holdOp.value(),
                                                                    playerId,
                                                                    cost,
                                                                    "gacha_pull_save_failed");
                                                            if (player.isOnline()) {
                                                                player.sendMessage(
                                                                        "§cガチャ結果の保存に失敗したため返金処理を行います");
                                                            }
                                                        }
                                                    } finally {
                                                        coinPullInFlight.remove(playerId);
                                                    }
                                                }));
    }

    private void releaseQuiet(
            CurrencyService currency, ControlContext ctx, OperationId holdOp, String idem) {
        try {
            currency.releaseHoldAsync(
                    new CurrencyService.ReleaseRequest(new IdempotencyKey(idem), holdOp, ctx));
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("gacha release failed " + idem + ": " + ex.getMessage());
        }
    }

    private void releaseIntentHold(
            CurrencyService currency, ControlContext ctx, OperationId holdOp, String releaseKey) {
        try {
            currency.releaseHoldAsync(
                            new CurrencyService.ReleaseRequest(
                                    new IdempotencyKey(releaseKey), holdOp, ctx))
                    .whenComplete(
                            (rel, relErr) -> {
                                if (relErr == null
                                        && rel != null
                                        && rel.errorCode() == FuguErrorCode.OK) {
                                    compensations.removeRerollIntent(holdOp.value());
                                }
                            });
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("gacha release failed " + releaseKey + ": " + ex.getMessage());
        }
    }

    void refundReroll(
            CurrencyService currency,
            ControlContext ctx,
            UUID playerId,
            long cost,
            OperationId op) {
        if (cost <= 0L || op == null) {
            compensations.removeRerollIntent(op == null ? null : op.value());
            return;
        }
        String refundKey = "gacha-reroll-refund-" + op.value();
        GachaCompensationStore.RefundEntry entry =
                new GachaCompensationStore.RefundEntry(
                        refundKey, playerId, cost, "gacha_reroll_refund", System.currentTimeMillis());
        if (!compensations.promoteRerollIntentToRefund(op.value(), entry)) {
            plugin.getLogger()
                    .severe("pending-compensations.yml save failed for " + refundKey);
        }
        if (currency != null && ctx != null) {
            attemptRefund(currency, ctx, entry);
        }
    }

    private void enqueueAndAttemptRefund(
            CurrencyService currency,
            ControlContext ctx,
            String idempotencyKey,
            UUID playerId,
            long cost,
            String reason) {
        if (cost <= 0L) {
            return;
        }
        GachaCompensationStore.RefundEntry entry =
                new GachaCompensationStore.RefundEntry(
                        idempotencyKey, playerId, cost, reason, System.currentTimeMillis());
        if (!compensations.enqueueRefund(entry)) {
            plugin.getLogger()
                    .severe("pending-compensations.yml save failed for " + idempotencyKey);
        }
        if (currency != null && ctx != null) {
            attemptRefund(currency, ctx, entry);
        }
    }

    void retryPendingCompensations() {
        if (compensations.allRefunds().isEmpty() && compensations.allRerollIntents().isEmpty()) {
            return;
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return;
        }
        Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
        if (ctxOpt.isEmpty()) {
            return;
        }
        retryPendingCompensations(currencyRsp.getProvider(), ctxOpt.get());
    }

    CompletableFuture<Integer> retryPendingCompensations(
            CurrencyService currency, ControlContext ctx) {
        if (currency == null || ctx == null) {
            return CompletableFuture.completedFuture(0);
        }
        CompletableFuture<Integer> intentsFuture = recoverPendingRerollIntents(currency, ctx);
        return intentsFuture.thenCompose(
                ignored -> {
                    List<GachaCompensationStore.RefundEntry> entries = compensations.allRefunds();
                    if (entries.isEmpty()) {
                        return CompletableFuture.completedFuture(0);
                    }
                    List<CompletableFuture<Boolean>> futures = new ArrayList<>();
                    for (GachaCompensationStore.RefundEntry entry : entries) {
                        futures.add(attemptRefund(currency, ctx, entry));
                    }
                    return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                            .thenApply(
                                    done -> {
                                        int ok = 0;
                                        for (CompletableFuture<Boolean> f : futures) {
                                            if (Boolean.TRUE.equals(f.join())) {
                                                ok++;
                                            }
                                        }
                                        return ok;
                                    });
                });
    }

    CompletableFuture<Integer> recoverPendingRerollIntents(
            CurrencyService currency, ControlContext ctx) {
        List<GachaCompensationStore.RerollIntent> intents = compensations.allRerollIntents();
        if (intents.isEmpty() || currency == null || ctx == null) {
            return CompletableFuture.completedFuture(0);
        }
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (GachaCompensationStore.RerollIntent intent : intents) {
            if (!intentRecoveryInFlight.add(intent.operationId())) {
                continue;
            }
            GachaSessionStore.Session current = sessions.get(intent.playerId());
            if (current != null
                    && current.createdAtMs() == intent.sessionCreatedAtMs()
                    && current.rerollUsed()) {
                compensations.removeRerollIntent(intent.operationId());
                intentRecoveryInFlight.remove(intent.operationId());
                futures.add(CompletableFuture.completedFuture(true));
                continue;
            }
            CompletableFuture<Boolean> f;
            try {
                f = currency.releaseHoldAsync(
                                new CurrencyService.ReleaseRequest(
                                        new IdempotencyKey(intent.releaseIdemKey()),
                                        new OperationId(intent.operationId()),
                                        ctx))
                        .handle(
                                (res, err) -> {
                                    intentRecoveryInFlight.remove(intent.operationId());
                                    if (err != null || res == null) {
                                        return false;
                                    }
                                    if (res.errorCode() == FuguErrorCode.OK) {
                                        compensations.removeRerollIntent(intent.operationId());
                                        return true;
                                    }
                                    if (res.errorCode() == FuguErrorCode.NOT_FOUND) {
                                        compensations.removeRerollIntent(intent.operationId());
                                        return true;
                                    }
                                    if (res.errorCode() == FuguErrorCode.VALIDATION_FAILED
                                            || res.errorCode() == FuguErrorCode.IDEMPOTENCY_CONFLICT) {
                                        GachaCompensationStore.RefundEntry refund =
                                                new GachaCompensationStore.RefundEntry(
                                                        intent.refundIdemKey(),
                                                        intent.playerId(),
                                                        intent.costMinor(),
                                                        "gacha_reroll_refund",
                                                        System.currentTimeMillis());
                                        compensations.promoteRerollIntentToRefund(
                                                intent.operationId(), refund);
                                        return true;
                                    }
                                    return false;
                                });
            } catch (RuntimeException ex) {
                intentRecoveryInFlight.remove(intent.operationId());
                f = CompletableFuture.completedFuture(false);
            }
            futures.add(f);
        }
        if (futures.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(
                        ignored -> {
                            int recovered = 0;
                            for (CompletableFuture<Boolean> f : futures) {
                                if (Boolean.TRUE.equals(f.join())) {
                                    recovered++;
                                }
                            }
                            return recovered;
                        });
    }

    private CompletableFuture<Boolean> attemptRefund(
            CurrencyService currency,
            ControlContext ctx,
            GachaCompensationStore.RefundEntry entry) {
        if (entry == null || entry.amountMinor() <= 0L) {
            return CompletableFuture.completedFuture(true);
        }
        if (!refundInFlight.add(entry.idempotencyKey())) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            return currency
                    .transferAsync(
                            new CurrencyService.TransferRequest(
                                    new IdempotencyKey(entry.idempotencyKey()),
                                    new PlayerId(treasury.toString()),
                                    new PlayerId(entry.playerId().toString()),
                                    Money.ofMinor(currencyId, entry.amountMinor()),
                                    ctx,
                                    entry.reason()))
                    .handle(
                            (result, err) -> {
                                refundInFlight.remove(entry.idempotencyKey());
                                if (err == null
                                        && result != null
                                        && result.errorCode() == FuguErrorCode.OK) {
                                    compensations.removeRefund(entry.idempotencyKey());
                                    plugin.getLogger()
                                            .info(
                                                    "gacha refund succeeded key="
                                                            + entry.idempotencyKey()
                                                            + " replay="
                                                            + result.replay());
                                    return true;
                                }
                                String detail =
                                        err != null
                                                ? err.getMessage()
                                                : (result == null ? "null" : result.errorCode().name());
                                plugin.getLogger()
                                        .warning(
                                                "gacha refund failed (will retry) key="
                                                        + entry.idempotencyKey()
                                                        + " "
                                                        + detail);
                                return false;
                            });
        } catch (RuntimeException ex) {
            refundInFlight.remove(entry.idempotencyKey());
            plugin.getLogger()
                    .warning(
                            "gacha refund threw (will retry) key="
                                    + entry.idempotencyKey()
                                    + " "
                                    + ex.getMessage());
            return CompletableFuture.completedFuture(false);
        }
    }

    private void announce(Player player, GachaSessionStore.Session session) {
        String pityTag = session.pityForced() ? "/天井" : "";
        String freeTag = session.freeSpin() ? "/無料" : "";
        String band = session.upside() ? "上振れ" : "主帯";
        Component mat = GachaJaNames.materialFromName(session.materialName());
        Component ench = enchantComponent(session);
        player.sendMessage(
                Component.text(
                                "チケット "
                                        + GachaJaNames.ticketRarity(session.ticketRarity())
                                        + " → Lv"
                                        + session.level()
                                        + "（"
                                        + band
                                        + "）"
                                        + pityTag
                                        + freeTag
                                        + " → ")
                        .append(mat)
                        .append(Component.text(" + "))
                        .append(ench)
                        .append(Component.text(" " + session.level())));
        // Title / actionbar: アイテム · エンチャント
        player.sendActionBar(
                mat.append(Component.text(" · ")).append(ench).append(Component.text(" " + session.level())));
        player.showTitle(
                Title.title(
                        Component.text("Lv" + session.level()),
                        mat.append(Component.text(" · ")).append(ench)));
    }

    private static Component enchantComponent(GachaSessionStore.Session session) {
        ItemStack prize = session.prize();
        if (prize != null && prize.hasItemMeta()) {
            var enchants = prize.getItemMeta().getEnchants();
            if (!enchants.isEmpty()) {
                return GachaJaNames.enchant(enchants.keySet().iterator().next());
            }
        }
        String key = session.enchantLabel();
        if (key != null && !key.isBlank()) {
            String translationKey =
                    "enchantment.minecraft." + key.toLowerCase().replace(' ', '_');
            return Component.text(JaLang.translateOr(translationKey, key));
        }
        return Component.text("?");
    }

    private static Optional<ControlContext> activeContext(ControlPlaneService control) {
        ControlPlaneService.StatusResult status = control.status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return status.adoptedContext();
    }

    private static boolean consumeOneTicket(Player player, EquipmentSlot hand) {
        ItemStack stack = player.getInventory().getItem(hand);
        if (GachaTicketPdc.readRarityName(stack).isEmpty()) {
            return false;
        }
        int amount = stack.getAmount();
        if (amount <= 1) {
            player.getInventory().setItem(hand, null);
        } else {
            stack.setAmount(amount - 1);
            player.getInventory().setItem(hand, stack);
        }
        return true;
    }

    static String currentPeriodId() {
        ZonedDateTime z = ZonedDateTime.now(TOKYO);
        LocalDate d = z.toLocalDate();
        if (z.toLocalTime().isBefore(LocalTime.of(2, 0))) {
            d = d.minusDays(1);
        }
        return d.toString();
    }

    private record Held(
            boolean ok, String message, OperationId holdOp, GachaTicketItems.Rarity ticketRarity) {
        static Held ok(OperationId holdOp, GachaTicketItems.Rarity ticketRarity) {
            return new Held(true, null, holdOp, ticketRarity);
        }

        static Held fail(String msg) {
            return new Held(false, msg, null, null);
        }
    }

    private record ShopCaptureResult(boolean ok, OperationId opId, boolean replay) {
        static ShopCaptureResult ok(OperationId opId, boolean replay) {
            return new ShopCaptureResult(true, opId, replay);
        }

        static ShopCaptureResult failed() {
            return new ShopCaptureResult(false, null, false);
        }
    }
}
