package dev.fugu.discord.hub.summary;

import dev.fugu.discord.hub.HubTexts;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Decides when to summarize and shares one model call for the same absence range. */
public final class ChatSummaryService {
    public sealed interface Answer permits Lines, Note, Silent {}

    public record Lines(List<String> lines) implements Answer {}

    public record Note(String text) implements Answer {}

    public record Silent() implements Answer {}

    public static final class Manual {
        private final boolean announceWorking;
        private final CompletableFuture<Answer> future;

        private Manual(boolean announceWorking, CompletableFuture<Answer> future) {
            this.announceWorking = announceWorking;
            this.future = future;
        }

        public boolean announceWorking() {
            return announceWorking;
        }

        public CompletableFuture<Answer> future() {
            return future;
        }

        static Manual immediate(Answer answer) {
            return new Manual(false, CompletableFuture.completedFuture(answer));
        }
    }

    private record FlightKey(long rangeStart, long newest, int count) {}

    /** No quit on file: the retained log is the range, shared by those players. */
    static final long OPEN_RANGE = Long.MIN_VALUE;

    private final ChatLog log;
    private final LifeLog life;
    private final SummarySent sent;
    private final SummaryCache cache;
    private final SummaryRateLimit rate;
    private final SummaryLimits limits;
    private final Supplier<SummaryModel> models;
    private final LongSupplier clock;
    private final Executor executor;
    private final Object gate = new Object();
    private final Map<FlightKey, CompletableFuture<Answer>> inFlight = new HashMap<>();

    public ChatSummaryService(
            ChatLog log,
            LifeLog life,
            SummarySent sent,
            SummaryCache cache,
            SummaryRateLimit rate,
            SummaryLimits limits,
            Supplier<SummaryModel> models,
            LongSupplier clock,
            Executor executor) {
        this.log = log;
        this.life = life;
        this.sent = sent;
        this.cache = cache;
        this.rate = rate;
        this.limits = limits;
        this.models = models;
        this.clock = clock;
        this.executor = executor;
    }

    public CompletableFuture<Answer> auto(UUID playerId, Long lastQuit) {
        if (!available()) {
            return done(new Silent());
        }
        if (lastQuit != null && sent != null && sent.already(playerId, lastQuit)) {
            return done(new Silent());
        }
        long now = clock.getAsLong();
        long range = rangeStart(lastQuit);
        List<ChatLog.Line> rows = materials(range, now);
        ChatSummaryGate.Auto decision =
                ChatSummaryGate.decide(lastQuit, now, limits.offlineMs(), rows.size(), limits.minMessages());
        if (decision != ChatSummaryGate.Auto.SEND) {
            return done(new Silent());
        }
        CompletableFuture<Answer> future = summarize(rows, range);
        if (lastQuit == null || sent == null) {
            return future;
        }
        long quit = lastQuit;
        return future.whenComplete(
                (answer, error) -> {
                    if (answer instanceof Lines) {
                        sent.mark(playerId, quit);
                    }
                });
    }

    /**
     * Whether {@link #auto(UUID, Long)} would send for this player, without any side effects:
     * no model call, no sent-summary recording, and no rate-limit or cache mutation (B-239
     * {@code ChatSummaryProbe} backing).
     */
    public boolean hasPendingAuto(UUID playerId, Long lastQuit) {
        if (playerId == null || !available()) {
            return false;
        }
        if (lastQuit != null && sent != null && sent.already(playerId, lastQuit)) {
            return false;
        }
        long now = clock.getAsLong();
        long range = rangeStart(lastQuit);
        List<ChatLog.Line> rows = materials(range, now);
        return ChatSummaryGate.decide(lastQuit, now, limits.offlineMs(), rows.size(), limits.minMessages())
                == ChatSummaryGate.Auto.SEND;
    }

    public Manual manual(UUID playerId) {
        return manual(playerId, null);
    }

    public Manual manual(UUID playerId, Long lastQuit) {
        if (!available()) {
            return Manual.immediate(new Note(HubTexts.SUMMARY_OFF));
        }
        long now = clock.getAsLong();
        long range = rangeStart(lastQuit);
        List<ChatLog.Line> lines = materials(range, now);
        if (lines.isEmpty()) {
            return Manual.immediate(new Note(HubTexts.SUMMARY_EMPTY));
        }
        if (!rate.tryAccept(playerId, now, limits.rateMs())) {
            int minutes = (int) Math.max(1L, limits.rateMs() / 60_000L);
            return Manual.immediate(new Note(HubTexts.summaryRateLimit(minutes)));
        }
        boolean cached = cacheHit(lines, range, now);
        CompletableFuture<Answer> future = summarize(lines, range);
        CompletableFuture<Answer> tracked =
                future.whenComplete(
                        (answer, error) -> {
                            if (error != null || shouldReleaseRate(answer)) {
                                rate.release(playerId, now);
                            }
                        });
        return new Manual(!cached, tracked);
    }

    private static boolean shouldReleaseRate(Answer answer) {
        if (answer == null) {
            return true;
        }
        if (answer instanceof Note note) {
            return HubTexts.SUMMARY_FAIL.equals(note.text())
                    || HubTexts.SUMMARY_OFF.equals(note.text());
        }
        return false;
    }

    static long rangeStart(Long lastQuit) {
        return lastQuit == null ? OPEN_RANGE : lastQuit;
    }

    private List<ChatLog.Line> materials(long rangeStart, long now) {
        List<ChatLog.Line> rows = new ArrayList<>();
        for (ChatLog.Line line : log.lines(now)) {
            if (line.epochMs() > rangeStart) {
                rows.add(line);
            }
        }
        if (life != null) {
            for (LifeLog.Entry entry : life.after(rangeStart, now)) {
                rows.add(new ChatLog.Line(entry.epochMs(), SummarySources.EVENT, "", entry.text()));
            }
        }
        rows.sort(Comparator.comparingLong(ChatLog.Line::epochMs));
        return rows;
    }

    private boolean available() {
        return limits.configEnabled() && models.get() != null;
    }

    private boolean cacheHit(List<ChatLog.Line> lines, long rangeStart, long now) {
        if (lines.isEmpty()) {
            return false;
        }
        ChatLog.Line last = lines.get(lines.size() - 1);
        return cache.get(now, rangeStart, last.epochMs(), lines.size(), limits.cacheMs()).isPresent();
    }

    private CompletableFuture<Answer> summarize(List<ChatLog.Line> lines, long rangeStart) {
        if (lines.isEmpty()) {
            return done(new Note(HubTexts.SUMMARY_EMPTY));
        }
        long newest = lines.get(lines.size() - 1).epochMs();
        int count = lines.size();
        long now = clock.getAsLong();
        FlightKey key = new FlightKey(rangeStart, newest, count);
        synchronized (gate) {
            Optional<List<String>> hit = cache.get(now, rangeStart, newest, count, limits.cacheMs());
            if (hit.isPresent()) {
                return done(new Lines(hit.get()));
            }
            CompletableFuture<Answer> existing = inFlight.get(key);
            if (existing != null) {
                return existing;
            }
            CompletableFuture<Answer> created = new CompletableFuture<>();
            inFlight.put(key, created);
            List<ChatLog.Line> snapshot = List.copyOf(lines);
            executor.execute(
                    () -> {
                        try {
                            created.complete(callModel(snapshot, rangeStart));
                        } catch (RuntimeException ex) {
                            created.complete(new Note(HubTexts.SUMMARY_FAIL));
                        } finally {
                            synchronized (gate) {
                                inFlight.remove(key, created);
                            }
                        }
                    });
            return created;
        }
    }

    private Answer callModel(List<ChatLog.Line> snapshot, long rangeStart) {
        SummaryModel model = models.get();
        if (model == null || snapshot.isEmpty()) {
            return new Note(HubTexts.SUMMARY_OFF);
        }
        long newest = snapshot.get(snapshot.size() - 1).epochMs();
        int count = snapshot.size();
        try {
            String user = SummaryPrompt.userMessage(snapshot, limits.maxInputChars());
            String raw = model.complete(SummaryPrompt.SYSTEM, user);
            List<String> chat = SummaryPrompt.chatLines(raw);
            if (chat.isEmpty()) {
                return new Note(HubTexts.SUMMARY_FAIL);
            }
            cache.put(clock.getAsLong(), rangeStart, newest, count, chat);
            return new Lines(chat);
        } catch (IOException ex) {
            return new Note(HubTexts.SUMMARY_FAIL);
        }
    }

    private static CompletableFuture<Answer> done(Answer answer) {
        return CompletableFuture.completedFuture(answer);
    }
}
