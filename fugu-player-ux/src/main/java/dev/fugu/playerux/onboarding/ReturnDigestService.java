package dev.fugu.playerux.onboarding;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Return one-line digest for absences of 6h+ (B-239 design §3-8). Pure decision logic lives
 * here; Bukkit message construction (Adventure click events) lives in the bridge. No summary
 * is ever generated — links only point at the existing manual commands.
 *
 * <p>Link order and labels are fixed:
 * {@code [📖 不在まとめ(/matome)]} (pending summary + {@code fugu.matome.use} permission +
 * command present), {@code [📬 未受取の郵便を受け取る(/fugu claim)]} (mailbox &gt; 0),
 * {@code [🏪 看板店の売上履歴(/fugushop sales)]} (unread offline sales). No links -&gt; no message.
 * The sign-shop unread flag is consumed by the bridge only after the digest was sent.
 */
public final class ReturnDigestService {

    public enum DigestLink {
        MATOME("📖 不在まとめ(/matome)", "/matome"),
        MAIL("📬 未受取の郵便を受け取る(/fugu claim)", "/fugu claim"),
        SIGN_SHOP("🏪 看板店の売上履歴(/fugushop sales)", "/fugushop sales");

        private final String label;
        private final String command;

        DigestLink(String label, String command) {
            this.label = label;
            this.command = command;
        }

        public String label() {
            return label;
        }

        public String command() {
            return command;
        }
    }

    /** Core mailbox query (production: ServicesManager MailboxPendingQuery). */
    @FunctionalInterface
    public interface MailboxProbe {
        int availableCount(UUID playerId);
    }

    /** Lane S ChatSummaryProbe adapter (no model generation). */
    @FunctionalInterface
    public interface SummaryProbe {
        boolean hasPendingSummary(UUID playerId);
    }

    /** Lane S SignShopSalesProbe adapter. */
    public interface SignShopProbe {
        boolean hasUnreadOfflineSales(UUID playerId);

        int consumeUnreadForDigest(UUID playerId);
    }

    /** Bukkit-derived facts computed by the bridge on the main thread before the async check. */
    public record DigestContext(
            boolean matomeCommandExists, boolean matomePermission, boolean mailCommandExists,
            boolean signShopCommandExists) {}

    private final OnboardingStore store;
    private final MailboxProbe mailboxProbe;
    private final SummaryProbe summaryProbe;
    private final SignShopProbe signShopProbe;
    private final LongSupplier clockMs;
    private final boolean enabled;
    private final long offlineMs;

    public ReturnDigestService(
            OnboardingStore store,
            MailboxProbe mailboxProbe,
            SummaryProbe summaryProbe,
            SignShopProbe signShopProbe,
            LongSupplier clockMs,
            boolean enabled,
            long offlineHours) {
        this.store = store;
        this.mailboxProbe = mailboxProbe;
        this.summaryProbe = summaryProbe;
        this.signShopProbe = signShopProbe;
        this.clockMs = clockMs;
        this.enabled = enabled;
        this.offlineMs = Duration.ofHours(Math.max(0L, offlineHours)).toMillis();
    }

    public boolean enabled() {
        return enabled;
    }

    public long offlineMs() {
        return offlineMs;
    }

    /** true when {@code lastQuitAt} exists and the absence is at least the configured hours. */
    public boolean isLongAbsence(UUID playerId) {
        if (!enabled || playerId == null) {
            return false;
        }
        OptionalLong lastQuit = store.lastQuitAt(playerId);
        if (lastQuit.isEmpty()) {
            return false;
        }
        return isLongAbsence(lastQuit.getAsLong(), clockMs.getAsLong(), offlineMs);
    }

    public static boolean isLongAbsence(long lastQuitAtMs, long nowMs, long offlineMs) {
        if (lastQuitAtMs <= 0L) {
            return false;
        }
        return nowMs - lastQuitAtMs >= offlineMs;
    }

    /**
     * Decides which available links to show. Probe failures fail closed (link hidden).
     * Does NOT consume the sign-shop unread flag — the bridge calls
     * {@link #consumeSignShopIfIncluded} only after a successful send.
     */
    public List<DigestLink> prepareLinks(UUID playerId, DigestContext context) {
        if (!enabled || playerId == null || context == null || !isLongAbsence(playerId)) {
            return List.of();
        }
        List<DigestLink> links = new ArrayList<>(3);
        if (context.matomeCommandExists()
                && context.matomePermission()
                && summaryProbe != null
                && safe(() -> summaryProbe.hasPendingSummary(playerId))) {
            links.add(DigestLink.MATOME);
        }
        if (context.mailCommandExists()
                && mailboxProbe != null
                && safeCount(playerId) > 0) {
            links.add(DigestLink.MAIL);
        }
        if (context.signShopCommandExists()
                && signShopProbe != null
                && safe(() -> signShopProbe.hasUnreadOfflineSales(playerId))) {
            links.add(DigestLink.SIGN_SHOP);
        }
        return List.copyOf(links);
    }

    /** Consumes the sign-shop unread flag iff the sent digest included the sign-shop link. */
    public int consumeSignShopIfIncluded(UUID playerId, List<DigestLink> sentLinks) {
        if (signShopProbe == null || sentLinks == null || !sentLinks.contains(DigestLink.SIGN_SHOP)) {
            return 0;
        }
        try {
            return signShopProbe.consumeUnreadForDigest(playerId);
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private boolean safe(java.util.function.Supplier<Boolean> call) {
        try {
            return Boolean.TRUE.equals(call.get());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private int safeCount(UUID playerId) {
        try {
            return mailboxProbe.availableCount(playerId);
        } catch (RuntimeException ex) {
            return 0;
        }
    }
}
