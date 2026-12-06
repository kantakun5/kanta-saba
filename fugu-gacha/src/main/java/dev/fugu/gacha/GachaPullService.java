package dev.fugu.gacha;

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
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Coin / ticket pull: D-028 level + D-027 reel + D-031 prize. */
public final class GachaPullService implements GachaTicketShopService {
    public static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    public static final long TICKET_SHOP_COST_MINOR = 10_000L;
    public static final int TICKET_SHOP_DAILY_CAP = 5;
    public static final int MAX_MULTI_OPEN = 10;
    public static final List<GachaTicketItems.Rarity> RARITY_LADDER =
            List.of(
                    GachaTicketItems.Rarity.DIRT,
                    GachaTicketItems.Rarity.POTETO,
                    GachaTicketItems.Rarity.COMMON,
                    GachaTicketItems.Rarity.UNCOMMON,
                    GachaTicketItems.Rarity.RARE,
                    GachaTicketItems.Rarity.EPIC,
                    GachaTicketItems.Rarity.ULTIMATE,
                    GachaTicketItems.Rarity.LEGENDARY,
                    GachaTicketItems.Rarity.GODLIKE,
                    GachaTicketItems.Rarity.MORIMORI,
                    GachaTicketItems.Rarity.GOKUJO);
    static final AccountId SINK_ACCOUNT = new AccountId("system:sink");
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    public record BatchPullResult(
            boolean success,
            String notice,
            GachaTicketItems.Rarity rarity,
            int requestedCount,
            int openedCount,
            String showcaseTier,
            boolean fakeoutUpgrade,
            boolean pityTriggered,
            boolean freeSpinTriggered,
            List<String> reelStripMaterials,
            List<GachaWireCodec.PullOutcome> outcomes) {
        public BatchPullResult {
            notice = notice == null ? "" : notice;
            showcaseTier = showcaseTier == null || showcaseTier.isBlank() ? "COMMON" : showcaseTier;
            reelStripMaterials =
                    reelStripMaterials == null ? List.of() : List.copyOf(reelStripMaterials);
            outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
        }

        public static BatchPullResult failure(GachaTicketItems.Rarity rarity, String notice) {
            return new BatchPullResult(
                    false,
                    notice == null ? "" : notice,
                    rarity,
                    0,
                    0,
                    "COMMON",
                    false,
                    false,
                    false,
                    List.of(),
                    List.of());
        }
    }

    private record GokujoResolution(boolean hit, String prizeLabel, String claimId) {}

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;
    private final GachaLevelBands bands;
    private final GachaPityStore pity;
    private final GachaPrizePool prizes;
    private final GachaPendingStore pending;
    private final GachaTicketShopStore shop;
    private final GachaSessionStore sessions;
    private final GachaRerollCosts rerollCosts;
    private final GokujoPrizePool gokujoPrizes;
    private final GokujoWinStore gokujoWins;
    private final PurchaseGuard ticketPurchases = new PurchaseGuard();
    private final GachaPlayerGate playerGate = new GachaPlayerGate();
    private final Set<TrackedOp> inFlightOps = ConcurrentHashMap.newKeySet();
    private final ExecutorService shutdownMailExecutor =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "fugu-gacha-mail");
                        t.setDaemon(true);
                        return t;
                    });
    private GachaReelGui reelGui;

    public GachaPullService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.bands = GachaLevelBands.fromConfig(plugin.getConfig());
        this.pity =
                new GachaPityStore(
                        plugin.getDataFolder(),
                        plugin.getLogger(),
                        plugin.getConfig()
                                .getInt("pity-threshold", GachaLevelBands.DEFAULT_PITY_THRESHOLD));
        this.prizes = GachaPrizePool.createDefault();
        this.pending = new GachaPendingStore(plugin.getDataFolder(), plugin.getLogger());
        this.shop = new GachaTicketShopStore(plugin.getDataFolder(), plugin.getLogger());
        this.sessions = new GachaSessionStore(plugin.getDataFolder(), plugin.getLogger());
        this.rerollCosts = GachaRerollCosts.fromConfig(plugin.getConfig());
        this.gokujoPrizes = GokujoPrizePool.fromConfig(plugin.getConfig());
        this.gokujoWins = new GokujoWinStore(plugin.getDataFolder(), plugin.getLogger());
        plugin.getLogger()
                .info(
                        "gacha prize pool items="
                                + prizes.itemCount()
                                + " enchants="
                                + prizes.enchantCount()
                                + " sessions="
                                + sessions.size()
                                + " gokujoWin%="
                                + gokujoPrizes.winChancePercent());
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

    public boolean isRerolling(UUID playerId) {
        return playerGate.isRerolling(playerId);
    }

    public boolean isBusy(UUID playerId) {
        return playerGate.isBusy(playerId) || ticketPurchases.active(playerId);
    }

    public int currencyScale() {
        return plugin.getConfig().getInt("currency-scale", 2);
    }

    public void deliverOrPending(Player player, ItemStack stack) {
        if (player == null || stack == null || stack.getType().isAir()) {
            return;
        }
        deliverItem(player, player.getUniqueId(), stack, resolveItemId(stack), "gacha-item");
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
        deliverItem(
                player,
                player.getUniqueId(),
                GachaTicketItems.create(rarity, amount),
                rarity.itemId(),
                "gacha-ticket");
        LifeNotes.ticket(player.getUniqueId(), player.getName(), rarity);
        if (fanfare) {
            GachaFx.ticketAcquired(player, rarity, plugin);
        }
    }

    public void shutdown() {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(3L);
        for (TrackedOp op : List.copyOf(inFlightOps)) {
            long remainMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
            try {
                CurrencyService.PostingResult result = op.future.get(remainMs, TimeUnit.MILLISECONDS);
                if (op.handled.compareAndSet(false, true) && isSinkChargeOk(result, null)) {
                    op.onShutdownMain.accept(result);
                }
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "gacha shutdown async await failed", ex);
            } finally {
                inFlightOps.remove(op);
            }
        }
        shutdownMailExecutor.shutdown();
        try {
            if (!shutdownMailExecutor.awaitTermination(2L, TimeUnit.SECONDS)) {
                shutdownMailExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            shutdownMailExecutor.shutdownNow();
        }
        shop.save();
        pity.save();
    }

    /** Deliver tickets to Core mailbox (/fugu claim) or pending store when player cannot receive live. */
    public void deliverTicketToMail(
            UUID playerId,
            String playerName,
            GachaTicketItems.Rarity rarity,
            int amount,
            String idem) {
        if (playerId == null || rarity == null || amount < 1) {
            return;
        }
        Player online = Bukkit.isPrimaryThread() ? Bukkit.getPlayer(playerId) : null;
        enqueueMailOrPending(
                online,
                playerId,
                GachaTicketItems.create(rarity, amount),
                rarity.itemId(),
                idem);
        LifeNotes.ticket(playerId, playerName == null ? "" : playerName, rarity);
    }

    private void deliverItem(
            Player player, UUID playerId, ItemStack stack, String itemId, String idemPrefix) {
        if (stack == null || stack.getType().isAir() || playerId == null) {
            return;
        }
        if (player != null && player.isOnline() && InventoryFit.canFit(player.getInventory(), stack)) {
            var leftover = player.getInventory().addItem(stack);
            if (leftover.isEmpty()) {
                return;
            }
            for (ItemStack rest : leftover.values()) {
                enqueueMailOrPending(
                        player, playerId, rest, itemId, idemPrefix + "-" + UUID.randomUUID());
            }
            return;
        }
        enqueueMailOrPending(player, playerId, stack, itemId, idemPrefix + "-" + UUID.randomUUID());
    }

    private void enqueueMailOrPending(
            Player player, UUID playerId, ItemStack stack, String itemId, String idem) {
        if (tryEnqueueCoreMail(playerId, stack, itemId, idem)) {
            if (player != null && player.isOnline()) {
                player.sendMessage("§eインベントリ満杯§r — 郵便（/fugu claim）に送りました");
            }
            return;
        }
        pending.enqueue(playerId, stack);
        if (player != null && player.isOnline()) {
            int n = pending.size(playerId);
            if (n > 0) {
                player.sendMessage("§eインベントリ満杯§r — 未受取 " + n + " 件 → /gacha claim");
            }
        }
    }

    private boolean tryEnqueueCoreMail(UUID playerId, ItemStack stack, String itemId, String idem) {
        if (!Bukkit.isPrimaryThread()) {
            return false;
        }
        RegisteredServiceProvider<OperationService> opRsp =
                Bukkit.getServicesManager().getRegistration(OperationService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (opRsp == null || controlRsp == null) {
            return false;
        }
        Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
        if (ctxOpt.isEmpty()) {
            return false;
        }
        String payload = buildItemMailPayload(itemId, stack.getAmount(), stack.serializeAsBytes());
        return tryEnqueuePreparedMail(
                opRsp.getProvider(),
                ctxOpt.get(),
                currencyId,
                playerId,
                payload,
                idem,
                plugin.getLogger());
    }

    static boolean tryEnqueuePreparedMail(
            OperationService opService,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID playerId,
            String payload,
            String idem,
            Logger logger) {
        if (opService == null || ctx == null || payload == null) {
            return false;
        }
        try {
            OperationService.OperationResult result =
                    opService.executeReward(
                            new OperationService.RewardOperationRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    Money.ofMinor(currencyId, 0L),
                                    "item",
                                    payload,
                                    ctx));
            return result != null && result.errorCode() == FuguErrorCode.OK;
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "gacha core mailbox enqueue failed player=" + playerId,
                        ex);
            }
            return false;
        }
    }

    static String buildItemMailPayload(String itemId, int count, byte[] serializedBytes) {
        String safeId =
                itemId == null || itemId.isBlank()
                        ? "fugu:gacha_item"
                        : itemId.replace("\\", "").replace("\"", "");
        String encoded = Base64.getEncoder().encodeToString(serializedBytes);
        return "{\"id\":\""
                + safeId
                + "\",\"count\":"
                + Math.max(1, count)
                + ",\"item_b64\":\""
                + encoded
                + "\"}";
    }

    private static String resolveItemId(ItemStack stack) {
        Optional<GachaTicketItems.Rarity> rarity =
                GachaTicketPdc.readRarityName(stack).flatMap(GachaTicketItems.Rarity::parse);
        if (rarity.isPresent()) {
            return rarity.get().itemId();
        }
        return "fugu:" + stack.getType().name().toLowerCase(Locale.ROOT);
    }

    static boolean isSinkChargeOk(CurrencyService.PostingResult result, Throwable err) {
        return err == null && result != null && result.errorCode() == FuguErrorCode.OK;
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
            long cost = TICKET_SHOP_COST_MINOR * amount;
            String idem = "gacha-shop-" + playerId + "-" + period + "-" + UUID.randomUUID();
            ItemStack tickets = GachaTicketItems.create(GachaTicketItems.Rarity.COMMON, amount);
            String mailPayload =
                    buildItemMailPayload(
                            GachaTicketItems.Rarity.COMMON.itemId(),
                            tickets.getAmount(),
                            tickets.serializeAsBytes());
            RegisteredServiceProvider<OperationService> opRsp =
                    Bukkit.getServicesManager().getRegistration(OperationService.class);
            OperationService opService = opRsp == null ? null : opRsp.getProvider();
            CompletableFuture<CurrencyService.PostingResult> chargeFuture =
                    currencyRsp
                            .getProvider()
                            .postSinkChargeAsync(
                                    new CurrencyService.PostingRequest(
                                            new IdempotencyKey(idem),
                                            new PlayerId(playerId.toString()),
                                            SINK_ACCOUNT,
                                            Money.ofMinor(currencyId, cost),
                                            ctx,
                                            "gacha_ticket_shop"));
            TrackedOp op =
                    new TrackedOp(
                            chargeFuture,
                            res ->
                                    settleTicketPurchaseOffline(
                                            playerId,
                                            period,
                                            amount,
                                            tickets,
                                            mailPayload,
                                            opService,
                                            ctx));
            inFlightOps.add(op);
            chargeFuture.whenComplete(
                    (result, err) -> {
                        boolean scheduled =
                                runOnMain(
                                        () -> {
                                            inFlightOps.remove(op);
                                            if (!op.handled.compareAndSet(false, true)) {
                                                ticketPurchases.leave(playerId);
                                                return;
                                            }
                                            try {
                                                if (!isSinkChargeOk(result, err)) {
                                                    if (player.isOnline()) {
                                                        player.sendMessage("購入失敗（残高不足など）");
                                                    }
                                                    return;
                                                }
                                                shop.recordPurchase(playerId, period, amount);
                                                deliverItem(
                                                        player,
                                                        playerId,
                                                        tickets,
                                                        GachaTicketItems.Rarity.COMMON.itemId(),
                                                        "gacha-shop-item");
                                                if (player.isOnline()) {
                                                    player.sendMessage(
                                                            "§a"
                                                                    + GachaJaNames.ticketRarity(
                                                                            GachaTicketItems.Rarity
                                                                                    .COMMON)
                                                                    + "§rチケット×"
                                                                    + amount
                                                                    + " 購入（今日 "
                                                                    + shop.boughtToday(playerId, period)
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
                                        });
                        if (!scheduled) {
                            inFlightOps.remove(op);
                            ticketPurchases.leave(playerId);
                            if (op.handled.compareAndSet(false, true)
                                    && isSinkChargeOk(result, err)) {
                                dispatchOfflineShutdownTask(
                                        () ->
                                                settleTicketPurchaseOffline(
                                                        playerId,
                                                        period,
                                                        amount,
                                                        tickets,
                                                        mailPayload,
                                                        opService,
                                                        ctx),
                                        () -> {
                                            shop.recordPurchase(playerId, period, amount);
                                            pending.enqueue(playerId, tickets);
                                        });
                            }
                        }
                    });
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

    public String currentShopPeriod() {
        return currentPeriodId();
    }

    public int boughtInPeriod(UUID playerId, String period) {
        return shop.boughtToday(playerId, period == null ? currentPeriodId() : period);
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

    public void pullCommon(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!playerGate.tryBeginPull(playerId)) {
            player.sendMessage("§eガチャ処理中です§r — 少し待ってからもう一度");
            return;
        }
        boolean handedOff = false;
        try {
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
            if (sessions.get(playerId) != null) {
                player.sendMessage("未完了のガチャがあります — /gacha resume");
                return;
            }
            if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
                player.sendMessage("§cインベントリに空きがありません（開封には空きスロットが必要）");
                return;
            }
            ControlContext ctx = ctxOpt.get();
            CurrencyService currency = currencyRsp.getProvider();
            String playerName = player.getName();
            String idem = "gacha-common-" + playerId + "-" + UUID.randomUUID();
            player.sendMessage("ガチャ抽選中…");
            CompletableFuture<CurrencyService.PostingResult> chargeFuture =
                    currency.postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    SINK_ACCOUNT,
                                    Money.ofMinor(currencyId, cost),
                                    ctx,
                                    "gacha_common"));
            TrackedOp op =
                    new TrackedOp(
                            chargeFuture, res -> settlePullOffline(playerId, playerName, res));
            inFlightOps.add(op);
            chargeFuture.whenComplete(
                    (result, err) -> {
                        boolean scheduled =
                                runOnMain(
                                        () -> {
                                            inFlightOps.remove(op);
                                            if (!op.handled.compareAndSet(false, true)) {
                                                playerGate.endPull(playerId);
                                                return;
                                            }
                                            settleSinkPull(player, result, err);
                                        });
                        if (!scheduled) {
                            inFlightOps.remove(op);
                            playerGate.endPull(playerId);
                            if (op.handled.compareAndSet(false, true)
                                    && isSinkChargeOk(result, err)) {
                                dispatchOfflineShutdownTask(
                                        () -> settlePullOffline(playerId, playerName, result),
                                        () -> settlePullOffline(playerId, playerName, result));
                            }
                        }
                    });
            handedOff = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "gacha pull failed player=" + playerId, ex);
            player.sendMessage("ガチャ失敗（処理エラー）");
        } finally {
            if (!handedOff) {
                playerGate.endPull(playerId);
            }
        }
    }

    public void pullWithTicket(Player player, EquipmentSlot hand, String ticketRarityName) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!playerGate.tryBeginPull(playerId)) {
            player.sendMessage("§eガチャ処理中です§r — 少し待ってからもう一度");
            return;
        }
        try {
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
            if (sessions.get(playerId) != null) {
                player.sendMessage("未完了のガチャがあります — /gacha resume");
                return;
            }
            Optional<GachaTicketItems.Rarity> ticketRarity =
                    GachaTicketItems.Rarity.parse(ticketRarityName);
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
            beginSession(player, ticketRarity.get());
        } finally {
            playerGate.endPull(playerId);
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
        resolveGokujoPull(player);
    }

    private GokujoResolution resolveGokujoPull(Player player) {
        player.sendMessage("§c極上ガチャ§7を開封中…");
        boolean hit =
                plugin.getConfig().getBoolean("gokujo.debug-always-hit", false)
                        || gokujoPrizes.rollHit();
        if (!hit) {
            GachaFx.gokujoMiss(player, gokujoPrizes.winChanceLabel());
            plugin.getLogger().info("gokujo MISS player=" + player.getName());
            return new GokujoResolution(false, "", "");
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
            return new GokujoResolution(true, prize.label(), "");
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
        return new GokujoResolution(true, prize.label(), claim.claimId());
    }

    /**
     * Authoritative ticket batch open (1..10) guarded by {@code playerGate}.
     * Consumes real PDC-verified tickets of {@code rarity}, uses the exact same bands/pity/prize
     * pool and {@code fugu:gacha_prize} stamping, and safely delivers via {@code deliverOrPending}.
     */
    public void openTicketBatch(
            Player player,
            GachaTicketItems.Rarity rarity,
            int maxCount,
            Consumer<BatchPullResult> callback) {
        if (player == null) {
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, "プレイヤーが無効です"));
            return;
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            String msg = "クリエイティブではガチャチケットを使えません";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
            return;
        }
        if (rarity == null) {
            String msg = "不明なチケットレアです";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(null, msg));
            return;
        }
        if (!isMultiOpenAllowed(rarity, maxCount)) {
            String msg = "§c極上チケットはまとめて開封できません（1枚ずつ開封してください）";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!playerGate.tryBeginPull(playerId)) {
            String msg = "§eガチャ処理中です§r — 少し待ってからもう一度";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
            return;
        }
        BatchPullResult result;
        try {
            result = executeTicketBatchLocked(player, rarity, maxCount, callback == null);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "gacha batch open failed player=" + playerId, ex);
            String msg = "ガチャ失敗（処理エラー）";
            if (callback == null) {
                player.sendMessage(msg);
            }
            result = BatchPullResult.failure(rarity, msg);
        } finally {
            playerGate.endPull(playerId);
        }
        invokeBatchCallback(callback, result);
    }

    private BatchPullResult executeTicketBatchLocked(
            Player player, GachaTicketItems.Rarity rarity, int maxCount, boolean sendErrorsToChat) {
        UUID playerId = player.getUniqueId();
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (controlRsp == null) {
            String msg = "FuguCore が利用できません";
            if (sendErrorsToChat) player.sendMessage(msg);
            return BatchPullResult.failure(rarity, msg);
        }
        if (activeContext(controlRsp.getProvider()).isEmpty()) {
            String msg = "経済が有効ではありません";
            if (sendErrorsToChat) player.sendMessage(msg);
            return BatchPullResult.failure(rarity, msg);
        }
        if (sessions.get(playerId) != null) {
            String msg = "未完了のガチャがあります — /gacha resume";
            if (sendErrorsToChat) player.sendMessage(msg);
            return BatchPullResult.failure(rarity, msg);
        }
        if (rarity == GachaTicketItems.Rarity.GOKUJO) {
            int consumed = consumeTicketsFromInventory(player, GachaTicketItems.Rarity.GOKUJO, 1);
            if (consumed < 1) {
                String msg = "極上チケットが見つかりません";
                if (sendErrorsToChat) player.sendMessage(msg);
                return BatchPullResult.failure(rarity, msg);
            }
            GokujoResolution res = resolveGokujoPull(player);
            String tier = classifyOutcomeTier(GachaTicketItems.Rarity.GOKUJO, 0, false, res.hit());
            GachaWireCodec.PullOutcome outcome =
                    new GachaWireCodec.PullOutcome(
                            res.hit() ? Material.NETHER_STAR.name() : Material.PAPER.name(),
                            res.hit() ? res.prizeLabel() : "ハズレ",
                            "極上抽選",
                            0,
                            tier,
                            GachaTicketItems.Rarity.GOKUJO.name(),
                            false,
                            false,
                            res.hit(),
                            res.hit() ? res.prizeLabel() : "");
            String notice;
            if (res.hit() && (res.claimId() == null || res.claimId().isEmpty())) {
                notice = "景品の記録に失敗しました。管理者に連絡してください（チケット消費済）";
            } else if (res.hit()) {
                notice = "✦ 極上当選: " + res.prizeLabel();
            } else {
                notice = "極上ガチャ: ハズレ（" + gokujoPrizes.winChanceLabel() + "%の壁）";
            }
            return new BatchPullResult(
                    true,
                    notice,
                    GachaTicketItems.Rarity.GOKUJO,
                    1,
                    1,
                    tier,
                    res.hit(),
                    false,
                    false,
                    buildReelStrip(List.of(outcome)),
                    List.of(outcome));
        }
        if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
            String msg = "§cインベントリに空きがありません（開封には空きスロットが必要）";
            if (sendErrorsToChat) player.sendMessage(msg);
            return BatchPullResult.failure(rarity, msg);
        }
        int limit = clampBatchCount(maxCount);
        int consumed = consumeTicketsFromInventory(player, rarity, limit);
        if (consumed < 1) {
            String msg = "§c" + GachaJaNames.ticketRarity(rarity) + "§c チケットを持っていません";
            if (sendErrorsToChat) player.sendMessage(msg);
            return BatchPullResult.failure(rarity, msg);
        }
        return rollAndFinalizeBatch(player, rarity, limit, consumed, true);
    }

    /**
     * Companion-mode coin pull: identical atomic SINK charge ({@code postSinkChargeAsync}) +
     * authoritative {@code bands}/{@code pity}/{@code prizes} + {@code deliverOrPending}, pushing
     * the animated reveal directly to {@link GachaCompanionBridge} instead of vanilla chest GUI.
     */
    public void pullCommonForCompanion(Player player, Consumer<BatchPullResult> callback) {
        if (player == null) {
            invokeBatchCallback(
                    callback, BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, "プレイヤーが無効です"));
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!playerGate.tryBeginPull(playerId)) {
            invokeBatchCallback(
                    callback,
                    BatchPullResult.failure(
                            GachaTicketItems.Rarity.COMMON, "ガチャ処理中です — 少し待ってからもう一度"));
            return;
        }
        boolean handedOff = false;
        BatchPullResult syncFailure = null;
        try {
            long cost = pullCostMinor();
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                syncFailure =
                        BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, "FuguCore が利用できません");
                return;
            }
            Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
            if (ctxOpt.isEmpty()) {
                syncFailure =
                        BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, "経済が有効ではありません");
                return;
            }
            if (sessions.get(playerId) != null) {
                syncFailure =
                        BatchPullResult.failure(
                                GachaTicketItems.Rarity.COMMON, "未完了のガチャがあります — /gacha resume");
                return;
            }
            if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
                syncFailure =
                        BatchPullResult.failure(
                                GachaTicketItems.Rarity.COMMON, "インベントリに空きがありません（空きスロットが必要）");
                return;
            }
            ControlContext ctx = ctxOpt.get();
            CurrencyService currency = currencyRsp.getProvider();
            String playerName = player.getName();
            String idem = "gacha-common-" + playerId + "-" + UUID.randomUUID();
            CompletableFuture<CurrencyService.PostingResult> chargeFuture =
                    currency.postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    SINK_ACCOUNT,
                                    Money.ofMinor(currencyId, cost),
                                    ctx,
                                    "gacha_common"));
            TrackedOp op =
                    new TrackedOp(
                            chargeFuture, res -> settlePullOffline(playerId, playerName, res));
            inFlightOps.add(op);
            chargeFuture.whenComplete(
                    (result, err) -> {
                        boolean scheduled =
                                runOnMain(
                                        () -> {
                                            inFlightOps.remove(op);
                                            if (!op.handled.compareAndSet(false, true)) {
                                                playerGate.endPull(playerId);
                                                return;
                                            }
                                            BatchPullResult batchResult = null;
                                            try {
                                                if (!isSinkChargeOk(result, err)) {
                                                    String detail =
                                                            err != null
                                                                    ? err.getMessage()
                                                                    : result == null
                                                                            ? "null"
                                                                            : result.errorCode().name();
                                                    batchResult =
                                                            BatchPullResult.failure(
                                                                    GachaTicketItems.Rarity.COMMON,
                                                                    "コインガチャ失敗: " + detail);
                                                } else if (!player.isOnline()) {
                                                    settlePullOffline(playerId, playerName, result);
                                                } else if (sessions.get(playerId) != null) {
                                                    plugin.getLogger()
                                                            .warning(
                                                                    "gacha companion pull skipped due to existing session player="
                                                                            + playerId);
                                                    batchResult =
                                                            BatchPullResult.failure(
                                                                    GachaTicketItems.Rarity.COMMON,
                                                                    "未完了のガチャがあります — /gacha resume");
                                                } else {
                                                    batchResult =
                                                            rollAndFinalizeBatch(
                                                                    player,
                                                                    GachaTicketItems.Rarity.COMMON,
                                                                    1,
                                                                    1,
                                                                    true);
                                                }
                                            } catch (RuntimeException ex) {
                                                plugin.getLogger()
                                                        .log(
                                                                Level.WARNING,
                                                                "gacha companion pull failed player="
                                                                        + playerId,
                                                                ex);
                                                batchResult =
                                                        BatchPullResult.failure(
                                                                GachaTicketItems.Rarity.COMMON,
                                                                "ガチャ失敗（処理エラー）");
                                            } finally {
                                                playerGate.endPull(playerId);
                                            }
                                            if (batchResult != null && player.isOnline()) {
                                                invokeBatchCallback(callback, batchResult);
                                            }
                                        });
                        if (!scheduled) {
                            inFlightOps.remove(op);
                            playerGate.endPull(playerId);
                            if (op.handled.compareAndSet(false, true)
                                    && isSinkChargeOk(result, err)) {
                                dispatchOfflineShutdownTask(
                                        () -> settlePullOffline(playerId, playerName, result),
                                        () -> settlePullOffline(playerId, playerName, result));
                            }
                        }
                    });
            handedOff = true;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "gacha companion pull failed player=" + playerId, ex);
            syncFailure =
                    BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, "ガチャ失敗（処理エラー）");
        } finally {
            if (!handedOff) {
                playerGate.endPull(playerId);
            }
        }
        if (syncFailure != null) {
            invokeBatchCallback(callback, syncFailure);
        }
    }

    private BatchPullResult rollAndFinalizeBatch(
            Player player,
            GachaTicketItems.Rarity rarity,
            int requestedCount,
            int openedCount,
            boolean sendChatSummary) {
        List<GachaWireCodec.PullOutcome> outcomes = new ArrayList<>(openedCount + 1);
        boolean pityTriggered = false;
        boolean anyUpside = false;
        int maxLevel = 0;
        for (int i = 0; i < openedCount; i++) {
            RolledPrize rolled = rollAndDeliverOne(player, rarity, false);
            outcomes.add(rolled.outcome());
            if (rolled.outcome().pity()) pityTriggered = true;
            if (rolled.upside()) anyUpside = true;
            if (rolled.outcome().enchantLevel() > maxLevel) {
                maxLevel = rolled.outcome().enchantLevel();
            }
        }
        boolean freeSpinTriggered = false;
        double freeChance = freeSpinChancePercent();
        if (freeChance > 0.0
                && ThreadLocalRandom.current().nextDouble() * 100.0 < freeChance) {
            RolledPrize bonus = rollAndDeliverOne(player, rarity, true);
            outcomes.add(bonus.outcome());
            freeSpinTriggered = true;
            if (bonus.outcome().pity()) pityTriggered = true;
            if (bonus.upside()) anyUpside = true;
            if (bonus.outcome().enchantLevel() > maxLevel) {
                maxLevel = bonus.outcome().enchantLevel();
            }
        }
        String showcaseTier = highestShowcaseTier(outcomes);
        boolean fakeoutUpgrade =
                rollFakeoutUpgrade(
                        showcaseTier,
                        maxLevel,
                        pityTriggered,
                        false,
                        ThreadLocalRandom.current().nextDouble());
        List<String> reelStrip = buildReelStrip(outcomes);
        if (player.isOnline()) {
            GachaFx.reveal(player, anyUpside || pityTriggered || fakeoutUpgrade);
            if (freeSpinTriggered) {
                GachaFx.freeSpin(player);
            }
            if (sendChatSummary) {
                sendBatchSummaryChat(player, rarity, openedCount, outcomes, fakeoutUpgrade, freeSpinTriggered);
            }
        }
        GachaWireCodec.PullOutcome best = bestOutcome(outcomes);
        String notice =
                openedCount > 1
                        ? stripLegacyFormatting(rarity.rarityLabel())
                                + " ×" + openedCount + " 開封完了！最高: "
                                + best.itemNameJa()
                                + " (" + best.enchantNameJa() + " Lv" + best.enchantLevel() + ")"
                                + (freeSpinTriggered ? " + 無料スピン！" : "")
                        : best.itemNameJa()
                                + " · "
                                + best.enchantNameJa()
                                + " Lv" + best.enchantLevel()
                                + (pityTriggered ? " [天井]" : "")
                                + (freeSpinTriggered ? " + 無料スピン！" : "");
        return new BatchPullResult(
                true,
                notice,
                rarity,
                requestedCount,
                openedCount,
                showcaseTier,
                fakeoutUpgrade,
                pityTriggered,
                freeSpinTriggered,
                reelStrip,
                outcomes);
    }

    private record RolledPrize(GachaWireCodec.PullOutcome outcome, boolean upside) {}

    private RolledPrize rollAndDeliverOne(
            Player player, GachaTicketItems.Rarity rarity, boolean freeSpin) {
        UUID playerId = player.getUniqueId();
        boolean force = pity.shouldForceUpside(playerId, rarity);
        GachaLevelBands.LevelRoll levelRoll = bands.roll(rarity, force);
        Material material = prizes.rollItem();
        Enchantment enchant = prizes.rollEnchant();
        GachaPrizePool.Prize prize = prizes.buildPrize(material, enchant, levelRoll.level());
        ItemStack stack = prize.stack();
        GachaSessionStore.ensureGachaPrizeTag(stack);
        pity.afterRoll(playerId, rarity, levelRoll.upside());
        if (LifeNotes.rareTicket(rarity)) {
            LifeNotes.rarePull(playerId, player.getName());
        }
        deliverOrPending(player, stack);
        boolean pityHit = force && levelRoll.upside();
        String itemNameJa = PLAIN.serialize(GachaJaNames.material(material));
        String enchantNameJa = PLAIN.serialize(GachaJaNames.enchant(enchant));
        String tier = classifyOutcomeTier(rarity, levelRoll.level(), levelRoll.upside(), false);
        GachaWireCodec.PullOutcome outcome =
                new GachaWireCodec.PullOutcome(
                        prize.materialName(),
                        itemNameJa,
                        enchantNameJa,
                        levelRoll.level(),
                        tier,
                        rarity.name(),
                        pityHit,
                        freeSpin,
                        false,
                        "");
        return new RolledPrize(outcome, levelRoll.upside());
    }

    private void sendBatchSummaryChat(
            Player player,
            GachaTicketItems.Rarity rarity,
            int openedCount,
            List<GachaWireCodec.PullOutcome> outcomes,
            boolean fakeoutUpgrade,
            boolean freeSpinTriggered) {
        if (outcomes.isEmpty()) {
            return;
        }
        if (outcomes.size() == 1) {
            GachaWireCodec.PullOutcome o = outcomes.get(0);
            String tags = (o.pity() ? " §6[天井]" : "") + (o.freeSpin() ? " §e[無料]" : "");
            player.sendMessage(
                    "§d✦ ガチャ §r"
                            + GachaJaNames.ticketRarity(rarity)
                            + "§7 → §f"
                            + o.itemNameJa()
                            + " §7+ §b"
                            + o.enchantNameJa()
                            + " Lv"
                            + o.enchantLevel()
                            + tags);
            return;
        }
        String promo = fakeoutUpgrade ? " §6✦昇格演出!" : "";
        String free = freeSpinTriggered ? " §e+無料スピン!" : "";
        player.sendMessage(
                "§d✦ まとめ開封 §r"
                        + GachaJaNames.ticketRarity(rarity)
                        + "§f ×" + openedCount + "連"
                        + promo
                        + free);
        for (int i = 0; i < outcomes.size(); i++) {
            GachaWireCodec.PullOutcome o = outcomes.get(i);
            String tierColor =
                    switch (o.tier()) {
                        case "GOKUJO" -> "§c§l";
                        case "MYTHIC" -> "§d§l";
                        case "LEGENDARY" -> "§6";
                        case "EPIC" -> "§5";
                        case "RARE" -> "§b";
                        case "UNCOMMON" -> "§a";
                        default -> "§7";
                    };
            String tags = (o.pity() ? " §6[天井]" : "") + (o.freeSpin() ? " §e[無料]" : "");
            player.sendMessage(
                    "  §8#" + (i + 1) + " "
                            + tierColor + "[" + o.tier() + "] §f"
                            + o.itemNameJa()
                            + " §7· §b"
                            + o.enchantNameJa()
                            + " Lv" + o.enchantLevel()
                            + tags);
        }
    }

    private List<String> buildReelStrip(List<GachaWireCodec.PullOutcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return List.of();
        }
        List<String> strip = new ArrayList<>(GachaWireCodec.MAX_REEL_STRIP);
        for (int i = 0; i < GachaWireCodec.MAX_REEL_STRIP; i++) {
            strip.add(prizes.rollItem().name());
        }
        GachaWireCodec.PullOutcome best = bestOutcome(outcomes);
        if (best != null && !best.material().isBlank()) {
            strip.set(12, best.material());
        }
        return List.copyOf(strip);
    }

    private static void invokeBatchCallback(
            Consumer<BatchPullResult> callback, BatchPullResult result) {
        if (callback != null && result != null) {
            callback.accept(result);
        }
    }

    public int countHeldTickets(Player player, GachaTicketItems.Rarity rarity) {
        if (player == null || rarity == null) {
            return 0;
        }
        return countAllHeldTickets(player).getOrDefault(rarity, 0);
    }

    public Map<GachaTicketItems.Rarity, Integer> countAllHeldTickets(Player player) {
        EnumMap<GachaTicketItems.Rarity, Integer> counts =
                new EnumMap<>(GachaTicketItems.Rarity.class);
        for (GachaTicketItems.Rarity r : GachaTicketItems.Rarity.values()) {
            counts.put(r, 0);
        }
        if (player == null) {
            return counts;
        }
        ItemStack[] contents = player.getInventory().getStorageContents();
        if (contents == null) {
            return counts;
        }
        for (ItemStack stack : contents) {
            if (stack == null || stack.getType().isAir() || stack.getAmount() < 1) {
                continue;
            }
            Optional<GachaTicketItems.Rarity> rarity =
                    GachaTicketPdc.readRarityName(stack).flatMap(GachaTicketItems.Rarity::parse);
            if (rarity.isPresent()) {
                counts.merge(rarity.get(), stack.getAmount(), Integer::sum);
            }
        }
        return counts;
    }

    /** Picks the highest-count non-GOKUJO held ticket rarity for {@code /gacha open10}. */
    public Optional<GachaTicketItems.Rarity> pickBestAutoOpenRarity(Player player) {
        return pickBestAutoOpenRarity(countAllHeldTickets(player));
    }

    static Optional<GachaTicketItems.Rarity> pickBestAutoOpenRarity(
            Map<GachaTicketItems.Rarity, Integer> counts) {
        if (counts == null || counts.isEmpty()) {
            return Optional.empty();
        }
        GachaTicketItems.Rarity best = null;
        int bestCount = 0;
        for (GachaTicketItems.Rarity rarity : RARITY_LADDER) {
            if (rarity == GachaTicketItems.Rarity.GOKUJO) {
                continue;
            }
            int c = counts.getOrDefault(rarity, 0);
            if (c > bestCount) {
                bestCount = c;
                best = rarity;
            }
        }
        return Optional.ofNullable(best);
    }

    private static int consumeTicketsFromInventory(
            Player player, GachaTicketItems.Rarity rarity, int maxToConsume) {
        if (player == null || rarity == null || maxToConsume < 1) {
            return 0;
        }
        var inv = player.getInventory();
        ItemStack[] contents = inv.getStorageContents();
        if (contents == null) {
            return 0;
        }
        int remaining = maxToConsume;
        int consumed = 0;
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack stack = contents[i];
            if (stack == null || stack.getType().isAir() || stack.getAmount() < 1) {
                continue;
            }
            Optional<GachaTicketItems.Rarity> found =
                    GachaTicketPdc.readRarityName(stack).flatMap(GachaTicketItems.Rarity::parse);
            if (found.isEmpty() || found.get() != rarity) {
                continue;
            }
            int take = Math.min(remaining, stack.getAmount());
            int left = stack.getAmount() - take;
            if (left <= 0) {
                inv.setItem(i, null);
            } else {
                stack.setAmount(left);
                inv.setItem(i, stack);
            }
            remaining -= take;
            consumed += take;
        }
        return consumed;
    }

    public static int clampBatchCount(int requested) {
        return Math.max(1, Math.min(MAX_MULTI_OPEN, requested));
    }

    public static boolean isMultiOpenAllowed(GachaTicketItems.Rarity rarity, int requestedCount) {
        if (rarity == null) {
            return false;
        }
        return rarity != GachaTicketItems.Rarity.GOKUJO || requestedCount <= 1;
    }

    public static Optional<GachaTicketItems.Rarity> parseRarity(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if ("KANTAMORIMORI".equals(norm)
                || "KANTA_MORIMORI".equals(norm)
                || "かんたもりもり".equals(raw.trim())) {
            return Optional.of(GachaTicketItems.Rarity.MORIMORI);
        }
        if ("極上".equals(raw.trim())) {
            return Optional.of(GachaTicketItems.Rarity.GOKUJO);
        }
        return GachaTicketItems.Rarity.parse(norm);
    }

    public static String classifyOutcomeTier(
            GachaTicketItems.Rarity ticketRarity,
            int enchantLevel,
            boolean upside,
            boolean gokujoWin) {
        if (ticketRarity == GachaTicketItems.Rarity.GOKUJO) {
            return gokujoWin ? "GOKUJO" : "COMMON";
        }
        if (enchantLevel >= 1500
                || ticketRarity == GachaTicketItems.Rarity.MORIMORI) {
            return "MYTHIC";
        }
        if (enchantLevel >= 500
                || ticketRarity == GachaTicketItems.Rarity.LEGENDARY
                || ticketRarity == GachaTicketItems.Rarity.GODLIKE) {
            return "LEGENDARY";
        }
        if (ticketRarity == GachaTicketItems.Rarity.EPIC
                || ticketRarity == GachaTicketItems.Rarity.ULTIMATE) {
            return "EPIC";
        }
        if (ticketRarity == GachaTicketItems.Rarity.RARE) {
            return upside ? "EPIC" : "RARE";
        }
        if (ticketRarity == GachaTicketItems.Rarity.UNCOMMON) {
            return upside ? "RARE" : "UNCOMMON";
        }
        return upside ? "UNCOMMON" : "COMMON";
    }

    public static int tierRank(String tier) {
        if (tier == null) {
            return 0;
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "GOKUJO" -> 6;
            case "MYTHIC" -> 5;
            case "LEGENDARY" -> 4;
            case "EPIC" -> 3;
            case "RARE" -> 2;
            case "UNCOMMON" -> 1;
            default -> 0;
        };
    }

    public static String highestShowcaseTier(List<GachaWireCodec.PullOutcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return "COMMON";
        }
        String best = "COMMON";
        int bestRank = -1;
        for (GachaWireCodec.PullOutcome o : outcomes) {
            int rank = tierRank(o.tier());
            if (rank > bestRank) {
                bestRank = rank;
                best = o.tier() == null || o.tier().isBlank() ? "COMMON" : o.tier();
            }
        }
        return best;
    }

    public static GachaWireCodec.PullOutcome bestOutcome(List<GachaWireCodec.PullOutcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return null;
        }
        GachaWireCodec.PullOutcome best = outcomes.get(0);
        for (int i = 1; i < outcomes.size(); i++) {
            GachaWireCodec.PullOutcome cur = outcomes.get(i);
            int curRank = tierRank(cur.tier());
            int bestRank = tierRank(best.tier());
            if (curRank > bestRank
                    || (curRank == bestRank && cur.enchantLevel() > best.enchantLevel())) {
                best = cur;
            }
        }
        return best;
    }

    public static boolean isFakeoutEligible(
            String showcaseTier, int maxLevel, boolean pityTriggered, boolean gokujoWin) {
        if (gokujoWin || pityTriggered || maxLevel >= 500) {
            return true;
        }
        return tierRank(showcaseTier) >= tierRank("EPIC");
    }

    public static boolean rollFakeoutUpgrade(
            String showcaseTier,
            int maxLevel,
            boolean pityTriggered,
            boolean gokujoWin,
            double randomUnit01) {
        if (!isFakeoutEligible(showcaseTier, maxLevel, pityTriggered, gokujoWin)) {
            return false;
        }
        if (gokujoWin || pityTriggered || tierRank(showcaseTier) >= tierRank("MYTHIC")) {
            return true;
        }
        if (tierRank(showcaseTier) >= tierRank("LEGENDARY") || maxLevel >= 500) {
            return randomUnit01 < 0.65;
        }
        return randomUnit01 < 0.35;
    }

    static String stripLegacyFormatting(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '§' && i + 1 < raw.length()) {
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString();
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
        if (player == null) {
            return;
        }
        if (playerGate.isBusy(player.getUniqueId())) {
            player.sendMessage("§eガチャ処理中です§r — 少し待ってからもう一度");
            return;
        }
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
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!playerGate.tryBeginFinalize(playerId)) {
            return;
        }
        try {
            GachaSessionStore.Session session = sessions.take(playerId);
            if (session == null) {
                return;
            }
            ItemStack prize = session.prize();
            GachaSessionStore.ensureGachaPrizeTag(prize);
            deliverItem(player, playerId, prize, resolveItemId(prize), "gacha-prize");
            if (player.isOnline()) {
                announce(player, session);
                GachaFx.claim(player);
                tryGrantFreeSpin(player, session);
            }
        } finally {
            playerGate.endFinalize(playerId);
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
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!rerollEnabled()) {
            player.sendMessage("再抽選は無効です");
            return;
        }
        if (!playerGate.tryBeginReroll(playerId)) {
            player.sendMessage("§e再抽選処理中です§r — 少し待ってからもう一度");
            return;
        }
        boolean handedOff = false;
        try {
            GachaSessionStore.Session session = sessions.get(playerId);
            if (session == null || !session.revealed()) {
                player.sendMessage("再抽選できる結果がありません");
                return;
            }
            if (session.rerollUsed()) {
                player.sendMessage("この開封の再抽選は使用済みです");
                return;
            }
            Optional<GachaTicketItems.Rarity> rarityOpt =
                    GachaTicketItems.Rarity.parse(session.ticketRarity());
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
            ControlContext ctx = ctxOpt.get();
            CurrencyService currency = currencyRsp.getProvider();
            long cost = rerollCostMinor(rarity, mode);
            String idem =
                    "gacha-reroll-"
                            + playerId
                            + "-"
                            + session.createdAtMs()
                            + "-"
                            + mode.name()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "§d再抽選中…（"
                            + GachaJaNames.ticketRarity(rarity)
                            + " / "
                            + rerollCosts.formatCoin(cost)
                            + "）");
            CompletableFuture<CurrencyService.PostingResult> chargeFuture =
                    currency.postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    SINK_ACCOUNT,
                                    Money.ofMinor(currencyId, cost),
                                    ctx,
                                    "gacha_reroll"));
            TrackedOp op =
                    new TrackedOp(chargeFuture, res -> applyRerollOffline(playerId, mode));
            inFlightOps.add(op);
            chargeFuture.whenComplete(
                    (result, err) -> {
                        boolean scheduled =
                                runOnMain(
                                        () -> {
                                            inFlightOps.remove(op);
                                            if (!op.handled.compareAndSet(false, true)) {
                                                playerGate.endReroll(playerId);
                                                return;
                                            }
                                            try {
                                                if (!isSinkChargeOk(result, err)) {
                                                    if (player.isOnline()) {
                                                        player.sendMessage("再抽選失敗（残高不足など）");
                                                        if (reelGui != null) {
                                                            reelGui.backToReveal(player);
                                                        }
                                                    }
                                                    return;
                                                }
                                                applyReroll(player, mode);
                                            } finally {
                                                playerGate.endReroll(playerId);
                                            }
                                        });
                        if (!scheduled) {
                            inFlightOps.remove(op);
                            playerGate.endReroll(playerId);
                            if (op.handled.compareAndSet(false, true)
                                    && isSinkChargeOk(result, err)) {
                                dispatchOfflineShutdownTask(
                                        () -> applyRerollOffline(playerId, mode),
                                        () -> applyRerollOffline(playerId, mode));
                            }
                        }
                    });
            handedOff = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "gacha reroll failed player=" + playerId, ex);
            if (player.isOnline()) {
                player.sendMessage("再抽選失敗（処理エラー）");
            }
        } finally {
            if (!handedOff) {
                playerGate.endReroll(playerId);
            }
        }
    }

    void applyReroll(Player player, GachaRerollMode mode) {
        GachaSessionStore.Session session = sessions.get(player.getUniqueId());
        if (session == null || session.rerollUsed()) {
            if (player.isOnline()) {
                player.sendMessage("再抽選できる結果がありません");
            }
            return;
        }
        Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(session.ticketRarity());
        if (rarity.isEmpty()) {
            if (player.isOnline()) {
                player.sendMessage("不明なチケットレアです");
            }
            return;
        }
        GachaSessionStore.Session next = rerollSession(session, rarity.get(), mode);
        sessions.put(next);
        if (!player.isOnline()) {
            return;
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
                material = prizes.rollItem();
                enchant = prizes.rollEnchant();
                GachaLevelBands.LevelRoll lr = bands.roll(rarity, false);
                level = lr.level();
                upside = lr.upside();
            }
            case ITEM -> {
                material = prizes.rollItem();
                enchant = resolveSessionEnchant(session);
                if (enchant == null) {
                    enchant = prizes.rollEnchant();
                }
            }
            case ENCHANT -> {
                try {
                    material = Material.valueOf(session.materialName());
                } catch (IllegalArgumentException ex) {
                    material = prizes.rollItem();
                }
                enchant = prizes.rollEnchant();
            }
            case LEVEL -> {
                try {
                    material = Material.valueOf(session.materialName());
                } catch (IllegalArgumentException ex) {
                    material = prizes.rollItem();
                }
                enchant = resolveSessionEnchant(session);
                if (enchant == null) {
                    enchant = prizes.rollEnchant();
                }
                GachaLevelBands.LevelRoll lr = bands.roll(rarity, false);
                level = lr.level();
                upside = lr.upside();
            }
            default -> throw new IllegalStateException("mode=" + mode);
        }
        GachaPrizePool.Prize prize = prizes.buildPrize(material, enchant, level);
        return session.withResult(
                level,
                upside,
                prize.materialName(),
                prize.enchantLabel(),
                prize.enchantKey(),
                prize.stack(),
                true);
    }

    static Enchantment resolveSessionEnchant(GachaSessionStore.Session session) {
        if (session == null) {
            return null;
        }
        ItemStack prize = session.prize();
        if (prize != null && prize.hasItemMeta()) {
            Enchantment fromMeta = firstEnchant(prize.getItemMeta());
            if (fromMeta != null) {
                return fromMeta;
            }
        }
        Enchantment byKey = resolveEnchantByKey(session.enchantKey());
        if (byKey != null) {
            return byKey;
        }
        return resolveEnchantByKey(session.enchantLabel());
    }

    static Enchantment firstEnchant(ItemMeta meta) {
        if (meta == null) {
            return null;
        }
        Map<Enchantment, Integer> direct = meta.getEnchants();
        Map<Enchantment, Integer> stored =
                meta instanceof EnchantmentStorageMeta storage
                        ? storage.getStoredEnchants()
                        : Map.of();
        return firstKey(direct, stored);
    }

    static <T> T firstKey(
            Map<T, Integer> directEnchants, Map<T, Integer> storedEnchants) {
        if (directEnchants != null && !directEnchants.isEmpty()) {
            for (T key : directEnchants.keySet()) {
                if (key != null) {
                    return key;
                }
            }
        }
        if (storedEnchants != null && !storedEnchants.isEmpty()) {
            for (T key : storedEnchants.keySet()) {
                if (key != null) {
                    return key;
                }
            }
        }
        return null;
    }

    static Enchantment resolveEnchantByKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        NamespacedKey key =
                NamespacedKey.fromString(lower.contains(":") ? lower : "minecraft:" + lower);
        if (key != null) {
            Enchantment byKey = Registry.ENCHANTMENT.get(key);
            if (byKey != null) {
                return byKey;
            }
        }
        for (Enchantment enchantment : Registry.ENCHANTMENT) {
            if (enchantment.getKey().getKey().equalsIgnoreCase(trimmed)
                    || enchantment.getKey().asString().equalsIgnoreCase(trimmed)) {
                return enchantment;
            }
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
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (!player.isOnline() || playerGate.isBusy(player.getUniqueId())) {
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
        } catch (RuntimeException ignored) {
            // Plugin disabling between isEnabled() check and scheduler submission.
        }
    }

    private void beginSession(Player player, GachaTicketItems.Rarity ticketRarity) {
        beginSession(player, ticketRarity, false);
    }

    private void beginSession(Player player, GachaTicketItems.Rarity ticketRarity, boolean freeSpin) {
        UUID playerId = player.getUniqueId();
        GachaSessionStore.Session session =
                createAndStoreSession(playerId, player.getName(), ticketRarity, freeSpin);
        // Session is durably saved; release PULLING gate before opening GUI or auto-finalizing.
        playerGate.endPull(playerId);
        if (!player.isOnline()) {
            plugin.getLogger()
                    .info(
                            "gacha session stored offline player="
                                    + playerId
                                    + " rarity="
                                    + ticketRarity.name());
            return;
        }
        if (plugin.getConfig().getBoolean("reel-gui-enabled", true) && reelGui != null) {
            reelGui.open(player, session);
        } else {
            finalizeSession(player);
        }
    }

    private GachaSessionStore.Session createAndStoreSession(
            UUID playerId,
            String playerName,
            GachaTicketItems.Rarity ticketRarity,
            boolean freeSpin) {
        boolean force = pity.shouldForceUpside(playerId, ticketRarity);
        GachaLevelBands.LevelRoll levelRoll = bands.roll(ticketRarity, force);
        var material = prizes.rollItem();
        var enchant = prizes.rollEnchant();
        GachaPrizePool.Prize prize = prizes.buildPrize(material, enchant, levelRoll.level());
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
        sessions.put(session);
        pity.afterRoll(playerId, ticketRarity, levelRoll.upside());
        if (LifeNotes.rareTicket(ticketRarity)) {
            LifeNotes.rarePull(playerId, playerName == null ? "" : playerName);
        }
        return session;
    }

    private void settleSinkPull(Player player, CurrencyService.PostingResult result, Throwable err) {
        UUID playerId = player.getUniqueId();
        try {
            if (!isSinkChargeOk(result, err)) {
                if (player.isOnline()) {
                    String detail =
                            err != null
                                    ? err.getMessage()
                                    : result == null ? "null" : result.errorCode().name();
                    player.sendMessage("ガチャ失敗: " + detail);
                }
                return;
            }
            if (sessions.get(playerId) != null) {
                plugin.getLogger()
                        .warning("gacha sink pull skipped due to existing session player=" + playerId);
                return;
            }
            beginSession(player, GachaTicketItems.Rarity.COMMON);
        } finally {
            playerGate.endPull(playerId);
        }
    }

    private void settleTicketPurchaseOffline(
            UUID playerId,
            String period,
            int amount,
            ItemStack tickets,
            String mailPayload,
            OperationService opService,
            ControlContext ctx) {
        shop.recordPurchase(playerId, period, amount);
        if (!tryEnqueuePreparedMail(
                opService,
                ctx,
                currencyId,
                playerId,
                mailPayload,
                "gacha-shop-item-" + UUID.randomUUID(),
                plugin.getLogger())) {
            pending.enqueue(playerId, tickets);
        }
    }

    private void settlePullOffline(
            UUID playerId, String playerName, CurrencyService.PostingResult result) {
        if (!isSinkChargeOk(result, null)) {
            return;
        }
        if (sessions.get(playerId) != null) {
            plugin.getLogger()
                    .warning("gacha sink pull skipped due to existing session player=" + playerId);
            return;
        }
        GachaSessionStore.Session session =
                createAndStoreSession(playerId, playerName, GachaTicketItems.Rarity.COMMON, false);
        plugin.getLogger()
                .info(
                        "gacha session stored offline player="
                                + playerId
                                + " rarity="
                                + session.ticketRarity());
    }

    private void applyRerollOffline(UUID playerId, GachaRerollMode mode) {
        GachaSessionStore.Session session = sessions.get(playerId);
        if (session == null || session.rerollUsed()) {
            return;
        }
        Optional<GachaTicketItems.Rarity> rarity =
                GachaTicketItems.Rarity.parse(session.ticketRarity());
        if (rarity.isEmpty()) {
            return;
        }
        sessions.put(rerollSession(session, rarity.get(), mode));
    }

    private void dispatchOfflineShutdownTask(Runnable asyncTask, Runnable rejectedFallback) {
        try {
            shutdownMailExecutor.execute(asyncTask);
        } catch (RejectedExecutionException ex) {
            rejectedFallback.run();
        }
    }

    static boolean shouldRunUiOnMain(boolean primaryThread, boolean pluginEnabled) {
        return primaryThread || pluginEnabled;
    }

    private boolean runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return true;
        }
        if (!plugin.isEnabled()) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static final class TrackedOp {
        final CompletableFuture<CurrencyService.PostingResult> future;
        final AtomicBoolean handled = new AtomicBoolean(false);
        final Consumer<CurrencyService.PostingResult> onShutdownMain;

        TrackedOp(
                CompletableFuture<CurrencyService.PostingResult> future,
                Consumer<CurrencyService.PostingResult> onShutdownMain) {
            this.future = future;
            this.onShutdownMain = onShutdownMain;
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

    static Component enchantComponent(GachaSessionStore.Session session) {
        if (session == null) {
            return Component.text("?");
        }
        ItemStack prize = session.prize();
        if (prize != null && prize.hasItemMeta()) {
            Enchantment fromMeta = firstEnchant(prize.getItemMeta());
            if (fromMeta != null) {
                return GachaJaNames.enchant(fromMeta);
            }
        }
        Enchantment resolved = resolveEnchantByKey(session.enchantKey());
        if (resolved == null) {
            resolved = resolveEnchantByKey(session.enchantLabel());
        }
        if (resolved != null) {
            return GachaJaNames.enchant(resolved);
        }
        return enchantFallbackComponent(nonBlankKey(session.enchantKey(), session.enchantLabel()));
    }

    static String nonBlankKey(String primary, String secondary) {
        if (primary != null && !primary.isBlank()) {
            return primary;
        }
        if (secondary != null && !secondary.isBlank()) {
            return secondary;
        }
        return null;
    }

    static Component enchantFallbackComponent(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return Component.text("?");
        }
        String trimmed = rawKey.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        String namespace = colon > 0 ? trimmed.substring(0, colon).trim() : "minecraft";
        String bare = (colon >= 0 ? trimmed.substring(colon + 1) : trimmed).trim();
        if (namespace.isEmpty()) {
            namespace = "minecraft";
        }
        if (bare.isEmpty()) {
            return Component.text("?");
        }
        String translationKey = "enchantment." + namespace + "." + bare.replace(' ', '_');
        return Component.text(JaLang.translateOr(translationKey, bare.replace('_', ' ')));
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

}
