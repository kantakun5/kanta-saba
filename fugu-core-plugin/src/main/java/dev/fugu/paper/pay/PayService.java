package dev.fugu.paper.pay;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.money.MoneyFormatter;
import dev.fugu.paper.notice.JoinNotices;
import dev.fugu.paper.vault.VaultPlayerNames;
import dev.fugu.vault.VaultAmountConverter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Player-to-player coin transfer service ({@code /pay}, {@link PayGui}, and {@code fugu_pay} inline
 * panel).
 */
public final class PayService {
    public static final long DEFAULT_MIN_MINOR = 1L;
    public static final long DEFAULT_MAX_MINOR = 100_000_000L;
    public static final String TRANSFER_REASON = "player_pay";
    private static final Pattern POSITIVE_DECIMAL = Pattern.compile("^[0-9]+(\\.[0-9]+)?$");

    public record TargetInfo(UUID playerId, String name, boolean online) {}

    public enum LookupStatus {
        FOUND,
        EMPTY_INPUT,
        SELF,
        NOT_FOUND
    }

    public record TargetLookup(LookupStatus status, TargetInfo target) {
        public boolean found() {
            return status == LookupStatus.FOUND && target != null;
        }
    }

    public record TransferOutcome(
            boolean ok,
            FuguErrorCode errorCode,
            String message,
            UUID targetId,
            String targetName,
            long amountMinor,
            long newBalanceMinor,
            boolean recipientOnline) {
        static TransferOutcome failure(
                FuguErrorCode code, String message, UUID targetId, String targetName, long amountMinor) {
            return new TransferOutcome(false, code, message, targetId, targetName, amountMinor, -1L, false);
        }

        static TransferOutcome success(
                UUID targetId,
                String targetName,
                long amountMinor,
                long newBalanceMinor,
                boolean recipientOnline,
                String message) {
            return new TransferOutcome(
                    true,
                    FuguErrorCode.OK,
                    message,
                    targetId,
                    targetName,
                    amountMinor,
                    newBalanceMinor,
                    recipientOnline);
        }
    }

    public interface Runtime {
        boolean isEconomyActive();

        CurrencyService currencyService();

        ControlContext controlContext();

        boolean isInRaidWorld(UUID playerId);

        Optional<TargetInfo> findOnlineTarget(String name);

        Optional<TargetInfo> findCachedOfflineTarget(String name);

        List<TargetInfo> listOnlineTargets(UUID excludePlayerId);

        void runOnMain(Runnable task);

        void runAsync(Runnable task);

        boolean notifyRecipient(UUID targetId, String senderName, String formattedAmount);

        void logInfo(String message);

        void logWarning(String message, Throwable error);
    }

    private final Runtime runtime;
    private final CurrencyId currencyId;
    private final int currencyScale;
    private final long minMinor;
    private final long maxMinor;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();

    public PayService(
            Runtime runtime,
            CurrencyId currencyId,
            int currencyScale,
            long minMinor,
            long maxMinor) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.currencyScale = Math.max(0, Math.min(6, currencyScale));
        this.minMinor = Math.max(1L, minMinor);
        this.maxMinor = Math.max(this.minMinor, maxMinor);
    }

    public static PayService createForPlugin(
            Plugin plugin,
            Supplier<CurrencyService> currencySupplier,
            Supplier<ControlContext> controlContextSupplier,
            BooleanSupplier economyActiveSupplier,
            CurrencyId currencyId,
            int currencyScale,
            long minMinor,
            long maxMinor) {
        return new PayService(
                new BukkitRuntime(
                        plugin, currencySupplier, controlContextSupplier, economyActiveSupplier),
                currencyId,
                currencyScale,
                minMinor,
                maxMinor);
    }

    public long minMinor() {
        return minMinor;
    }

    public long maxMinor() {
        return maxMinor;
    }

    public int currencyScale() {
        return currencyScale;
    }

    public boolean isInFlight(UUID senderId) {
        return senderId != null && inFlight.contains(senderId);
    }

    public boolean isInRaidWorld(UUID playerId) {
        return playerId != null && runtime.isInRaidWorld(playerId);
    }

    public boolean isEconomyActive() {
        return runtime.isEconomyActive();
    }

    public static boolean isRaidWorldName(String worldName) {
        return worldName != null && worldName.toLowerCase(Locale.ROOT).startsWith("fugu_raid");
    }

    public List<TargetInfo> listOnlineTargets(UUID excludePlayerId) {
        return runtime.listOnlineTargets(excludePlayerId);
    }

    public TargetLookup resolveTarget(UUID senderId, String rawName) {
        if (rawName == null) {
            return new TargetLookup(LookupStatus.EMPTY_INPUT, null);
        }
        String query = rawName.replace('\u3000', ' ').trim();
        if (query.isEmpty()) {
            return new TargetLookup(LookupStatus.EMPTY_INPUT, null);
        }
        Optional<TargetInfo> online = runtime.findOnlineTarget(query);
        Optional<TargetInfo> found = online.isPresent() ? online : runtime.findCachedOfflineTarget(query);
        if (found.isEmpty()) {
            return new TargetLookup(LookupStatus.NOT_FOUND, null);
        }
        TargetInfo target = found.get();
        if (senderId != null && senderId.equals(target.playerId())) {
            return new TargetLookup(LookupStatus.SELF, target);
        }
        return new TargetLookup(LookupStatus.FOUND, target);
    }

    public OptionalLong parseAmountMinor(String raw) {
        if (raw == null) {
            return OptionalLong.empty();
        }
        String cleaned = raw.replace('\u3000', ' ').trim().replace(",", "");
        if (cleaned.isEmpty() || !POSITIVE_DECIMAL.matcher(cleaned).matches()) {
            return OptionalLong.empty();
        }
        try {
            BigDecimal major = new BigDecimal(cleaned);
            if (major.signum() <= 0) {
                return OptionalLong.empty();
            }
            long minor = VaultAmountConverter.toMinorExact(major, currencyScale);
            return minor > 0L ? OptionalLong.of(minor) : OptionalLong.empty();
        } catch (RuntimeException ex) {
            return OptionalLong.empty();
        }
    }

    public long majorToMinor(long major) {
        if (major <= 0L) {
            return 0L;
        }
        return VaultAmountConverter.toMinorExact(BigDecimal.valueOf(major), currencyScale);
    }

    public String formatCoins(long minor) {
        String major = MoneyFormatter.formatMajorExact(minor, currencyScale);
        String[] parts = major.split("\\.", 2);
        String grouped = groupIntegerPart(parts[0]);
        if (parts.length == 1) {
            return grouped;
        }
        String dec = stripTrailingZeros(parts[1]);
        return dec.isEmpty() ? grouped : grouped + "." + dec;
    }

    public CompletableFuture<OptionalLong> getBalanceMinorAsync(UUID playerId) {
        if (playerId == null || !runtime.isEconomyActive()) {
            return CompletableFuture.completedFuture(OptionalLong.empty());
        }
        CurrencyService currency = runtime.currencyService();
        ControlContext ctx = runtime.controlContext();
        if (currency == null || ctx == null) {
            return CompletableFuture.completedFuture(OptionalLong.empty());
        }
        CompletableFuture<OptionalLong> future = new CompletableFuture<>();
        try {
            runtime.runAsync(
                    () -> {
                        try {
                            CurrencyService.BalanceResult result =
                                    currency.getBalance(
                                            new CurrencyService.BalanceRequest(
                                                    new PlayerId(playerId.toString()),
                                                    currencyId,
                                                    ctx));
                            if (result.errorCode().isOk() && result.balance().isPresent()) {
                                future.complete(OptionalLong.of(result.balance().get().amountMinor()));
                            } else {
                                future.complete(OptionalLong.empty());
                            }
                        } catch (RuntimeException ex) {
                            runtime.logWarning("PayService balance fetch failed", ex);
                            future.complete(OptionalLong.empty());
                        }
                    });
        } catch (RuntimeException ex) {
            runtime.logWarning("PayService async balance schedule failed", ex);
            future.complete(OptionalLong.empty());
        }
        return future;
    }

    public CompletableFuture<TransferOutcome> transferAsync(
            UUID senderId,
            String senderName,
            UUID targetId,
            String targetName,
            long amountMinor) {
        String safeSenderName = senderName == null || senderName.isBlank() ? "誰か" : senderName;
        String safeTargetName = targetName == null || targetName.isBlank() ? "相手" : targetName;
        if (senderId == null || targetId == null) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.INVALID_ARGUMENT,
                            "送信元または受取相手が不正です。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }
        if (!runtime.isEconomyActive()) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.MAINTENANCE_REQUIRED,
                            JoinNotices.MAINTENANCE,
                            targetId,
                            safeTargetName,
                            amountMinor));
        }
        if (runtime.isInRaidWorld(senderId)) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.VALIDATION_FAILED,
                            "レイドワールド内からは送金できません。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }
        if (runtime.isInRaidWorld(targetId)) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.VALIDATION_FAILED,
                            "相手がレイドワールドにいるため送金できません。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }
        if (senderId.equals(targetId)) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.VALIDATION_FAILED,
                            "自分自身には送金できません。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }
        if (amountMinor <= 0L) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.INVALID_ARGUMENT,
                            "送金額は 0 より大きい値を指定してください。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }
        if (amountMinor < minMinor) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.VALIDATION_FAILED,
                            "最小送金額は " + formatCoins(minMinor) + " ふぐコインです。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }
        if (amountMinor > maxMinor) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.VALIDATION_FAILED,
                            "1回あたりの送金上限（" + formatCoins(maxMinor) + " ふぐコイン）を超えています。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }

        CurrencyService currency = runtime.currencyService();
        ControlContext ctx = runtime.controlContext();
        if (currency == null || ctx == null) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.MAINTENANCE_REQUIRED,
                            "現在送金処理を利用できません。少し待ってから再度お試しください。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }

        if (!inFlight.add(senderId)) {
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.QUEUE_FULL,
                            "送金処理を処理中です。完了までお待ちください。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }

        String idemValue = "pay:" + senderId + ":" + targetId + ":" + amountMinor + ":" + UUID.randomUUID();
        CurrencyService.TransferRequest req =
                new CurrencyService.TransferRequest(
                        new IdempotencyKey(idemValue),
                        new PlayerId(senderId.toString()),
                        new PlayerId(targetId.toString()),
                        Money.ofMinor(currencyId, amountMinor),
                        ctx,
                        TRANSFER_REASON);

        CompletableFuture<CurrencyService.PostingResult> transferFuture;
        try {
            transferFuture = currency.transferAsync(req);
        } catch (RuntimeException ex) {
            inFlight.remove(senderId);
            runtime.logWarning("PayService transferAsync threw synchronously", ex);
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.INTERNAL,
                            "送金処理の開始に失敗しました。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }
        if (transferFuture == null) {
            inFlight.remove(senderId);
            return CompletableFuture.completedFuture(
                    TransferOutcome.failure(
                            FuguErrorCode.INTERNAL,
                            "送金処理の開始に失敗しました。",
                            targetId,
                            safeTargetName,
                            amountMinor));
        }

        return transferFuture
                .handle(
                        (result, error) -> {
                            inFlight.remove(senderId);
                            if (error != null) {
                                runtime.logWarning("PayService transferAsync failed", error);
                                return TransferOutcome.failure(
                                        FuguErrorCode.INTERNAL,
                                        "送金処理に失敗しました: " + error.getMessage(),
                                        targetId,
                                        safeTargetName,
                                        amountMinor);
                            }
                            if (result == null) {
                                return TransferOutcome.failure(
                                        FuguErrorCode.INTERNAL,
                                        "送金結果を取得できませんでした。",
                                        targetId,
                                        safeTargetName,
                                        amountMinor);
                            }
                            if (result.errorCode() != FuguErrorCode.OK) {
                                return TransferOutcome.failure(
                                        result.errorCode(),
                                        friendlyError(result.errorCode()),
                                        targetId,
                                        safeTargetName,
                                        amountMinor);
                            }
                            String formatted = formatCoins(amountMinor);
                            AtomicBoolean notified = new AtomicBoolean(false);
                            try {
                                runtime.runOnMain(
                                        () -> notified.set(runtime.notifyRecipient(targetId, safeSenderName, formatted)));
                            } catch (RuntimeException ex) {
                                runtime.logWarning("PayService recipient notification skipped", ex);
                            }
                            runtime.logInfo(
                                    "pay ok from="
                                            + safeSenderName
                                            + " to="
                                            + safeTargetName
                                            + " amountMinor="
                                            + amountMinor
                                            + " operation="
                                            + result.operationId().map(id -> id.value()).orElse("none"));
                            return TransferOutcome.success(
                                    targetId,
                                    safeTargetName,
                                    amountMinor,
                                    -1L,
                                    notified.get(),
                                    safeTargetName + " に " + formatted + " ふぐコインを送金しました。");
                        })
                .thenComposeAsync(
                        outcome -> {
                            if (!outcome.ok()) {
                                return CompletableFuture.completedFuture(outcome);
                            }
                            return getBalanceMinorAsync(senderId)
                                    .thenApply(
                                            balOpt ->
                                                    TransferOutcome.success(
                                                            outcome.targetId(),
                                                            outcome.targetName(),
                                                            outcome.amountMinor(),
                                                            balOpt.orElse(-1L),
                                                            outcome.recipientOnline(),
                                                            outcome.message()))
                                    .exceptionally(ex -> outcome);
                        },
                        ForkJoinPool.commonPool());
    }

    private static String friendlyError(FuguErrorCode code) {
        return switch (code) {
            case VALIDATION_FAILED -> "残高不足、または送金条件を満たしていません。";
            case NOT_FOUND -> "口座が見つかりませんでした。";
            case IDEMPOTENCY_CONFLICT -> "重複した送金リクエストです。";
            case STALE_CONTROL_EPOCH -> "サーバー状態が更新されました。再度お試しください。";
            case QUEUE_FULL, CORE_BACKPRESSURE -> "混雑中です。少し待って再度お試しください。";
            default -> "送金に失敗しました (" + code.name() + ")。";
        };
    }

    private static String stripTrailingZeros(String decimals) {
        int end = decimals.length();
        while (end > 0 && decimals.charAt(end - 1) == '0') {
            end--;
        }
        return decimals.substring(0, end);
    }

    private static String groupIntegerPart(String intPart) {
        boolean negative = intPart.startsWith("-");
        String digits = negative ? intPart.substring(1) : intPart;
        StringBuilder sb = new StringBuilder();
        int len = digits.length();
        for (int i = 0; i < len; i++) {
            if (i > 0 && (len - i) % 3 == 0) {
                sb.append(',');
            }
            sb.append(digits.charAt(i));
        }
        return negative ? "-" + sb : sb.toString();
    }

    private static final class BukkitRuntime implements Runtime {
        private final Plugin plugin;
        private final Supplier<CurrencyService> currencySupplier;
        private final Supplier<ControlContext> controlContextSupplier;
        private final BooleanSupplier economyActiveSupplier;
        private final Logger logger;

        private BukkitRuntime(
                Plugin plugin,
                Supplier<CurrencyService> currencySupplier,
                Supplier<ControlContext> controlContextSupplier,
                BooleanSupplier economyActiveSupplier) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
            this.currencySupplier = Objects.requireNonNull(currencySupplier, "currencySupplier");
            this.controlContextSupplier =
                    Objects.requireNonNull(controlContextSupplier, "controlContextSupplier");
            this.economyActiveSupplier =
                    Objects.requireNonNull(economyActiveSupplier, "economyActiveSupplier");
            this.logger = plugin.getLogger();
        }

        @Override
        public boolean isEconomyActive() {
            return economyActiveSupplier.getAsBoolean();
        }

        @Override
        public CurrencyService currencyService() {
            return currencySupplier.get();
        }

        @Override
        public ControlContext controlContext() {
            return controlContextSupplier.get();
        }

        @Override
        public boolean isInRaidWorld(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return false;
            }
            return isRaidWorldName(player.getWorld().getName());
        }

        @Override
        public Optional<TargetInfo> findOnlineTarget(String name) {
            Player exact = Bukkit.getPlayerExact(name);
            if (exact != null && exact.isOnline()) {
                return Optional.of(new TargetInfo(exact.getUniqueId(), exact.getName(), true));
            }
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.getName().equalsIgnoreCase(name)) {
                    return Optional.of(new TargetInfo(online.getUniqueId(), online.getName(), true));
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<TargetInfo> findCachedOfflineTarget(String name) {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
            if (cached == null || cached.getUniqueId() == null) {
                return Optional.empty();
            }
            String resolvedName = VaultPlayerNames.nameOf(cached);
            if (resolvedName == null || resolvedName.isBlank()) {
                resolvedName = name;
            }
            return Optional.of(new TargetInfo(cached.getUniqueId(), resolvedName, false));
        }

        @Override
        public List<TargetInfo> listOnlineTargets(UUID excludePlayerId) {
            List<TargetInfo> out = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (excludePlayerId != null && excludePlayerId.equals(online.getUniqueId())) {
                    continue;
                }
                out.add(new TargetInfo(online.getUniqueId(), online.getName(), true));
            }
            out.sort(Comparator.comparing(TargetInfo::name, String.CASE_INSENSITIVE_ORDER));
            return List.copyOf(out);
        }

        @Override
        public void runOnMain(Runnable task) {
            if (Bukkit.isPrimaryThread()) {
                task.run();
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, task);
        }

        @Override
        public void runAsync(Runnable task) {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
        }

        @Override
        public boolean notifyRecipient(UUID targetId, String senderName, String formattedAmount) {
            Player target = Bukkit.getPlayer(targetId);
            if (target == null || !target.isOnline()) {
                return false;
            }
            target.sendMessage(
                    Component.text(
                            senderName + " から " + formattedAmount + " ふぐコイン を受け取りました",
                            NamedTextColor.GREEN));
            return true;
        }

        @Override
        public void logInfo(String message) {
            logger.info(message);
        }

        @Override
        public void logWarning(String message, Throwable error) {
            logger.log(Level.WARNING, message, error);
        }
    }
}
