package dev.fugu.blocks.harness.p3probe;

import dev.fugu.api.currency.CurrencyService;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteErrorCode;

/**
 * Lane V external approved-inspection-copy producer (B-233b P3).
 *
 * <p>FuguBlocks is required to classify live Core SINK operations from the
 * approved Core inspection copy only (never from a direct live-DB WAL
 * connection). The isolated live runtime has no separate controller process
 * that refreshes that copy after each real Core operation, so this Lane V
 * adapter wraps the real FuguCore {@link CurrencyService} provider, delegates
 * every call to it unchanged, and refreshes the approved copy through the
 * SQLite online backup API (read-only live source, temp file, quick_check,
 * atomic replace) before completing the future/returning to the caller.
 *
 * <p>It is test infrastructure only: no production class, JAR or fixture is
 * modified, and the actual Core commit/result is returned byte-for-byte as the
 * real provider produced it. The copy path is configured by the runner's
 * {@code fugu.core.inspection.copy} system property; secrets are never read or
 * logged.
 */
final class P3CoreCopyRefresher implements CurrencyService {

    private static volatile P3CoreCopyRefresher active;

    private final CurrencyService delegate;
    private final Path livePath;
    private final Path copyPath;
    private final Consumer<String> log;
    private final AtomicInteger refreshCount = new AtomicInteger();
    private final AtomicInteger failureCount = new AtomicInteger();
    private volatile String lastError;
    private volatile String lastCopySha256;

    P3CoreCopyRefresher(CurrencyService delegate, Path livePath, Path copyPath,
            Consumer<String> log) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.livePath = Objects.requireNonNull(livePath, "livePath").toAbsolutePath().normalize();
        this.copyPath = Objects.requireNonNull(copyPath, "copyPath").toAbsolutePath().normalize();
        this.log = log == null ? message -> { } : log;
    }

    static void setActive(P3CoreCopyRefresher refresher) {
        active = refresher;
    }

    static P3CoreCopyRefresher active() {
        return active;
    }

    static boolean isInstalled() {
        return active != null;
    }

    static int refreshSuccessCount() {
        P3CoreCopyRefresher r = active;
        return r == null ? 0 : r.refreshCount.get();
    }

    static int refreshFailureCount() {
        P3CoreCopyRefresher r = active;
        return r == null ? 0 : r.failureCount.get();
    }

    static String lastRefreshError() {
        P3CoreCopyRefresher r = active;
        return r == null ? null : r.lastError;
    }

    static String lastRefreshCopySha256() {
        P3CoreCopyRefresher r = active;
        return r == null ? null : r.lastCopySha256;
    }

    /**
     * Refreshes the approved copy at most once per delegate call; failures are
     * recorded and never alter the real CurrencyService result returned to the
     * caller (FuguBlocks then fails closed as class 3a on stale evidence).
     */
    synchronized boolean refreshCopyNow() {
        Path temp = copyPath.resolveSibling(copyPath.getFileName().toString()
                + ".refresh-" + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
        try {
            Path parent = copyPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.deleteIfExists(temp);
            SQLiteConfig sqliteConfig = new SQLiteConfig();
            sqliteConfig.setReadOnly(true);
            sqliteConfig.setBusyTimeout(5000);
            Properties props = sqliteConfig.toProperties();
            String liveUrl = "jdbc:sqlite:" + livePath;
            try (Connection connection = DriverManager.getConnection(liveUrl, props)) {
                int rc = ((SQLiteConnection) connection).getDatabase()
                        .backup("main", temp.toString(), null);
                if (rc != SQLiteErrorCode.SQLITE_OK.code) {
                    throw new IllegalStateException("sqlite backup returned non-OK code: " + rc);
                }
            }
            if (!Files.isRegularFile(temp) || Files.size(temp) <= 0L) {
                throw new IllegalStateException("refreshed inspection copy missing or empty");
            }
            SQLiteConfig verifyConfig = new SQLiteConfig();
            verifyConfig.setReadOnly(true);
            verifyConfig.setBusyTimeout(5000);
            try (Connection connection = DriverManager.getConnection(
                    "jdbc:sqlite:" + temp, verifyConfig.toProperties());
                    PreparedStatement quick = connection.prepareStatement("PRAGMA quick_check(1)");
                    ResultSet rs = quick.executeQuery()) {
                String result = rs.next() ? rs.getString(1) : null;
                if (!"ok".equals(result)) {
                    throw new IllegalStateException("refreshed inspection copy quick_check=" + result);
                }
            }
            Files.deleteIfExists(Path.of(copyPath.toString() + "-wal"));
            Files.deleteIfExists(Path.of(copyPath.toString() + "-shm"));
            try {
                Files.move(temp, copyPath, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, copyPath, StandardCopyOption.REPLACE_EXISTING);
            }
            int count = refreshCount.incrementAndGet();
            lastError = null;
            lastCopySha256 = P3Support.sha256File(copyPath);
            if (count <= 2 || count % 10 == 0) {
                log.accept("Core approved inspection copy refreshed count=" + count
                        + " sha256=" + lastCopySha256);
            }
            return true;
        } catch (Throwable ex) {
            failureCount.incrementAndGet();
            lastError = P3Support.err(ex);
            log.accept("Core approved inspection copy refresh failed count="
                    + failureCount.get() + " error=" + lastError);
            try {
                Files.deleteIfExists(temp);
            } catch (Throwable ignored) {
                // Best-effort temp cleanup only.
            }
            return false;
        }
    }

    // ------------------------------------------------------------- CurrencyService

    @Override
    public BalanceResult getBalance(BalanceRequest request) {
        return delegate.getBalance(request);
    }

    @Override
    public PostingResult postSourceReward(PostingRequest request) {
        PostingResult result = delegate.postSourceReward(request);
        refreshCopyNow();
        return result;
    }

    @Override
    public CompletableFuture<PostingResult> postSourceRewardAsync(PostingRequest request) {
        return delegate.postSourceRewardAsync(request)
                .thenApply(result -> {
                    refreshCopyNow();
                    return result;
                });
    }

    @Override
    public PostingResult postSinkCharge(PostingRequest request) {
        PostingResult result = delegate.postSinkCharge(request);
        refreshCopyNow();
        return result;
    }

    @Override
    public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
        return delegate.postSinkChargeAsync(request)
                .thenApply(result -> {
                    refreshCopyNow();
                    return result;
                });
    }

    @Override
    public PostingResult holdFunds(HoldRequest request) {
        PostingResult result = delegate.holdFunds(request);
        refreshCopyNow();
        return result;
    }

    @Override
    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
        return delegate.holdFundsAsync(request)
                .thenApply(result -> {
                    refreshCopyNow();
                    return result;
                });
    }

    @Override
    public PostingResult captureHold(CaptureRequest request) {
        PostingResult result = delegate.captureHold(request);
        refreshCopyNow();
        return result;
    }

    @Override
    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
        return delegate.captureHoldAsync(request)
                .thenApply(result -> {
                    refreshCopyNow();
                    return result;
                });
    }

    @Override
    public PostingResult releaseHold(ReleaseRequest request) {
        PostingResult result = delegate.releaseHold(request);
        refreshCopyNow();
        return result;
    }

    @Override
    public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
        return delegate.releaseHoldAsync(request)
                .thenApply(result -> {
                    refreshCopyNow();
                    return result;
                });
    }

    @Override
    public PostingResult transfer(TransferRequest request) {
        PostingResult result = delegate.transfer(request);
        refreshCopyNow();
        return result;
    }

    @Override
    public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
        return delegate.transferAsync(request)
                .thenApply(result -> {
                    refreshCopyNow();
                    return result;
                });
    }

    @Override
    public List<OpenHold> listOpenHolds(dev.fugu.contracts.ids.PlayerId buyerId,
            dev.fugu.contracts.control.ControlContext controlContext) {
        return delegate.listOpenHolds(buyerId, controlContext);
    }
}
