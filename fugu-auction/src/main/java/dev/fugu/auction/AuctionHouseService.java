package dev.fugu.auction;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Permanent multi-listing flea-market auction house backed by SQLite WAL ({@link AuctionHouseStore}),
 * Core hold/capture/release ({@link AuctionEconomy}), and offline delivery ({@code ah_claims} +
 * {@link AuctionPendingStore}).
 */
public final class AuctionHouseService {
    public record Config(
            boolean enabled,
            int maxListingsPerPlayer,
            int maxActiveListings,
            int defaultDurationHours,
            int minDurationHours,
            int maxDurationHours,
            long antiSnipeWithinMs,
            long antiSnipeExtendMs,
            int maxExtensions,
            int taxPercent,
            int minBidIncrementBps,
            long buyoutConfirmThresholdMinor,
            long maxPriceMinor,
            int scale) {
        public static Config defaults() {
            return new Config(
                    true,
                    5,
                    200,
                    24,
                    1,
                    72,
                    60_000L,
                    60_000L,
                    5,
                    5,
                    500,
                    500_000L,
                    10_000_000_000L,
                    2);
        }

        public static Config fromPlugin(JavaPlugin plugin) {
            int scale = Math.max(0, plugin.getConfig().getInt("auction.currency-scale", 2));
            boolean enabled = plugin.getConfig().getBoolean("auction-house.enabled", true);
            int maxPerPlayer = Math.max(1, plugin.getConfig().getInt("auction-house.max-listings-per-player", 5));
            int maxActive = Math.max(1, plugin.getConfig().getInt("auction-house.max-active-listings", 200));
            int minHours = Math.max(1, plugin.getConfig().getInt("auction-house.min-duration-hours", 1));
            int maxHours = Math.max(minHours, plugin.getConfig().getInt("auction-house.max-duration-hours", 72));
            int defaultHours =
                    Math.max(
                            minHours,
                            Math.min(maxHours, plugin.getConfig().getInt("auction-house.default-duration-hours", 24)));
            long antiWithinMs =
                    Math.max(0, plugin.getConfig().getInt("auction-house.anti-snipe-within-seconds", 60)) * 1000L;
            long antiExtendMs =
                    Math.max(0, plugin.getConfig().getInt("auction-house.anti-snipe-extend-seconds", 60)) * 1000L;
            int maxExt = Math.max(0, plugin.getConfig().getInt("auction-house.max-extensions", 5));
            int taxPct = TaxSplit.clampPercent(plugin.getConfig().getInt("auction-house.tax-percent", 5));
            int minIncBps = Math.max(0, plugin.getConfig().getInt("auction-house.min-bid-increment-bps", 500));
            long confirmThresh =
                    Math.max(0L, plugin.getConfig().getLong("auction-house.buyout-confirm-threshold-minor", 500_000L));
            long maxPrice =
                    Math.max(100L, plugin.getConfig().getLong("auction-house.max-price-minor", 10_000_000_000L));
            return new Config(
                    enabled,
                    maxPerPlayer,
                    maxActive,
                    defaultHours,
                    minHours,
                    maxHours,
                    antiWithinMs,
                    antiExtendMs,
                    maxExt,
                    taxPct,
                    minIncBps,
                    confirmThresh,
                    maxPrice,
                    scale);
        }
    }

    private static final long TICK_INTERVAL_MS = 2_000L;

    private final AuctionEconomy economy;
    private final AuctionHouseStore store;
    private final AuctionPendingStore pending;
    private final Config config;
    private final Logger logger;
    private final BooleanSupplier enabledCheck;
    private final Executor mainExecutor;

    private final ConcurrentHashMap<String, Boolean> listingLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Boolean> inFlight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> staleHoldLocks = new ConcurrentHashMap<>();
    private long lastTickMs;

    private volatile BiConsumer<UUID, String> noticeListener;
    private volatile Runnable changeListener;

    AuctionHouseService(
            JavaPlugin plugin,
            AuctionEconomy economy,
            AuctionHouseStore store,
            AuctionPendingStore pending,
            Config config) {
        this(
                economy,
                store,
                pending,
                config,
                plugin.getLogger(),
                plugin::isEnabled,
                task -> plugin.getServer().getScheduler().runTask(plugin, task));
    }

    AuctionHouseService(
            AuctionEconomy economy,
            AuctionHouseStore store,
            AuctionPendingStore pending,
            Config config,
            Logger logger,
            BooleanSupplier enabledCheck,
            Executor mainExecutor) {
        this.economy = economy;
        this.store = store;
        this.pending = pending;
        this.config = config == null ? Config.defaults() : config;
        this.logger = logger == null ? Logger.getLogger("FuguAuctionHouse") : logger;
        this.enabledCheck = enabledCheck == null ? () -> true : enabledCheck;
        this.mainExecutor = mainExecutor == null ? Runnable::run : mainExecutor;
    }

    public Config config() {
        return config;
    }

    public boolean isEnabled() {
        return config.enabled() && store != null && !store.isClosed();
    }

    public AuctionHouseStore store() {
        return store;
    }

    AuctionEconomy economy() {
        return economy;
    }

    AuctionPendingStore pendingStore() {
        return pending;
    }

    void setNoticeListener(BiConsumer<UUID, String> listener) {
        this.noticeListener = listener;
    }

    void setChangeListener(Runnable listener) {
        this.changeListener = listener;
    }

    boolean isListingLockedForTest(String listingId) {
        return listingId != null && listingLocks.containsKey(listingId);
    }

    boolean isPlayerInFlightForTest(UUID playerId) {
        return playerId != null && inFlight.containsKey(playerId);
    }

    int activeLockCountForTest() {
        return listingLocks.size() + inFlight.size() + staleHoldLocks.size();
    }

    public static long minNextBidMinor(
            long startMinor, long currentBidMinor, int bidCount, int minIncrementBps) {
        return minNextBidMinor(startMinor, currentBidMinor, bidCount, minIncrementBps, 2);
    }

    public static long minNextBidMinor(
            long startMinor, long currentBidMinor, int bidCount, int minIncrementBps, int scale) {
        if (bidCount <= 0) {
            return Math.max(1L, startMinor);
        }
        long unit = pow10(Math.max(0, scale));
        long base = Math.max(0L, currentBidMinor);
        long pctInc = 0L;
        if (minIncrementBps > 0 && base > 0L) {
            BigInteger num = BigInteger.valueOf(base).multiply(BigInteger.valueOf(minIncrementBps));
            pctInc = num.add(BigInteger.valueOf(9_999L)).divide(BigInteger.valueOf(10_000L)).longValueExact();
        }
        long inc = Math.max(unit, pctInc);
        if (base > Long.MAX_VALUE - inc) {
            return Long.MAX_VALUE;
        }
        return base + inc;
    }

    public static long antiSnipeEndMs(
            long currentEndsAtMs,
            long nowMs,
            long withinMs,
            long extendMs,
            int extensions,
            int maxExtensions) {
        if (maxExtensions >= 0 && extensions >= maxExtensions) {
            return currentEndsAtMs;
        }
        long remaining = currentEndsAtMs - nowMs;
        if (remaining > 0L && remaining <= withinMs && extendMs > 0L) {
            return currentEndsAtMs + extendMs;
        }
        return currentEndsAtMs;
    }

    public static String formatRemainingShort(long remainingMs) {
        if (remainingMs <= 0L) {
            return "終了";
        }
        long totalSec = (remainingMs + 999L) / 1000L;
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours >= 24L) {
            long days = hours / 24L;
            long remH = hours % 24L;
            return days + "日" + remH + "時間";
        }
        if (hours > 0L) {
            return hours + "時間" + mins + "分";
        }
        if (mins > 0L) {
            return mins + "分" + secs + "秒";
        }
        return secs + "秒";
    }

    public boolean postListing(Player player, long startMinor, long buyoutMinor, int durationHours) {
        if (player == null) {
            return false;
        }
        if (!isEnabled()) {
            tell(player, "オークションハウスは現在停止中です。");
            return false;
        }
        if (player.isDead()) {
            tell(player, AuctionTexts.deadAction());
            return false;
        }
        if (startMinor <= 0L || startMinor > config.maxPriceMinor()) {
            tell(
                    player,
                    "開始額は 1〜" + AuctionLogic.formatBidCoins(config.maxPriceMinor(), config.scale()) + " の範囲で指定してください。");
            return false;
        }
        long startTax = AuctionLogic.taxMinor(startMinor, config.taxPercent());
        if (startMinor - startTax <= 0L) {
            tell(player, "開始額が小さすぎるため出品できません（手数料控除後の受取額が0以下になります）。");
            return false;
        }
        if (buyoutMinor < 0L
                || (buyoutMinor > 0L && (buyoutMinor <= startMinor || buyoutMinor > config.maxPriceMinor()))) {
            tell(player, "即決額は 0（なし）または開始額より大きい金額にしてください。");
            return false;
        }
        if (buyoutMinor > 0L) {
            long buyoutTax = AuctionLogic.taxMinor(buyoutMinor, config.taxPercent());
            if (buyoutMinor - buyoutTax <= 0L) {
                tell(player, "即決額が小さすぎるため出品できません（手数料控除後の受取額が0以下になります）。");
                return false;
            }
        }
        int hours = durationHours <= 0 ? config.defaultDurationHours() : durationHours;
        if (hours < config.minDurationHours() || hours > config.maxDurationHours()) {
            tell(
                    player,
                    "出品期間は "
                            + config.minDurationHours()
                            + "〜"
                            + config.maxDurationHours()
                            + " 時間の範囲で指定してください。");
            return false;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        // B-257: fail-closed when the item state cannot be judged at all.
        String reject = AuctionHouseItemInspector.rejectListingFailClosed(hand);
        if (reject != null) {
            tell(player, reject);
            return false;
        }
        if (economy.activeContext().isEmpty()) {
            tell(player, AuctionTexts.coreDown());
            return false;
        }
        UUID sellerId = player.getUniqueId();
        try {
            int myCount = store.countActiveBySeller(sellerId);
            if (myCount >= config.maxListingsPerPlayer()) {
                tell(
                        player,
                        "同時出品数の上限（" + config.maxListingsPerPlayer() + "件）に達しています。");
                return false;
            }
            int totalActive = store.countActiveTotal();
            if (totalActive >= config.maxActiveListings()) {
                tell(player, "オークションハウスの総出品数上限に達しています。");
                return false;
            }
        } catch (IOException ex) {
            logger.log(Level.WARNING, "auction-house limit check failed", ex);
            tell(player, "出品情報の確認に失敗しました。");
            return false;
        }

        ItemStack taken = hand.clone();
        AuctionHouseItemInspector.InspectedItem info = AuctionHouseItemInspector.inspect(taken);
        String itemB64;
        try {
            itemB64 = Base64.getEncoder().encodeToString(taken.serializeAsBytes());
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "auction-house item serialize failed", ex);
            tell(player, "アイテムのシリアライズに失敗しました。");
            return false;
        }
        long now = System.currentTimeMillis();
        long endsAt = now + (long) hours * 3_600_000L;
        String listingId = UUID.randomUUID().toString();
        AuctionHouseStore.Listing listing =
                new AuctionHouseStore.Listing(
                        listingId,
                        sellerId,
                        player.getName(),
                        itemB64,
                        info.material(),
                        info.displayName(),
                        info.category().name(),
                        info.amount(),
                        info.enchantSummary(),
                        info.affixSummary(),
                        info.cursed(),
                        startMinor,
                        0L,
                        buyoutMinor,
                        null,
                        null,
                        0,
                        null,
                        null,
                        0,
                        now,
                        endsAt,
                        AuctionHouseStore.STATUS_ACTIVE,
                        0L);

        // B-257 final gate: re-run the same ban judgement on the exact snapshot that
        // will be inserted, before the hand is cleared. On rejection (or undecidable
        // state) nothing is listed and the item simply stays in hand — no escrow
        // return is needed, so a double return cannot occur.
        String finalReject = AuctionHouseItemInspector.rejectListingFailClosed(taken);
        if (finalReject != null) {
            tell(player, finalReject);
            return false;
        }
        player.getInventory().setItemInMainHand(null);
        try {
            store.insertListing(listing);
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "auction-house insert failed; restoring item", ex);
            restoreTakenItem(player, sellerId, taken, itemB64);
            tell(player, "出品の保存に失敗したためアイテムを返却しました。");
            return false;
        }
        String buyoutPart =
                buyoutMinor > 0L
                        ? " / 即決 " + AuctionLogic.formatBidCoins(buyoutMinor, config.scale())
                        : "";
        tell(
                player,
                "[出品完了] #"
                        + listing.shortId()
                        + " "
                        + info.displayName()
                        + " x"
                        + info.amount()
                        + " | 開始 "
                        + AuctionLogic.formatBidCoins(startMinor, config.scale())
                        + buyoutPart
                        + " | 期間 "
                        + hours
                        + "時間（手数料 "
                        + config.taxPercent()
                        + "%）");
        logger.info(
                "ah post id="
                        + listingId
                        + " seller="
                        + player.getName()
                        + " mat="
                        + info.material()
                        + " start="
                        + startMinor
                        + " buyout="
                        + buyoutMinor);
        notifyChange();
        return true;
    }

    private void restoreTakenItem(Player player, UUID sellerId, ItemStack taken, String itemB64) {
        try {
            ItemStack currentHand = player.getInventory().getItemInMainHand();
            if (currentHand == null || AuctionTexts.isAir(currentHand.getType())) {
                player.getInventory().setItemInMainHand(taken);
                return;
            }
            var leftover = player.getInventory().addItem(taken);
            if (leftover != null) {
                for (ItemStack extra : leftover.values()) {
                    if (extra != null && !AuctionTexts.isAir(extra.getType()) && extra.getAmount() > 0) {
                        boolean queued = pending != null && pending.enqueue(sellerId, extra);
                        if (!queued) {
                            try {
                                String b64 = Base64.getEncoder().encodeToString(extra.clone().serializeAsBytes());
                                store.insertClaim(sellerId, b64, null, "POST_ROLLBACK", System.currentTimeMillis());
                                queued = true;
                            } catch (IOException | RuntimeException ex) {
                                logger.log(Level.SEVERE, "ah postListing rollback claim fallback failed seller=" + sellerId, ex);
                            }
                        }
                        if (!queued) {
                            logger.severe("ah postListing rollback could not persist leftover item seller=" + sellerId);
                        }
                    }
                }
            }
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "ah postListing restore into inventory failed; enqueueing fallback seller=" + sellerId, ex);
            boolean queued = pending != null && pending.enqueue(sellerId, taken);
            if (!queued && itemB64 != null && !itemB64.isBlank()) {
                try {
                    store.insertClaim(sellerId, itemB64, null, "POST_ROLLBACK", System.currentTimeMillis());
                } catch (IOException | RuntimeException claimEx) {
                    logger.log(Level.SEVERE, "ah postListing fallback claim failed seller=" + sellerId, claimEx);
                }
            }
        }
    }

    public void placeBid(Player player, String listingIdOrPrefix, long bidMinor) {
        placeBidAsync(player, listingIdOrPrefix, bidMinor);
    }

    CompletableFuture<Boolean> placeBidAsync(Player player, String listingIdOrPrefix, long bidMinor) {
        if (player == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (!isEnabled()) {
            tell(player, "オークションハウスは現在停止中です。");
            return CompletableFuture.completedFuture(false);
        }
        if (player.isDead()) {
            tell(player, AuctionTexts.deadAction());
            return CompletableFuture.completedFuture(false);
        }
        if (bidMinor <= 0L || bidMinor > config.maxPriceMinor()) {
            tell(player, "入札額が範囲外です。");
            return CompletableFuture.completedFuture(false);
        }
        AuctionHouseStore.Listing resolved = resolveActiveOrTell(player, listingIdOrPrefix);
        if (resolved == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (resolved.buyoutMinor() > 0L && bidMinor >= resolved.buyoutMinor()) {
            return buyNowAsync(player, resolved.id());
        }
        UUID bidderId = player.getUniqueId();
        if (bidderId.equals(resolved.sellerUuid())) {
            tell(player, "自分の出品には入札できません。");
            return CompletableFuture.completedFuture(false);
        }
        if (bidderId.equals(resolved.bidderUuid())) {
            tell(player, "あなたがすでに最高入札者です。");
            return CompletableFuture.completedFuture(false);
        }
        long now = System.currentTimeMillis();
        if (now >= resolved.endsAtMs()) {
            tell(player, "この出品はすでに終了しています。");
            return CompletableFuture.completedFuture(false);
        }
        long minBid =
                minNextBidMinor(
                        resolved.startMinor(),
                        resolved.currentBidMinor(),
                        resolved.bidCount(),
                        config.minBidIncrementBps(),
                        config.scale());
        if (bidMinor < minBid) {
            tell(
                    player,
                    "最低入札額は "
                            + AuctionLogic.formatBidCoins(minBid, config.scale())
                            + " 以上です。");
            return CompletableFuture.completedFuture(false);
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty()) {
            tell(player, AuctionTexts.coreDown());
            return CompletableFuture.completedFuture(false);
        }
        String listingId = resolved.id();
        if (inFlight.putIfAbsent(bidderId, Boolean.TRUE) != null) {
            tell(player, "別のオークション処理を実行中です。少し待ってください。");
            return CompletableFuture.completedFuture(false);
        }
        if (listingLocks.putIfAbsent(listingId, Boolean.TRUE) != null) {
            inFlight.remove(bidderId);
            tell(player, "この出品は現在処理中です。少し待ってから再試行してください。");
            return CompletableFuture.completedFuture(false);
        }

        boolean asyncOwned = false;
        try {
            final AuctionHouseStore.Listing current;
            try {
                current = store.findById(listingId);
            } catch (IOException ex) {
                logger.log(Level.WARNING, "ah bid reload failed", ex);
                tell(player, "出品情報の読み込みに失敗しました。");
                return CompletableFuture.completedFuture(false);
            }
            long checkNow = System.currentTimeMillis();
            if (current == null
                    || !AuctionHouseStore.STATUS_ACTIVE.equals(current.status())
                    || checkNow >= current.endsAtMs()) {
                tell(player, "この出品はすでに終了または取り消されています。");
                return CompletableFuture.completedFuture(false);
            }
            if (bidderId.equals(current.sellerUuid()) || bidderId.equals(current.bidderUuid())) {
                tell(player, "入札できません（出品者または最高入札者です）。");
                return CompletableFuture.completedFuture(false);
            }
            long currentMin =
                    minNextBidMinor(
                            current.startMinor(),
                            current.currentBidMinor(),
                            current.bidCount(),
                            config.minBidIncrementBps(),
                            config.scale());
            if (bidMinor < currentMin) {
                tell(
                        player,
                        "他者の入札により最低額が "
                                + AuctionLogic.formatBidCoins(currentMin, config.scale())
                                + " に上がりました。");
                return CompletableFuture.completedFuture(false);
            }

            ControlContext ctx = ctxOpt.get();
            long tax = AuctionLogic.taxMinor(bidMinor, config.taxPercent());
            long net = bidMinor - tax;
            if (net <= 0L) {
                tell(player, "入札額が小さすぎます。");
                return CompletableFuture.completedFuture(false);
            }
            int nextBidNum = current.bidCount() + 1;
            String keyBase = "ah-" + listingId + "-b" + nextBidNum + "-" + UUID.randomUUID();
            String bidderName = nonNull(player.getName());

            CompletableFuture<Boolean> flow =
                    holdNetAndTax(keyBase, bidderId, current.sellerUuid(), net, tax, ctx)
                            .thenCompose(
                                    held -> {
                                        if (held == null) {
                                            return runMain(
                                                    () -> {
                                                        try {
                                                            tell(bidderId, AuctionTexts.broke(balanceCoins(bidderId)));
                                                            return false;
                                                        } finally {
                                                            // cleanup handled by outermost whenComplete
                                                        }
                                                    });
                                        }
                                        final java.util.concurrent.atomic.AtomicBoolean bidExtended =
                                                new java.util.concurrent.atomic.AtomicBoolean(false);
                                        return runMain(
                                                        () -> {
                                                            try {
                                                                long commitNow = System.currentTimeMillis();
                                                                if (commitNow >= current.endsAtMs()) {
                                                                    return false;
                                                                }
                                                                long newEnds =
                                                                        antiSnipeEndMs(
                                                                                current.endsAtMs(),
                                                                                commitNow,
                                                                                config.antiSnipeWithinMs(),
                                                                                config.antiSnipeExtendMs(),
                                                                                current.extensions(),
                                                                                config.maxExtensions());
                                                                boolean extended = newEnds != current.endsAtMs();
                                                                int newExt = current.extensions() + (extended ? 1 : 0);
                                                                boolean updated =
                                                                        store.updateBid(
                                                                                listingId,
                                                                                current.bidCount(),
                                                                                bidMinor,
                                                                                bidderId,
                                                                                bidderName,
                                                                                held.netOp(),
                                                                                held.taxOp(),
                                                                                newExt,
                                                                                newEnds);
                                                                if (!updated) {
                                                                    return false;
                                                                }
                                                                bidExtended.set(extended);
                                                                return true;
                                                            } catch (IOException ex) {
                                                                logger.log(Level.WARNING, "ah bid DB update failed", ex);
                                                                return false;
                                                            } finally {
                                                                // guaranteed completion via runMain
                                                            }
                                                        })
                                                .thenCompose(
                                                        committed -> {
                                                            if (!Boolean.TRUE.equals(committed)) {
                                                                return releaseNetAndTaxDurably(
                                                                                held.netOp(), held.taxOp(), ctx)
                                                                        .thenCompose(
                                                                                relOk ->
                                                                                        runMain(
                                                                                                () -> {
                                                                                                    try {
                                                                                                        if (Boolean.TRUE.equals(relOk)) {
                                                                                                            tell(
                                                                                                                    bidderId,
                                                                                                                    "入札の確定に失敗したため残高を返却しました。");
                                                                                                        } else {
                                                                                                            tell(
                                                                                                                    bidderId,
                                                                                                                    "入札の確定に失敗しました。残高の返却は自動で完了します。");
                                                                                                        }
                                                                                                        return false;
                                                                                                    } finally {
                                                                                                        // cleanup handled by outermost whenComplete
                                                                                                    }
                                                                                                }));
                                                            }
                                                            logger.info(
                                                                    "ah bid id="
                                                                            + listingId
                                                                            + " bidder="
                                                                            + bidderName
                                                                            + " minor="
                                                                            + bidMinor
                                                                            + " count="
                                                                            + nextBidNum);
                                                            boolean hadPriorHold =
                                                                    current.bidderUuid() != null
                                                                            && (hasText(current.netHoldOp())
                                                                                    || hasText(current.taxHoldOp()));
                                                            CompletableFuture<Boolean> prevRelease =
                                                                    hadPriorHold
                                                                            ? releaseNetAndTaxDurably(
                                                                                    current.netHoldOp(),
                                                                                    current.taxHoldOp(),
                                                                                    ctx)
                                                                            : CompletableFuture.completedFuture(true);
                                                            return prevRelease.thenCompose(
                                                                    relOk ->
                                                                            runMain(
                                                                                    () -> {
                                                                                        try {
                                                                                            String extNote =
                                                                                                    bidExtended.get()
                                                                                                            ? "（スナイプ防止で +"
                                                                                                                    + (config.antiSnipeExtendMs() / 1000L)
                                                                                                                    + "秒延長）"
                                                                                                            : "";
                                                                                            try {
                                                                                                tell(
                                                                                                        bidderId,
                                                                                                        "[入札完了] #"
                                                                                                                + current.shortId()
                                                                                                                + " "
                                                                                                                + current.displayName()
                                                                                                                + " に "
                                                                                                                + AuctionLogic.formatBidCoins(bidMinor, config.scale())
                                                                                                                + " で入札しました"
                                                                                                                + extNote);
                                                                                            } catch (RuntimeException ex) {
                                                                                                logger.log(Level.FINE, "ah bid confirm notify failed", ex);
                                                                                            }
                                                                                            if (current.bidderUuid() != null
                                                                                                    && !current.bidderUuid().equals(bidderId)) {
                                                                                                String refundNote =
                                                                                                        Boolean.TRUE.equals(relOk)
                                                                                                                ? "（"
                                                                                                                        + AuctionLogic.formatBidCoins(
                                                                                                                                current.currentBidMinor(),
                                                                                                                                config.scale())
                                                                                                                        + "を返却）"
                                                                                                                : "（返金は自動で完了します）";
                                                                                                try {
                                                                                                    tell(
                                                                                                            current.bidderUuid(),
                                                                                                            "[上書き通知] #"
                                                                                                                    + current.shortId()
                                                                                                                    + " "
                                                                                                                    + current.displayName()
                                                                                                                    + " が "
                                                                                                                    + bidderName
                                                                                                                    + " に "
                                                                                                                    + AuctionLogic.formatBidCoins(
                                                                                                                            bidMinor, config.scale())
                                                                                                                    + " で上書きされました"
                                                                                                                    + refundNote);
                                                                                                } catch (RuntimeException ex) {
                                                                                                    logger.log(Level.FINE, "ah outbid notify failed", ex);
                                                                                                }
                                                                                            }
                                                                                            notifyChange();
                                                                                            return true;
                                                                                        } finally {
                                                                                            // cleanup handled by outermost whenComplete
                                                                                        }
                                                                                    }));
                                                        });
                                    })
                            .exceptionally(
                                    ex -> {
                                        logger.log(Level.WARNING, "ah placeBid unexpected failure", ex);
                                        return false;
                                    })
                            .whenComplete((r, e) -> unlockBoth(listingId, bidderId));
            asyncOwned = true;
            return flow;
        } catch (Throwable t) {
            logger.log(Level.WARNING, "ah placeBid unexpected sync failure id=" + listingId, t);
            if (t instanceof Error err) {
                throw err;
            }
            return CompletableFuture.completedFuture(false);
        } finally {
            if (!asyncOwned) {
                unlockBoth(listingId, bidderId);
            }
        }
    }

    public void buyNow(Player player, String listingIdOrPrefix) {
        buyNowAsync(player, listingIdOrPrefix);
    }

    CompletableFuture<Boolean> buyNowAsync(Player player, String listingIdOrPrefix) {
        if (player == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (!isEnabled()) {
            tell(player, "オークションハウスは現在停止中です。");
            return CompletableFuture.completedFuture(false);
        }
        if (player.isDead()) {
            tell(player, AuctionTexts.deadAction());
            return CompletableFuture.completedFuture(false);
        }
        AuctionHouseStore.Listing resolved = resolveActiveOrTell(player, listingIdOrPrefix);
        if (resolved == null) {
            return CompletableFuture.completedFuture(false);
        }
        UUID buyerId = player.getUniqueId();
        if (buyerId.equals(resolved.sellerUuid())) {
            tell(player, "自分の出品は即決購入できません。");
            return CompletableFuture.completedFuture(false);
        }
        if (resolved.buyoutMinor() <= 0L) {
            tell(player, "この出品には即決価格が設定されていません。");
            return CompletableFuture.completedFuture(false);
        }
        long now = System.currentTimeMillis();
        if (now >= resolved.endsAtMs()) {
            tell(player, "この出品はすでに終了しています。");
            return CompletableFuture.completedFuture(false);
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty()) {
            tell(player, AuctionTexts.coreDown());
            return CompletableFuture.completedFuture(false);
        }
        String listingId = resolved.id();
        if (inFlight.putIfAbsent(buyerId, Boolean.TRUE) != null) {
            tell(player, "別のオークション処理を実行中です。少し待ってください。");
            return CompletableFuture.completedFuture(false);
        }
        if (listingLocks.putIfAbsent(listingId, Boolean.TRUE) != null) {
            inFlight.remove(buyerId);
            tell(player, "この出品は現在処理中です。少し待ってから再試行してください。");
            return CompletableFuture.completedFuture(false);
        }

        boolean asyncOwned = false;
        try {
            final AuctionHouseStore.Listing current;
            try {
                current = store.findById(listingId);
            } catch (IOException ex) {
                logger.log(Level.WARNING, "ah buyout reload failed", ex);
                tell(player, "出品情報の読み込みに失敗しました。");
                return CompletableFuture.completedFuture(false);
            }
            if (current == null
                    || !AuctionHouseStore.STATUS_ACTIVE.equals(current.status())
                    || current.buyoutMinor() <= 0L
                    || System.currentTimeMillis() >= current.endsAtMs()) {
                tell(player, "この出品はすでに終了または売り切れです。");
                return CompletableFuture.completedFuture(false);
            }
            if (buyerId.equals(current.sellerUuid())) {
                tell(player, "自分の出品は即決購入できません。");
                return CompletableFuture.completedFuture(false);
            }

            ControlContext ctx = ctxOpt.get();
            long price = current.buyoutMinor();
            long tax = AuctionLogic.taxMinor(price, config.taxPercent());
            long net = price - tax;
            if (net <= 0L) {
                tell(player, "価格が不正です。");
                return CompletableFuture.completedFuture(false);
            }
            String holdKeyBase = "ah-" + listingId + "-bo-" + UUID.randomUUID();
            String buyerName = nonNull(player.getName());

            CompletableFuture<Boolean> flow =
                    holdNetAndTax(holdKeyBase, buyerId, current.sellerUuid(), net, tax, ctx)
                            .thenCompose(
                                    held -> {
                                        if (held == null) {
                                            return runMain(
                                                    () -> {
                                                        try {
                                                            tell(buyerId, AuctionTexts.broke(balanceCoins(buyerId)));
                                                            return false;
                                                        } finally {
                                                            // cleanup handled by outermost whenComplete
                                                        }
                                                    });
                                        }
                                        AtomicReference<AuctionHouseStore.Listing> settlingRef =
                                                new AtomicReference<>();
                                        return runMain(
                                                        () -> {
                                                            try {
                                                                AuctionHouseStore.Listing settling =
                                                                        store.beginBuyoutSettlement(
                                                                                listingId,
                                                                                buyerId,
                                                                                buyerName,
                                                                                price,
                                                                                net,
                                                                                tax,
                                                                                held.netOp(),
                                                                                held.taxOp(),
                                                                                System.currentTimeMillis());
                                                                if (settling == null) {
                                                                    return false;
                                                                }
                                                                settlingRef.set(settling);
                                                                return true;
                                                            } catch (IOException ex) {
                                                                logger.log(
                                                                        Level.WARNING,
                                                                        "ah buyout CAS ACTIVE->SETTLING failed id="
                                                                                + listingId,
                                                                        ex);
                                                                return false;
                                                            } finally {
                                                                // guaranteed completion via runMain
                                                            }
                                                        })
                                                .thenCompose(
                                                        casOk -> {
                                                            if (!Boolean.TRUE.equals(casOk)
                                                                    || settlingRef.get() == null) {
                                                                return releaseNetAndTaxDurably(
                                                                                held.netOp(), held.taxOp(), ctx)
                                                                        .thenCompose(
                                                                                relOk ->
                                                                                        runMain(
                                                                                                () -> {
                                                                                                    try {
                                                                                                        if (Boolean.TRUE.equals(relOk)) {
                                                                                                            tell(
                                                                                                                    buyerId,
                                                                                                                    "この出品はすでに終了または売り切れのため残高を返却しました。");
                                                                                                        } else {
                                                                                                            tell(
                                                                                                                    buyerId,
                                                                                                                    "この出品はすでに終了または売り切れです。残高の返却は自動で完了します。");
                                                                                                        }
                                                                                                        return false;
                                                                                                    } finally {
                                                                                                        // cleanup handled by outermost whenComplete
                                                                                                    }
                                                                                                }));
                                                            }
                                                            AuctionHouseStore.Listing settling = settlingRef.get();
                                                            boolean hadPriorHold =
                                                                    settling.bidderUuid() != null
                                                                            && (hasText(settling.netHoldOp())
                                                                                    || hasText(settling.taxHoldOp()));
                                                            CompletableFuture<Boolean> prevRel =
                                                                    hadPriorHold
                                                                            ? releaseNetAndTaxDurably(
                                                                                            settling.netHoldOp(),
                                                                                            settling.taxHoldOp(),
                                                                                            ctx)
                                                                                    .thenCompose(
                                                                                            relOk ->
                                                                                                    runMain(
                                                                                                            () -> {
                                                                                                                try {
                                                                                                                    if (!settling.bidderUuid().equals(buyerId)) {
                                                                                                                        String refundNote =
                                                                                                                                Boolean.TRUE.equals(relOk)
                                                                                                                                        ? "（入札額 "
                                                                                                                                                + AuctionLogic.formatBidCoins(
                                                                                                                                                        settling.currentBidMinor(),
                                                                                                                                                        config.scale())
                                                                                                                                                + "を返却）"
                                                                                                                                        : "（返金は自動で完了します）";
                                                                                                                        tell(
                                                                                                                                settling.bidderUuid(),
                                                                                                                                "[即決終了] #"
                                                                                                                                        + settling.shortId()
                                                                                                                                        + " "
                                                                                                                                        + settling.displayName()
                                                                                                                                        + " は即決購入されました"
                                                                                                                                        + refundNote);
                                                                                                                    }
                                                                                                                    return true;
                                                                                                                } finally {
                                                                                                                    // guaranteed completion via runMain
                                                                                                                }
                                                                                                            }))
                                                                            : CompletableFuture.completedFuture(true);
                                                            return prevRel.thenCompose(
                                                                    ignored ->
                                                                            driveSettlement(settling, ctx)
                                                                                    .thenCompose(
                                                                                            settledOk -> {
                                                                                                if (!Boolean.TRUE.equals(settledOk)) {
                                                                                                    return runMain(
                                                                                                            () -> {
                                                                                                                try {
                                                                                                                    tell(
                                                                                                                            buyerId,
                                                                                                                            "即決の決済処理を一時保留中です。数秒以内に自動で完了します。");
                                                                                                                    return false;
                                                                                                                } finally {
                                                                                                                    // cleanup handled by outermost whenComplete
                                                                                                                }
                                                                                                            });
                                                                                                }
                                                                                                return CompletableFuture.completedFuture(true);
                                                                                            }));
                                                        });
                                    })
                            .exceptionally(
                                    ex -> {
                                        logger.log(Level.WARNING, "ah buyNow unexpected failure", ex);
                                        return false;
                                    })
                            .whenComplete((r, e) -> unlockBoth(listingId, buyerId));
            asyncOwned = true;
            return flow;
        } catch (Throwable t) {
            logger.log(Level.WARNING, "ah buyNow unexpected sync failure id=" + listingId, t);
            if (t instanceof Error err) {
                throw err;
            }
            return CompletableFuture.completedFuture(false);
        } finally {
            if (!asyncOwned) {
                unlockBoth(listingId, buyerId);
            }
        }
    }

    /**
     * Unified durable settlement state machine for {@code STATUS_SETTLING} listings (shared by
     * buyout, expiry settlement, and crash-restart recovery in {@link #tickNow(long)}).
     */
    private CompletableFuture<Boolean> driveSettlement(
            AuctionHouseStore.Listing listing, ControlContext ctx) {
        if (listing == null || ctx == null) {
            return CompletableFuture.completedFuture(false);
        }
        String listingId = listing.id();
        UUID buyerId = listing.settlingBuyerUuid();
        String buyerName = nonNull(listing.settlingBuyerName());
        long price = listing.settlingPriceMinor();
        long net = listing.settlingNetMinor();
        long tax = listing.settlingTaxMinor();
        String netOp = listing.settlingNetHoldOp();
        String taxOp = listing.settlingTaxHoldOp();
        boolean buyout = AuctionHouseStore.REASON_BUYOUT.equals(listing.settlingReason());
        if (buyerId == null || price <= 0L) {
            logger.severe("ah SETTLING listing has invalid buyer/price id=" + listingId);
            return CompletableFuture.completedFuture(false);
        }

        // Step 1: capture net hold to seller (idempotent replay handles already-COMMITTED holds).
        CompletableFuture<Boolean> step1;
        if (listing.captureDone()) {
            step1 = CompletableFuture.completedFuture(true);
        } else if (!hasText(netOp)) {
            logger.severe("ah SETTLING listing missing netHoldOp id=" + listingId);
            step1 = CompletableFuture.completedFuture(false);
        } else {
            step1 =
                    economy.captureWithKey("ah-" + listingId + "-settle-cap", netOp, ctx)
                            .handle((capRes, err) -> err == null && AuctionEconomy.okCapture(capRes))
                            .thenApply(
                                    capOk -> {
                                        if (!Boolean.TRUE.equals(capOk)) {
                                            logger.warning("ah settle capture retry id=" + listingId);
                                            return false;
                                        }
                                        try {
                                            store.markCaptureDone(listingId);
                                            return true;
                                        } catch (IOException | RuntimeException ex) {
                                            logger.log(
                                                    Level.SEVERE,
                                                    "ah persist capture_done failed id=" + listingId,
                                                    ex);
                                            return false;
                                        }
                                    });
        }

        // Step 2: release tax hold & route tax split (treasury + burn) with durable SQLite fallback state.
        CompletableFuture<Boolean> step2 =
                step1.thenCompose(
                        capOk -> {
                            if (!Boolean.TRUE.equals(capOk)) {
                                return CompletableFuture.completedFuture(false);
                            }
                            if (listing.taxDone()) {
                                return CompletableFuture.completedFuture(true);
                            }
                            if (tax <= 0L) {
                                try {
                                    store.markTaxReleased(listingId);
                                    store.markTaxDone(listingId);
                                    return CompletableFuture.completedFuture(true);
                                } catch (IOException | RuntimeException ex) {
                                    logger.log(Level.SEVERE, "ah persist zero-tax checkpoints failed id=" + listingId, ex);
                                    return CompletableFuture.completedFuture(false);
                                }
                            }
                            CompletableFuture<Boolean> taxReleasedStep;
                            if (listing.taxReleased()) {
                                taxReleasedStep = CompletableFuture.completedFuture(true);
                            } else if (!hasText(taxOp)) {
                                logger.severe("ah SETTLING listing missing taxHoldOp id=" + listingId);
                                taxReleasedStep = CompletableFuture.completedFuture(false);
                            } else {
                                String relTaxKey = "ah-" + listingId + "-settle-reltax";
                                taxReleasedStep =
                                        economy.releaseWithKey(relTaxKey, taxOp, ctx)
                                                .handle((relRes, err) -> err == null && AuctionEconomy.okRelease(relRes))
                                                .thenApply(
                                                        relOk -> {
                                                            if (!Boolean.TRUE.equals(relOk)) {
                                                                try {
                                                                    store.enqueueStaleHold(
                                                                            taxOp, relTaxKey, System.currentTimeMillis());
                                                                } catch (IOException | RuntimeException ex) {
                                                                    logger.log(
                                                                            Level.SEVERE,
                                                                            "ah enqueue failed taxOp to stale holds id="
                                                                                    + listingId
                                                                                    + " op="
                                                                                    + taxOp,
                                                                            ex);
                                                                }
                                                                logger.warning(
                                                                        "ah settle tax release failed; enqueued stale hold id="
                                                                                + listingId);
                                                                return false;
                                                            }
                                                            try {
                                                                store.markTaxReleased(listingId);
                                                                store.deleteStaleHold(taxOp);
                                                                return true;
                                                            } catch (IOException | RuntimeException ex) {
                                                                logger.log(
                                                                        Level.SEVERE,
                                                                        "ah persist tax_released failed id=" + listingId,
                                                                        ex);
                                                                return false;
                                                            }
                                                        });
                            }
                            return taxReleasedStep.thenCompose(
                                    relOk -> {
                                        if (!Boolean.TRUE.equals(relOk)) {
                                            return CompletableFuture.completedFuture(false);
                                        }
                                        TaxSplit.FallbackMark durableMark =
                                                sqliteFallbackMark(listingId, listing.taxFallback());
                                        return economy.collectTaxWithPrefix(
                                                        "ah-" + listingId + "-settle-tax",
                                                        buyerId,
                                                        tax,
                                                        ctx,
                                                        durableMark)
                                                .handle(
                                                        (routeRes, err) ->
                                                                err == null && routeRes != null && routeRes.ok())
                                                .thenApply(
                                                        taxOk -> {
                                                            if (!Boolean.TRUE.equals(taxOk)) {
                                                                logger.warning(
                                                                        "ah settle tax routing failed; staying SETTLING id="
                                                                                + listingId);
                                                                return false;
                                                            }
                                                            try {
                                                                store.markTaxDone(listingId);
                                                                return true;
                                                            } catch (IOException | RuntimeException ex) {
                                                                logger.log(
                                                                        Level.SEVERE,
                                                                        "ah persist tax_done failed id=" + listingId,
                                                                        ex);
                                                                return false;
                                                            }
                                                        });
                                    });
                        });

        // Step 3 & Step 4: atomically mark SOLD + idempotent history, then deliver item & mark item_delivered=1.
        return step2.thenCompose(
                taxOk -> {
                    if (!Boolean.TRUE.equals(taxOk)) {
                        return CompletableFuture.completedFuture(false);
                    }
                    final boolean markedSold;
                    try {
                        markedSold =
                                store.markSoldWithHistory(
                                        listing,
                                        buyerId,
                                        buyerName,
                                        price,
                                        tax,
                                        net,
                                        buyout,
                                        System.currentTimeMillis());
                    } catch (IOException | RuntimeException ex) {
                        logger.log(Level.SEVERE, "ah markSoldWithHistory failed id=" + listingId, ex);
                        return CompletableFuture.completedFuture(false);
                    }
                    return runMain(
                            () -> {
                                try {
                                    AuctionHouseStore.Listing fresh;
                                    try {
                                        fresh = store.findById(listingId);
                                    } catch (IOException ex) {
                                        logger.log(Level.SEVERE, "ah reload sold listing failed id=" + listingId, ex);
                                        fresh = listing;
                                    }
                                    if (fresh != null && !fresh.itemDelivered()) {
                                        boolean delivered =
                                                deliverListingItem(
                                                        fresh, buyerId, buyout ? "BUYOUT" : "WON", true);
                                        if (!delivered) {
                                            logger.severe(
                                                    "ah item delivery failed; leaving item_delivered=0 for retry id="
                                                            + listingId);
                                        }
                                    }
                                    if (markedSold) {
                                        LifeNotes.won(buyerId, buyerName);
                                        String kind = buyout ? "即決" : "落札";
                                        tell(
                                                buyerId,
                                                "["
                                                        + kind
                                                        + "完了] #"
                                                        + listing.shortId()
                                                        + " "
                                                        + listing.displayName()
                                                        + " x"
                                                        + listing.amount()
                                                        + "（"
                                                        + AuctionLogic.formatBidCoins(price, config.scale())
                                                        + "）");
                                        tell(
                                                listing.sellerUuid(),
                                                "[売却成立] #"
                                                        + listing.shortId()
                                                        + " "
                                                        + listing.displayName()
                                                        + " が "
                                                        + buyerName
                                                        + " に "
                                                        + AuctionLogic.formatBidCoins(price, config.scale())
                                                        + " で売れました（受取 "
                                                        + AuctionLogic.formatSettleCoins(net, config.scale())
                                                        + " / 税 "
                                                        + AuctionLogic.formatExactNumber(tax, config.scale())
                                                        + "）");
                                        logger.info(
                                                "ah sold id="
                                                        + listingId
                                                        + " buyer="
                                                        + buyerName
                                                        + " price="
                                                        + price
                                                        + " tax="
                                                        + tax
                                                        + " net="
                                                        + net
                                                        + " buyout="
                                                        + buyout);
                                        notifyChange();
                                    }
                                    return true;
                                } finally {
                                    // guaranteed completion via runMain
                                }
                            });
                });
    }

    private TaxSplit.FallbackMark sqliteFallbackMark(String listingId, boolean initialPending) {
        return new TaxSplit.FallbackMark() {
            private volatile boolean cachedPending = initialPending;

            @Override
            public boolean pending() {
                if (cachedPending) {
                    return true;
                }
                try {
                    AuctionHouseStore.Listing fresh = store.findById(listingId);
                    if (fresh != null && fresh.taxFallback()) {
                        cachedPending = true;
                        return true;
                    }
                } catch (IOException | RuntimeException ex) {
                    logger.log(Level.WARNING, "ah read tax_fallback failed id=" + listingId, ex);
                }
                return cachedPending;
            }

            @Override
            public void markPending() {
                cachedPending = true;
                try {
                    store.markTaxFallback(listingId);
                } catch (IOException | RuntimeException ex) {
                    logger.log(Level.SEVERE, "ah persist tax_fallback failed id=" + listingId, ex);
                }
            }
        };
    }

    public boolean cancelListing(Player player, String listingIdOrPrefix) {
        if (player == null) {
            return false;
        }
        if (!isEnabled()) {
            tell(player, "オークションハウスは現在停止中です。");
            return false;
        }
        if (player.isDead()) {
            tell(player, AuctionTexts.deadAction());
            return false;
        }
        AuctionHouseStore.Listing resolved = resolveActiveOrTell(player, listingIdOrPrefix);
        if (resolved == null) {
            return false;
        }
        UUID actorId = player.getUniqueId();
        boolean isOwner = actorId.equals(resolved.sellerUuid());
        boolean isAdmin = player.hasPermission("fugu.auction.admin");
        if (!isOwner && !isAdmin) {
            tell(player, "他人の出品はキャンセルできません。");
            return false;
        }
        if (resolved.bidCount() > 0) {
            tell(player, "すでに入札が入っている出品はキャンセルできません。");
            return false;
        }
        String listingId = resolved.id();
        if (listingLocks.putIfAbsent(listingId, Boolean.TRUE) != null) {
            tell(player, "この出品は現在処理中です。少し待ってから再試行してください。");
            return false;
        }
        try {
            AuctionHouseStore.Listing current = store.findById(listingId);
            if (current == null || !AuctionHouseStore.STATUS_ACTIVE.equals(current.status())) {
                tell(player, "この出品はすでに終了しています。");
                return false;
            }
            if (current.bidCount() > 0) {
                tell(player, "入札が入ったためキャンセルできません。");
                return false;
            }
            // Atomically mark CANCELLED + insert seller's ah_claims row + item_delivered=1 in one SQLite TX.
            boolean cancelled = store.markCancelledWithClaim(current, System.currentTimeMillis());
            if (!cancelled) {
                tell(player, "キャンセルに失敗しました。");
                return false;
            }
            Player onlineSeller =
                    Bukkit.getServer() == null ? null : Bukkit.getPlayer(current.sellerUuid());
            if (onlineSeller != null && onlineSeller.isOnline() && !onlineSeller.isDead()) {
                deliverClaimsForOnlinePlayer(onlineSeller);
            }
            tell(player, "[出品取消] #" + current.shortId() + " " + current.displayName() + " を取り消しました。");
            if (!isOwner) {
                tell(
                        current.sellerUuid(),
                        "[出品取消] #" + current.shortId() + " " + current.displayName() + " が管理者により取り消され、アイテムを返却しました。");
            }
            logger.info("ah cancel id=" + listingId + " actor=" + player.getName());
            notifyChange();
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "ah cancel failed", ex);
            tell(player, "キャンセル処理中にエラーが発生しました。");
            return false;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "ah cancel unexpected failure", ex);
            tell(player, "キャンセル処理中にエラーが発生しました。");
            return false;
        } finally {
            unlockListing(listingId);
        }
    }

    public void infoListing(Player player, String listingIdOrPrefix) {
        if (player == null) {
            return;
        }
        if (!isEnabled()) {
            tell(player, "オークションハウスは現在停止中です。");
            return;
        }
        AuctionHouseStore.Listing listing = resolveActiveOrTell(player, listingIdOrPrefix);
        if (listing == null) {
            return;
        }
        long remMs = Math.max(0L, listing.endsAtMs() - System.currentTimeMillis());
        long nextMin =
                minNextBidMinor(
                        listing.startMinor(),
                        listing.currentBidMinor(),
                        listing.bidCount(),
                        config.minBidIncrementBps(),
                        config.scale());
        player.sendMessage(
                Component.text(
                        "[AH詳細] #" + listing.shortId() + " " + listing.displayName() + " x" + listing.amount(),
                        NamedTextColor.GOLD));
        player.sendMessage(
                Component.text(
                        "  素材: " + listing.material() + " | 出品者: " + listing.sellerName(),
                        NamedTextColor.GRAY));
        String cur =
                listing.bidCount() > 0
                        ? AuctionLogic.formatBidCoins(listing.currentBidMinor(), config.scale())
                                + " (入札 " + listing.bidCount() + "件 / 最高: "
                                + nonNull(listing.bidderName())
                                + ")"
                        : AuctionLogic.formatBidCoins(listing.startMinor(), config.scale()) + " (入札なし)";
        player.sendMessage(
                Component.text(
                        "  現在額: " + cur + " | 次回最低: " + AuctionLogic.formatBidCoins(nextMin, config.scale()),
                        NamedTextColor.WHITE));
        if (listing.buyoutMinor() > 0L) {
            player.sendMessage(
                    Component.text(
                            "  即決額: " + AuctionLogic.formatBidCoins(listing.buyoutMinor(), config.scale()),
                            NamedTextColor.GREEN));
        }
        player.sendMessage(Component.text("  残り時間: " + formatRemainingShort(remMs), NamedTextColor.YELLOW));
        if (!listing.enchantSummary().isBlank()) {
            player.sendMessage(Component.text("  エンチャント: " + listing.enchantSummary(), NamedTextColor.AQUA));
        }
        if (!listing.affixSummary().isBlank()) {
            player.sendMessage(Component.text("  付加効果: " + listing.affixSummary(), NamedTextColor.LIGHT_PURPLE));
        }
        if (listing.cursed()) {
            player.sendMessage(Component.text("  ⚠ 呪い付きアイテム", NamedTextColor.RED));
        }
    }

    public void tick() {
        if (!isEnabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastTickMs < TICK_INTERVAL_MS) {
            return;
        }
        lastTickMs = now;
        tickNow(now);
    }

    void tickNow(long nowMs) {
        if (!isEnabled()) {
            return;
        }
        drainStaleHolds();
        resumeSettling();
        retryUndelivered();
        List<AuctionHouseStore.Listing> expired;
        try {
            expired = store.findExpiredActive(nowMs);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "ah expired query failed", ex);
            return;
        }
        for (AuctionHouseStore.Listing item : expired) {
            settleExpired(item.id(), nowMs);
        }
    }

    private void drainStaleHolds() {
        List<AuctionHouseStore.StaleHold> stale;
        try {
            stale = store.listStaleHolds();
        } catch (IOException ex) {
            logger.log(Level.WARNING, "ah stale holds query failed", ex);
            return;
        }
        if (stale.isEmpty()) {
            return;
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty()) {
            return;
        }
        ControlContext ctx = ctxOpt.get();
        for (AuctionHouseStore.StaleHold entry : stale) {
            String holdOp = entry.holdOp();
            if (!hasText(holdOp) || staleHoldLocks.putIfAbsent(holdOp, Boolean.TRUE) != null) {
                continue;
            }
            boolean asyncOwned = false;
            try {
                economy.releaseWithKey(entry.idempotencyKey(), holdOp, ctx)
                        .handle(
                                (res, err) -> {
                                    if (err != null) {
                                        logger.log(Level.WARNING, "ah stale hold drain threw op=" + holdOp, err);
                                        return false;
                                    }
                                    if (AuctionEconomy.okRelease(res)) {
                                        try {
                                            store.deleteStaleHold(holdOp);
                                        } catch (IOException | RuntimeException ex) {
                                            logger.log(Level.WARNING, "ah delete stale hold failed op=" + holdOp, ex);
                                        }
                                        return true;
                                    }
                                    if (res != null && res.errorCode() == FuguErrorCode.NOT_FOUND) {
                                        logger.warning("ah stale hold missing in core; pruning op=" + holdOp);
                                        try {
                                            store.deleteStaleHold(holdOp);
                                        } catch (IOException | RuntimeException ex) {
                                            logger.log(Level.WARNING, "ah prune missing stale hold failed op=" + holdOp, ex);
                                        }
                                        return true;
                                    }
                                    return false;
                                })
                        .whenComplete((r, e) -> staleHoldLocks.remove(holdOp));
                asyncOwned = true;
            } catch (Throwable t) {
                logger.log(Level.WARNING, "ah stale hold drain sync failure op=" + holdOp, t);
                if (t instanceof Error err) {
                    throw err;
                }
            } finally {
                if (!asyncOwned) {
                    staleHoldLocks.remove(holdOp);
                }
            }
        }
    }

    private void resumeSettling() {
        List<AuctionHouseStore.Listing> settlingList;
        try {
            settlingList = store.listSettling();
        } catch (IOException ex) {
            logger.log(Level.WARNING, "ah settling query failed", ex);
            return;
        }
        if (settlingList.isEmpty()) {
            return;
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty()) {
            return;
        }
        ControlContext ctx = ctxOpt.get();
        for (AuctionHouseStore.Listing item : settlingList) {
            String listingId = item.id();
            if (listingLocks.putIfAbsent(listingId, Boolean.TRUE) != null) {
                continue;
            }
            boolean asyncOwned = false;
            try {
                AuctionHouseStore.Listing fresh = store.findById(listingId);
                if (fresh == null || !AuctionHouseStore.STATUS_SETTLING.equals(fresh.status())) {
                    continue;
                }
                driveSettlement(fresh, ctx)
                        .exceptionally(
                                ex -> {
                                    logger.log(Level.WARNING, "ah resumeSettling failed id=" + listingId, ex);
                                    return false;
                                })
                        .whenComplete((r, e) -> unlockListing(listingId));
                asyncOwned = true;
            } catch (Throwable t) {
                logger.log(Level.WARNING, "ah resumeSettling sync failure id=" + listingId, t);
                if (t instanceof Error err) {
                    throw err;
                }
            } finally {
                if (!asyncOwned) {
                    unlockListing(listingId);
                }
            }
        }
    }

    private void retryUndelivered() {
        List<AuctionHouseStore.Listing> undelivered;
        try {
            undelivered = store.listUndelivered();
        } catch (IOException ex) {
            logger.log(Level.WARNING, "ah undelivered query failed", ex);
            return;
        }
        for (AuctionHouseStore.Listing item : undelivered) {
            String listingId = item.id();
            if (listingLocks.putIfAbsent(listingId, Boolean.TRUE) != null) {
                continue;
            }
            try {
                AuctionHouseStore.Listing fresh = store.findById(listingId);
                if (fresh == null || fresh.itemDelivered()) {
                    continue;
                }
                UUID recipient =
                        AuctionHouseStore.STATUS_SOLD.equals(fresh.status())
                                ? (fresh.settlingBuyerUuid() != null
                                        ? fresh.settlingBuyerUuid()
                                        : fresh.bidderUuid())
                                : fresh.sellerUuid();
                boolean ok =
                        deliverListingItem(
                                fresh, recipient, fresh.status(), AuctionHouseStore.STATUS_SOLD.equals(fresh.status()));
                if (!ok) {
                    logger.severe("ah retryUndelivered failed id=" + listingId + " status=" + fresh.status());
                }
            } catch (Throwable t) {
                logger.log(Level.SEVERE, "ah retryUndelivered error id=" + listingId, t);
                if (t instanceof Error err) {
                    throw err;
                }
            } finally {
                unlockListing(listingId);
            }
        }
    }

    private void settleExpired(String listingId, long nowMs) {
        if (listingLocks.putIfAbsent(listingId, Boolean.TRUE) != null) {
            return;
        }
        boolean asyncOwned = false;
        try {
            final AuctionHouseStore.Listing current;
            try {
                current = store.findById(listingId);
            } catch (IOException ex) {
                logger.log(Level.WARNING, "ah settle reload failed id=" + listingId, ex);
                return;
            }
            if (current == null
                    || !AuctionHouseStore.STATUS_ACTIVE.equals(current.status())
                    || current.endsAtMs() > nowMs) {
                return;
            }
            if (current.bidCount() <= 0 || current.bidderUuid() == null) {
                try {
                    boolean marked = store.markExpiredWithClaim(current, nowMs);
                    if (marked) {
                        Player onlineSeller =
                                Bukkit.getServer() == null ? null : Bukkit.getPlayer(current.sellerUuid());
                        if (onlineSeller != null && onlineSeller.isOnline() && !onlineSeller.isDead()) {
                            deliverClaimsForOnlinePlayer(onlineSeller);
                        }
                        tell(
                                current.sellerUuid(),
                                "[出品期限終了] #"
                                        + current.shortId()
                                        + " "
                                        + current.displayName()
                                        + " は入札なしで終了し、アイテムを返却しました。");
                        logger.info("ah expired no-bid id=" + listingId);
                        notifyChange();
                    }
                } catch (IOException ex) {
                    logger.log(Level.WARNING, "ah markExpiredWithClaim failed id=" + listingId, ex);
                }
                return;
            }

            Optional<ControlContext> ctxOpt = economy.activeContext();
            if (ctxOpt.isEmpty()) {
                return;
            }
            ControlContext ctx = ctxOpt.get();
            long price = current.currentBidMinor();
            long tax = AuctionLogic.taxMinor(price, config.taxPercent());
            long net = price - tax;
            if (!hasText(current.netHoldOp())) {
                logger.warning("ah expired listing missing netHoldOp id=" + listingId);
                return;
            }
            final AuctionHouseStore.Listing settling;
            try {
                settling = store.beginExpiredSettlement(listingId, tax, net, nowMs);
            } catch (IOException ex) {
                logger.log(Level.WARNING, "ah beginExpiredSettlement failed id=" + listingId, ex);
                return;
            }
            if (settling == null) {
                return;
            }
            driveSettlement(settling, ctx)
                    .exceptionally(
                            ex -> {
                                logger.log(Level.WARNING, "ah settleExpired drive failed id=" + listingId, ex);
                                return false;
                            })
                    .whenComplete((r, e) -> unlockListing(listingId));
            asyncOwned = true;
        } catch (Throwable t) {
            logger.log(Level.WARNING, "ah settleExpired unexpected failure id=" + listingId, t);
            if (t instanceof Error err) {
                throw err;
            }
        } finally {
            if (!asyncOwned) {
                unlockListing(listingId);
            }
        }
    }

    public int claimPending(Player player) {
        if (player == null) {
            return 0;
        }
        if (player.isDead()) {
            tell(player, AuctionTexts.deadAction());
            return 0;
        }
        int deliveredClaims = deliverClaimsForOnlinePlayer(player);
        int deliveredLegacy = pending == null ? 0 : pending.deliver(player);
        int delivered = deliveredClaims + deliveredLegacy;
        int remaining = pendingCount(player.getUniqueId());
        if (delivered > 0 && remaining == 0) {
            tell(player, "未受取アイテムを " + delivered + " 件受け取りました。");
        } else if (delivered > 0) {
            tell(
                    player,
                    "未受取アイテムを " + delivered + " 件受け取りました（残り " + remaining + " 件・インベントリに空きを作ってください）。");
        } else if (remaining > 0) {
            tell(player, "インベントリに空きがないため受け取れませんでした（未受取 " + remaining + " 件）。");
        } else {
            tell(player, "未受取のアイテムはありません。");
        }
        if (delivered > 0) {
            notifyChange();
        }
        return delivered;
    }

    public int pendingCount(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        int count = pending == null ? 0 : pending.size(playerId);
        if (store != null && !store.isClosed()) {
            try {
                count += store.countClaims(playerId);
            } catch (IOException ex) {
                logger.log(Level.WARNING, "ah countClaims failed player=" + playerId, ex);
            }
        }
        return count;
    }

    void onJoin(Player player) {
        if (player == null || !isEnabled() || player.isDead()) {
            return;
        }
        int delivered = deliverClaimsForOnlinePlayer(player);
        if (delivered > 0) {
            tell(player, "未受取のオークションハウスアイテムを " + delivered + " 件受け取りました。");
            notifyChange();
        }
    }

    void onRespawn(Player player) {
        if (player == null || !isEnabled()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        runMain(
                () -> {
                    try {
                        Player online =
                                Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
                        if (online == null || !online.isOnline() || online.isDead()) {
                            return false;
                        }
                        int delivered = deliverClaimsForOnlinePlayer(online);
                        if (delivered > 0) {
                            tell(online, "未受取のオークションハウスアイテムを " + delivered + " 件受け取りました。");
                            notifyChange();
                        }
                        return true;
                    } finally {
                        // guaranteed completion via runMain
                    }
                });
    }

    public void shutdown() {
        if (store != null) {
            try {
                store.close();
            } catch (IOException ex) {
                logger.log(Level.WARNING, "auction-house db close failed", ex);
            }
        }
    }

    private record HeldPair(String netOp, String taxOp) {}

    private CompletableFuture<HeldPair> holdNetAndTax(
            String keyBase, UUID buyer, UUID seller, long net, long tax, ControlContext ctx) {
        return economy.holdWithKey(keyBase + "-net", buyer, seller, net, AuctionEconomy.HOUSE_REASON, ctx)
                .handle((netRes, err) -> err == null ? netRes : null)
                .thenCompose(
                        netRes -> {
                            if (!AuctionEconomy.okHold(netRes)) {
                                return CompletableFuture.completedFuture(null);
                            }
                            String netOp = netRes.operationId().orElseThrow().value();
                            if (tax <= 0L) {
                                return CompletableFuture.completedFuture(new HeldPair(netOp, null));
                            }
                            CompletableFuture<dev.fugu.api.currency.CurrencyService.PostingResult> taxFut;
                            try {
                                taxFut =
                                        economy.holdWithKey(
                                                keyBase + "-tax",
                                                buyer,
                                                seller,
                                                tax,
                                                AuctionEconomy.HOUSE_REASON,
                                                ctx);
                            } catch (RuntimeException ex) {
                                taxFut = CompletableFuture.failedFuture(ex);
                            }
                            return taxFut
                                    .handle(
                                            (taxRes, err) -> {
                                                if (err != null) {
                                                    logger.log(Level.WARNING, "ah tax hold threw; aborting net hold", err);
                                                    return null;
                                                }
                                                return taxRes;
                                            })
                                    .thenCompose(
                                            taxRes -> {
                                                if (!AuctionEconomy.okHold(taxRes)) {
                                                    return releaseHoldDurably(
                                                                    netOp,
                                                                    AuctionHouseStore.staleReleaseKey(netOp),
                                                                    ctx)
                                                            .thenApply(ignored -> null);
                                                }
                                                return CompletableFuture.completedFuture(
                                                        new HeldPair(
                                                                netOp, taxRes.operationId().orElseThrow().value()));
                                            });
                        });
    }

    private CompletableFuture<Boolean> releaseNetAndTaxDurably(
            String netOp, String taxOp, ControlContext ctx) {
        long now = System.currentTimeMillis();
        if (hasText(taxOp)) {
            try {
                store.enqueueStaleHold(taxOp, AuctionHouseStore.staleReleaseKey(taxOp), now);
            } catch (IOException | RuntimeException ex) {
                logger.log(Level.SEVERE, "ah enqueue stale tax hold failed op=" + taxOp, ex);
            }
        }
        if (hasText(netOp)) {
            try {
                store.enqueueStaleHold(netOp, AuctionHouseStore.staleReleaseKey(netOp), now);
            } catch (IOException | RuntimeException ex) {
                logger.log(Level.SEVERE, "ah enqueue stale net hold failed op=" + netOp, ex);
            }
        }
        CompletableFuture<Boolean> taxStep =
                hasText(taxOp)
                        ? releaseHoldDurably(taxOp, AuctionHouseStore.staleReleaseKey(taxOp), ctx)
                        : CompletableFuture.completedFuture(true);
        return taxStep.thenCompose(
                taxOk -> {
                    if (!hasText(netOp)) {
                        return CompletableFuture.completedFuture(taxOk);
                    }
                    return releaseHoldDurably(netOp, AuctionHouseStore.staleReleaseKey(netOp), ctx)
                            .thenApply(netOk -> Boolean.TRUE.equals(taxOk) && Boolean.TRUE.equals(netOk));
                });
    }

    private CompletableFuture<Boolean> releaseHoldDurably(
            String holdOp, String idempotencyKey, ControlContext ctx) {
        if (!hasText(holdOp)) {
            return CompletableFuture.completedFuture(true);
        }
        String key = hasText(idempotencyKey) ? idempotencyKey : AuctionHouseStore.staleReleaseKey(holdOp);
        try {
            store.enqueueStaleHold(holdOp, key, System.currentTimeMillis());
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "ah failed to persist stale hold before release op=" + holdOp, ex);
        }
        return economy.releaseWithKey(key, holdOp, ctx)
                .handle(
                        (res, err) -> {
                            if (err != null) {
                                logger.log(Level.WARNING, "ah releaseWithKey threw op=" + holdOp, err);
                                return false;
                            }
                            if (AuctionEconomy.okRelease(res)) {
                                try {
                                    store.deleteStaleHold(holdOp);
                                } catch (IOException | RuntimeException ex) {
                                    logger.log(Level.WARNING, "ah delete released stale hold failed op=" + holdOp, ex);
                                }
                                return true;
                            }
                            if (res != null && res.errorCode() == FuguErrorCode.NOT_FOUND) {
                                logger.warning("ah release hold missing in core; removing stale entry op=" + holdOp);
                                try {
                                    store.deleteStaleHold(holdOp);
                                } catch (IOException | RuntimeException ex) {
                                    logger.log(Level.WARNING, "ah delete missing stale hold failed op=" + holdOp, ex);
                                }
                                return true;
                            }
                            return false;
                        });
    }

    private AuctionHouseStore.Listing resolveActiveOrTell(Player player, String idOrPrefix) {
        if (idOrPrefix == null || idOrPrefix.isBlank()) {
            tell(player, "出品IDを指定してください。");
            return null;
        }
        try {
            AuctionHouseStore.LookupResult res = store.findByIdOrPrefix(idOrPrefix);
            if (res.ambiguous()) {
                tell(player, "IDの候補が複数あります。もう少し長く指定してください。");
                return null;
            }
            if (res.listing() == null) {
                tell(player, "指定された出品が見つかりません: " + idOrPrefix);
                return null;
            }
            if (!AuctionHouseStore.STATUS_ACTIVE.equals(res.listing().status())) {
                tell(player, "この出品はすでに終了しています（状態: " + res.listing().status() + "）。");
                return null;
            }
            return res.listing();
        } catch (IOException ex) {
            logger.log(Level.WARNING, "ah lookup failed", ex);
            tell(player, "出品情報の検索に失敗しました。");
            return null;
        }
    }

    /**
     * Delivers a settled/cancelled/expired listing item to {@code recipientId}. When online, tries
     * direct inventory insertion and stores any overflow in {@code ah_claims}; when offline (or full),
     * atomically inserts into {@code ah_claims} and marks {@code item_delivered = 1} in SQLite.
     */
    private boolean deliverListingItem(
            AuctionHouseStore.Listing listing, UUID recipientId, String reason, boolean notifyDelivery) {
        if (listing == null || recipientId == null) {
            return false;
        }
        if (listing.itemDelivered()) {
            return true;
        }
        String listingId = listing.id();
        String itemB64 = listing.itemB64();
        if (!hasText(itemB64)) {
            try {
                store.markItemDelivered(listingId);
                return true;
            } catch (IOException ex) {
                logger.log(Level.SEVERE, "ah markItemDelivered failed for empty item id=" + listingId, ex);
                return false;
            }
        }
        Player player = Bukkit.getServer() == null ? null : Bukkit.getPlayer(recipientId);
        if (player == null || !player.isOnline() || player.isDead() || player.getInventory() == null) {
            try {
                boolean inserted =
                        store.insertClaimAndMarkDelivered(
                                listingId, recipientId, itemB64, reason, System.currentTimeMillis());
                if (!inserted) {
                    AuctionHouseStore.Listing check = store.findById(listingId);
                    return check != null && check.itemDelivered();
                }
                return true;
            } catch (IOException | RuntimeException ex) {
                logger.log(
                        Level.SEVERE,
                        "ah failed to enqueue offline claim id=" + listingId + " player=" + recipientId,
                        ex);
                return false;
            }
        }

        ItemStack stack;
        try {
            stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(itemB64));
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "ah item decode failed player=" + recipientId + " id=" + listingId, ex);
            return false;
        }
        if (stack == null || AuctionTexts.isAir(stack.getType()) || stack.getAmount() <= 0) {
            logger.severe("ah decoded empty/air item player=" + recipientId + " id=" + listingId);
            return false;
        }

        int fit = Math.min(stack.getAmount(), AuctionPendingStore.freeSpaceFor(player.getInventory(), stack));
        if (fit <= 0) {
            try {
                boolean queued =
                        store.insertClaimAndMarkDelivered(
                                listingId, recipientId, itemB64, reason, System.currentTimeMillis());
                if (queued) {
                    tell(player, "インベントリがいっぱいのため未受取ボックスに保管しました（/auction claim で回収）。");
                    return true;
                }
                AuctionHouseStore.Listing check = store.findById(listingId);
                return check != null && check.itemDelivered();
            } catch (IOException | RuntimeException ex) {
                logger.log(Level.SEVERE, "ah full-inv claim insert failed id=" + listingId, ex);
                return false;
            }
        }

        ItemStack direct = stack.clone();
        direct.setAmount(fit);
        String overflowB64 = null;
        if (fit < stack.getAmount()) {
            ItemStack overflow = stack.clone();
            overflow.setAmount(stack.getAmount() - fit);
            try {
                overflowB64 = Base64.getEncoder().encodeToString(overflow.serializeAsBytes());
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "ah overflow serialize failed id=" + listingId, ex);
                return false;
            }
        }

        // Persist item_delivered=1 (and any overflow claim) BEFORE granting to inventory so crash never dupes.
        boolean claimed;
        try {
            claimed =
                    store.markDeliveredWithOptionalClaim(
                            listingId, recipientId, overflowB64, reason, System.currentTimeMillis());
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "ah markDeliveredWithOptionalClaim failed id=" + listingId, ex);
            return false;
        }
        if (!claimed) {
            return true;
        }

        try {
            var leftover = player.getInventory().addItem(direct);
            boolean hadOverflow = overflowB64 != null;
            if (leftover != null && !leftover.isEmpty()) {
                hadOverflow = true;
                for (ItemStack extra : leftover.values()) {
                    if (extra != null && !AuctionTexts.isAir(extra.getType()) && extra.getAmount() > 0) {
                        persistLeftoverToClaims(recipientId, listingId, reason, extra);
                    }
                }
            }
            if (hadOverflow) {
                tell(player, "一部を未受取ボックスに保管しました（/auction claim で回収）。");
            } else if (notifyDelivery) {
                tell(player, "アイテムをインベントリに受け取りました。");
            }
            return true;
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "ah inventory addItem threw; persisting direct item to ah_claims id=" + listingId, ex);
            persistLeftoverToClaims(recipientId, listingId, reason, direct);
            return true;
        }
    }

    private void persistLeftoverToClaims(UUID playerId, String listingId, String reason, ItemStack extra) {
        try {
            String b64 = Base64.getEncoder().encodeToString(extra.clone().serializeAsBytes());
            store.insertClaim(playerId, b64, listingId, reason, System.currentTimeMillis());
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.SEVERE,
                    "ah failed to enqueue leftover to ah_claims player=" + playerId + " id=" + listingId,
                    ex);
            if (pending == null || !pending.enqueue(playerId, extra)) {
                logger.severe(
                        "ah failed to enqueue leftover to fallback pending store player="
                                + playerId
                                + " id="
                                + listingId);
            }
        }
    }

    private int deliverClaimsForOnlinePlayer(Player player) {
        if (player == null
                || !player.isOnline()
                || player.isDead()
                || player.getInventory() == null
                || Bukkit.getServer() == null
                || store == null
                || store.isClosed()) {
            return 0;
        }
        UUID playerId = player.getUniqueId();
        List<AuctionHouseStore.ClaimEntry> claims;
        try {
            claims = store.listClaims(playerId);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "ah listClaims failed player=" + playerId, ex);
            return 0;
        }
        if (claims.isEmpty()) {
            return 0;
        }
        List<AuctionHouseStore.ClaimEntry> validEntries = new ArrayList<>();
        List<ItemStack> validStacks = new ArrayList<>();
        for (AuctionHouseStore.ClaimEntry entry : claims) {
            try {
                ItemStack stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(entry.itemB64()));
                if (stack != null && !AuctionTexts.isAir(stack.getType()) && stack.getAmount() > 0) {
                    validEntries.add(entry);
                    validStacks.add(stack);
                }
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "ah claim decode failed claimId=" + entry.id() + " player=" + playerId, ex);
            }
        }
        if (validStacks.isEmpty()) {
            return 0;
        }
        ItemStack[] storage = player.getInventory().getStorageContents();
        List<Integer> fitIdx =
                AuctionLogic.selectFittableIndices(
                        storage,
                        validStacks,
                        s -> s == null || AuctionTexts.isAir(s.getType()) || s.getAmount() <= 0,
                        (a, b) -> a != null && b != null && a.isSimilar(b),
                        ItemStack::getAmount,
                        s -> Math.max(1, s.getMaxStackSize()));
        if (fitIdx.isEmpty()) {
            return 0;
        }
        List<Long> selectedIds = new ArrayList<>(fitIdx.size());
        for (int idx : fitIdx) {
            selectedIds.add(validEntries.get(idx).id());
        }
        // Delete claims from SQLite BEFORE adding to inventory so crash can never duplicate.
        try {
            store.deleteClaimsByIds(selectedIds);
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "ah deleteClaimsByIds failed player=" + playerId, ex);
            return 0;
        }
        int delivered = 0;
        for (int i = 0; i < fitIdx.size(); i++) {
            int idx = fitIdx.get(i);
            AuctionHouseStore.ClaimEntry entry = validEntries.get(idx);
            ItemStack stack = validStacks.get(idx);
            try {
                var leftover = player.getInventory().addItem(stack);
                if (leftover == null || leftover.isEmpty()) {
                    delivered++;
                } else {
                    for (ItemStack extra : leftover.values()) {
                        if (extra != null && !AuctionTexts.isAir(extra.getType()) && extra.getAmount() > 0) {
                            persistLeftoverToClaims(playerId, entry.listingId(), entry.reason(), extra);
                        }
                    }
                }
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "ah claim addItem threw; restoring remaining claims player=" + playerId, ex);
                for (int j = i; j < fitIdx.size(); j++) {
                    AuctionHouseStore.ClaimEntry rem = validEntries.get(fitIdx.get(j));
                    try {
                        store.insertClaim(
                                playerId, rem.itemB64(), rem.listingId(), rem.reason(), rem.createdAtMs());
                    } catch (IOException | RuntimeException restoreEx) {
                        logger.log(Level.SEVERE, "ah claim restore failed player=" + playerId, restoreEx);
                    }
                }
                break;
            }
        }
        return delivered;
    }

    private String balanceCoins(UUID playerId) {
        Optional<Long> bal = economy.balanceMinor(playerId);
        if (bal.isEmpty()) {
            return null;
        }
        long minor = bal.get();
        long factor = pow10(Math.max(0, config.scale()));
        if (factor > 0L && minor % factor == 0L) {
            return AuctionLogic.formatBidCoins(minor, config.scale());
        }
        return AuctionLogic.formatSettleCoins(minor, config.scale());
    }

    private CompletableFuture<Boolean> runMain(java.util.function.Supplier<Boolean> task) {
        CompletableFuture<Boolean> fut = new CompletableFuture<>();
        if (!enabledCheck.getAsBoolean()) {
            fut.complete(false);
            return fut;
        }
        try {
            mainExecutor.execute(
                    () -> {
                        boolean result = false;
                        try {
                            result = Boolean.TRUE.equals(task.get());
                        } catch (Throwable ex) {
                            logger.log(Level.WARNING, "ah main task failed", ex);
                            if (ex instanceof Error err) {
                                fut.complete(false);
                                throw err;
                            }
                        } finally {
                            if (!fut.isDone()) {
                                fut.complete(result);
                            }
                        }
                    });
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "ah mainExecutor rejected task", ex);
            fut.complete(false);
            if (ex instanceof Error err) {
                throw err;
            }
        }
        return fut;
    }

    private void unlockListing(String listingId) {
        if (listingId != null) {
            listingLocks.remove(listingId);
        }
    }

    private void unlockBoth(String listingId, UUID playerId) {
        if (listingId != null) {
            listingLocks.remove(listingId);
        }
        if (playerId != null) {
            inFlight.remove(playerId);
        }
    }

    private void tell(Player player, Component msg) {
        if (player == null || msg == null) {
            return;
        }
        player.sendMessage(msg);
        BiConsumer<UUID, String> listener = noticeListener;
        if (listener != null) {
            listener.accept(
                    player.getUniqueId(),
                    net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                            .serialize(msg));
        }
    }

    private void tell(Player player, String text) {
        if (player == null || text == null) {
            return;
        }
        player.sendMessage(AuctionTexts.personalText(text));
        BiConsumer<UUID, String> listener = noticeListener;
        if (listener != null) {
            listener.accept(player.getUniqueId(), text);
        }
    }

    private void tell(UUID playerId, Component msg) {
        if (playerId == null || msg == null) {
            return;
        }
        Player online = Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
        if (online != null) {
            tell(online, msg);
        }
    }

    private void tell(UUID playerId, String text) {
        if (playerId == null || text == null) {
            return;
        }
        Player online = Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
        if (online != null) {
            tell(online, text);
            return;
        }
        BiConsumer<UUID, String> listener = noticeListener;
        if (listener != null) {
            listener.accept(playerId, text);
        }
    }

    private void notifyChange() {
        Runnable listener = changeListener;
        if (listener != null) {
            listener.run();
        }
    }

    private static long pow10(int digits) {
        long factor = 1L;
        for (int i = 0; i < digits; i++) {
            factor = Math.multiplyExact(factor, 10L);
        }
        return factor;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
