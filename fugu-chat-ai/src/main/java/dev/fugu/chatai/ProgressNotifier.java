package dev.fugu.chatai;

import dev.fugu.chatai.core.ActionBarLease;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Per-request stage display (design section 3): chat is the standard path and never depends
 * on action-bar arbitration; every chat or bar output is rechecked against the display gate
 * (same player/connection/request/generations/permission/consent/deadline) immediately before
 * sending. Fast answers simply skip unsent stages; stages never delay the answer.
 *
 * <p>Action-bar output is disabled by default (Dot P1: chat-only until B-270-specific
 * equivalent evidence and the separate owner-use approval exist). When explicitly enabled via
 * the package-private constructor, the bar goes only through {@link ActionBarLease} with a
 * single held lease per request, at most one renew per 4 ticks, never starting a new send at
 * or after the monotonic 30-second limit, and never sending empty text. No direct
 * {@code sendActionBar} or raw packets are used anywhere here.
 */
public final class ProgressNotifier {

    public enum Stage {
        ACCEPTED,
        THINKING,
        INVESTIGATING,
        COMPOSING
    }

    /** Revalidation callback supplied by the service; false suppresses all output. */
    public interface DisplayGate {
        boolean canDisplay(Player player, UUID requestId);
    }

    public static final long THINKING_MIN_MS = 300L;
    public static final long INVESTIGATING_MIN_MS = 500L;

    private static final int MAX_CHUNK_CHARS = 500;

    private static final class TrackedRequest {
        private final UUID requestId;
        private final UUID playerId;
        private final long startedNanos;
        private long lastSentNanos;
        private long lastBarSentNanos;
        private long lastBarTick;
        private int highestStageOrdinal;
        private ActionBarLease lease;
        private boolean barStopped;

        private TrackedRequest(UUID requestId, UUID playerId, long startedNanos) {
            this.requestId = requestId;
            this.playerId = playerId;
            this.startedNanos = startedNanos;
            this.lastSentNanos = startedNanos;
            this.lastBarSentNanos = startedNanos;
            this.lastBarTick = Long.MIN_VALUE;
            this.highestStageOrdinal = -1;
        }
    }

    private final ActionBarLease.Gateway actionBarGateway;
    private final boolean actionBarEnabled;
    private final LongSupplier nanoTicker;
    private final LongSupplier tickSupplier;
    private final ConcurrentHashMap<UUID, TrackedRequest> tracking = new ConcurrentHashMap<>();

    /**
     * Chat-only default using the disabled gateway. The lookup is linkage-guarded so that
     * constructing the basic notifier cannot fail when the optional Core API is absent; in
     * that case the gateway stays null and the bar remains disabled.
     */
    public ProgressNotifier() {
        this(safeDisabledGateway(), false, System::nanoTime, ProgressNotifier::currentTickOrZero);
    }

    private static ActionBarLease.Gateway safeDisabledGateway() {
        try {
            return ActionBarLease.outboxGateway();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    public ProgressNotifier(ActionBarLease.Gateway actionBarGateway) {
        this(actionBarGateway, false, System::nanoTime, ProgressNotifier::currentTickOrZero);
    }

    /**
     * Full seam constructor (addition). Existing public constructors always keep the action bar
     * disabled; tests and a future approved wiring pass {@code actionBarEnabled=true} here.
     */
    ProgressNotifier(
            ActionBarLease.Gateway actionBarGateway,
            boolean actionBarEnabled,
            LongSupplier nanoTicker,
            LongSupplier tickSupplier) {
        this.actionBarGateway = actionBarGateway;
        this.actionBarEnabled = actionBarEnabled;
        this.nanoTicker = nanoTicker == null ? System::nanoTime : nanoTicker;
        this.tickSupplier =
                tickSupplier == null ? ProgressNotifier::currentTickOrZero : tickSupplier;
    }

    /** Starts tracking one accepted request and shows the acceptance stage when gated in. */
    public void begin(Player player, UUID requestId, DisplayGate gate) {
        if (player == null || requestId == null) {
            return;
        }
        UUID playerId = playerIdOf(player);
        if (playerId == null) {
            return;
        }
        TrackedRequest tracked = new TrackedRequest(requestId, playerId, nanoTicker.getAsLong());
        TrackedRequest previous = tracking.put(requestId, tracked);
        if (previous != null) {
            releaseBar(previous);
        }
        if (!allowed(player, requestId, gate)) {
            tracking.remove(requestId, tracked);
            return;
        }
        tracked.highestStageOrdinal = Stage.ACCEPTED.ordinal();
        tracked.lastSentNanos = nanoTicker.getAsLong();
        sendChat(player, Component.text("[AI] 質問を受け付けました。", NamedTextColor.GRAY));
        tryStartBar(tracked, player);
    }

    /** Shows a progress stage if its minimum display time has passed and the gate allows. */
    public void stage(Player player, UUID requestId, Stage stage, DisplayGate gate) {
        if (player == null || requestId == null || stage == null) {
            return;
        }
        TrackedRequest tracked = tracking.get(requestId);
        if (tracked == null || !Objects.equals(tracked.playerId, playerIdOf(player))) {
            return;
        }
        if (stage.ordinal() <= tracked.highestStageOrdinal) {
            return;
        }
        long now = nanoTicker.getAsLong();
        long minMs =
                switch (stage) {
                    case THINKING -> THINKING_MIN_MS;
                    case INVESTIGATING -> INVESTIGATING_MIN_MS;
                    default -> 0L;
                };
        if (minMs > 0 && now - tracked.lastSentNanos < minMs * 1_000_000L) {
            return;
        }
        if (!allowed(player, requestId, gate)) {
            return;
        }
        tracked.highestStageOrdinal = stage.ordinal();
        tracked.lastSentNanos = now;
        String text = stageText(stage);
        sendChat(player, Component.text("[AI] " + text, NamedTextColor.GRAY));
        renewBar(tracked, player, text);
    }

    /** Sends the final answer (chat splits rechecked per message); the bar renews only in-window. */
    public void complete(Player player, UUID requestId, String answer, DisplayGate gate) {
        completeInternal(player, requestId, answer, gate, false);
    }

    /** Answer completion with the design header rule: custom persona uses {@code [AI]}. */
    public void complete(
            Player player, UUID requestId, String answer, DisplayGate gate, boolean customPersona) {
        completeInternal(player, requestId, answer, gate, customPersona);
    }

    private void completeInternal(
            Player player, UUID requestId, String answer, DisplayGate gate, boolean customPersona) {
        if (player == null || requestId == null) {
            return;
        }
        TrackedRequest tracked = tracking.remove(requestId);
        if (tracked == null || !Objects.equals(tracked.playerId, playerIdOf(player))) {
            if (tracked != null) {
                releaseBar(tracked);
            }
            return;
        }
        try {
            if (answer == null || answer.isBlank()) {
                if (allowed(player, requestId, gate)) {
                    sendChat(
                            player,
                            Component.text(
                                    "[AI] 応答を取得できませんでした。必要なら時間をおいて新しい質問をしてください。",
                                    NamedTextColor.RED));
                }
                return;
            }
            String prefix = customPersona ? "[AI] " : "[フグAI] ";
            List<String> chunks = splitAnswer(answer);
            for (int index = 0; index < chunks.size(); index++) {
                // Every split chat message is re-gated individually: a revocation, clear,
                // disconnect or reload between chunks stops the rest of the old answer.
                if (!allowed(player, requestId, gate)) {
                    return;
                }
                String chunk = chunks.get(index);
                Component message;
                if (index == 0) {
                    message =
                            Component.text(prefix, NamedTextColor.GOLD)
                                    .append(Component.text(chunk, NamedTextColor.WHITE));
                } else {
                    message = Component.text(chunk, NamedTextColor.WHITE);
                }
                sendChat(player, message);
            }
        } finally {
            finishBarTerminal(tracked, player, requestId, gate, true);
        }
    }

    public void fail(Player player, UUID requestId, DisplayGate gate) {
        terminateWithMessage(
                player,
                requestId,
                gate,
                "[AI] 応答を取得できませんでした。必要なら時間をおいて新しい質問をしてください。");
    }

    /**
     * Terminal notice for billing/commit-unknown outcomes (addition): the answer is never
     * shown and the user is told not to resend blindly.
     */
    public void failUnknown(Player player, UUID requestId, DisplayGate gate) {
        terminateWithMessage(
                player,
                requestId,
                gate,
                "[AI] 処理結果を確認中です。新しい質問は時間をおいてください。");
    }

    private void terminateWithMessage(
            Player player, UUID requestId, DisplayGate gate, String message) {
        if (player == null || requestId == null) {
            return;
        }
        TrackedRequest tracked = tracking.remove(requestId);
        if (tracked == null) {
            return;
        }
        try {
            if (Objects.equals(tracked.playerId, playerIdOf(player))
                    && allowed(player, requestId, gate)) {
                sendChat(player, Component.text(message, NamedTextColor.RED));
            }
        } finally {
            releaseBar(tracked);
        }
    }

    /** Stops one request and tries to release only its own bar token, if any. */
    public void cancel(UUID requestId) {
        if (requestId == null) {
            return;
        }
        TrackedRequest tracked = tracking.remove(requestId);
        if (tracked != null) {
            releaseBar(tracked);
        }
    }

    /** Stops every request of a disconnecting player. */
    public void cancelPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        for (TrackedRequest tracked : List.copyOf(tracking.values())) {
            if (playerId.equals(tracked.playerId)) {
                cancel(tracked.requestId);
            }
        }
    }

    /** Read-only snapshot for {@code /ai status}; never mutates leases. */
    public boolean isTracking(UUID requestId) {
        return requestId != null && tracking.containsKey(requestId);
    }

    public ActionBarLease.Gateway actionBarGateway() {
        return actionBarGateway;
    }

    /** Whether optional action-bar output is enabled (default false; chat always runs). */
    boolean isActionBarEnabled() {
        return actionBarEnabled;
    }

    /** Number of tracked requests; read-only diagnostic for {@code /ai status}. */
    int trackedCount() {
        return tracking.size();
    }

    private void tryStartBar(TrackedRequest tracked, Player player) {
        if (!actionBarEnabled || actionBarGateway == null || tracked.barStopped) {
            return;
        }
        try {
            long now = nanoTicker.getAsLong();
            long tick = tickSupplier.getAsLong();
            Component text = Component.text(stageText(Stage.THINKING), NamedTextColor.GRAY);
            Optional<ActionBarLease> lease =
                    ActionBarLease.tryStart(
                            actionBarGateway, tracked.requestId, player, text, tick, now);
            if (lease.isPresent()) {
                tracked.lease = lease.get();
                tracked.lastBarTick = tick;
                tracked.lastBarSentNanos = now;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Fail closed to chat-only; the bar must never break basic chat.
            tracked.lease = null;
            tracked.barStopped = true;
        }
    }

    private void renewBar(TrackedRequest tracked, Player player, String text) {
        if (!actionBarEnabled || tracked.lease == null || tracked.barStopped) {
            return;
        }
        if (text == null || text.isBlank()) {
            return;
        }
        long now = nanoTicker.getAsLong();
        if (now - tracked.startedNanos >= ActionBarLease.MAX_DISPLAY_MS * 1_000_000L) {
            stopBar(tracked);
            return;
        }
        long tick = tickSupplier.getAsLong();
        if (tracked.lastBarTick != Long.MIN_VALUE
                && tick - tracked.lastBarTick < ActionBarLease.MIN_RENEW_INTERVAL_TICKS) {
            return;
        }
        try {
            boolean renewed =
                    tracked.lease.renew(
                            Component.text(text, NamedTextColor.GRAY), tick, now);
            tracked.lastBarTick = tick;
            tracked.lastBarSentNanos = now;
            if (!renewed) {
                // Refused renewals stop this lease permanently: no re-acquire, no retry.
                // This says nothing about whether a client ever drew the bar.
                stopBar(tracked);
            }
        } catch (RuntimeException | LinkageError ignored) {
            stopBar(tracked);
        }
    }

    private void finishBarTerminal(
            TrackedRequest tracked, Player player, UUID requestId, DisplayGate gate, boolean completed) {
        if (tracked.lease == null || tracked.barStopped) {
            releaseBar(tracked);
            return;
        }
        try {
            if (completed
                    && allowed(player, requestId, gate)
                    && nanoTicker.getAsLong() - tracked.startedNanos
                            < ActionBarLease.MAX_DISPLAY_MS * 1_000_000L) {
                long tick = tickSupplier.getAsLong();
                if (tracked.lastBarTick == Long.MIN_VALUE
                        || tick - tracked.lastBarTick
                                >= ActionBarLease.MIN_RENEW_INTERVAL_TICKS) {
                    tracked.lease.renew(
                            Component.text("完了", NamedTextColor.GRAY), tick, nanoTicker.getAsLong());
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Terminal release below is still attempted exactly once.
        } finally {
            releaseBar(tracked);
        }
    }

    private void stopBar(TrackedRequest tracked) {
        tracked.barStopped = true;
        releaseBar(tracked);
    }

    private void releaseBar(TrackedRequest tracked) {
        ActionBarLease lease = tracked.lease;
        tracked.lease = null;
        if (lease != null) {
            try {
                lease.release();
            } catch (RuntimeException | LinkageError ignored) {
                // Release is best-effort for this lease's own token only.
            }
        }
    }

    private static boolean allowed(Player player, UUID requestId, DisplayGate gate) {
        if (gate == null) {
            return false;
        }
        try {
            return gate.canDisplay(player, requestId);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void sendChat(Player player, Component message) {
        try {
            player.sendMessage(message);
        } catch (RuntimeException ignored) {
            // A vanished connection must never break the service worker: the service gate
            // already suppresses stale output, this is only a last-resort guard.
        }
    }

    private static UUID playerIdOf(Player player) {
        try {
            return player.getUniqueId();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String stageText(Stage stage) {
        return switch (stage) {
            case ACCEPTED -> "質問を受け付けました。";
            case THINKING -> "思考中...";
            case INVESTIGATING -> "調査中...";
            case COMPOSING -> "回答を作成中...";
        };
    }

    /** Splits by lines into chunks of at most {@link #MAX_CHUNK_CHARS} chars (surrogate-safe). */
    static List<String> splitAnswer(String answer) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : answer.split("\n", -1)) {
            String piece = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (!current.isEmpty() && current.length() + 1 + piece.length() > MAX_CHUNK_CHARS) {
                chunks.add(current.toString());
                current.setLength(0);
            }
            if (!piece.isEmpty()) {
                if (!current.isEmpty()) {
                    current.append("\n");
                }
                current.append(piece);
            }
            while (current.length() > MAX_CHUNK_CHARS) {
                int cut = MAX_CHUNK_CHARS;
                if (Character.isHighSurrogate(current.charAt(cut - 1))) {
                    cut--;
                }
                chunks.add(current.substring(0, cut));
                String rest = current.substring(cut);
                current = new StringBuilder(rest);
            }
        }
        if (!current.isEmpty() || chunks.isEmpty()) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    private static long currentTickOrZero() {
        try {
            return Bukkit.getCurrentTick();
        } catch (RuntimeException | LinkageError ignored) {
            return 0L;
        }
    }
}
