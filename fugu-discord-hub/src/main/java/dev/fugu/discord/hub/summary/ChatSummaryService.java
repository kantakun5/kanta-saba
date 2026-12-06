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
    private final Map<Long, CompletableFuture<Answer>> inFlightManual = new HashMap<>();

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
        CompletableFuture<Answer> created = new CompletableFuture<>();
        executor.execute(
                () -> {
                    try {
                        List<ChatLog.Line> rows = materials(range, now);
                        ChatSummaryGate.Auto decision =
                                ChatSummaryGate.decide(
                                        lastQuit, now, limits.offlineMs(), rows.size(), limits.minMessages());
                        if (decision != ChatSummaryGate.Auto.SEND) {
                            created.complete(new Silent());
                            return;
                        }
                        Answer answer = summarizeOnWorker(rows, range, now);
                        if (lastQuit != null && sent != null && answer instanceof Lines) {
                            sent.mark(playerId, lastQuit);
                        }
                        created.complete(answer);
                    } catch (RuntimeException ex) {
                        created.complete(new Note(HubTexts.SUMMARY_FAIL));
                    }
                });
        return created;
    }

    public Manual manual(UUID playerId) {
        return manual(playerId, null);
    }

    public Manual manual(UUID playerId, Long lastQuit) {
        if (!available()) {
            return Manual.immediate(new Note(HubTexts.SUMMARY_OFF));
        }
        long now = clock.getAsLong();
        // BUG-058: Enforce rate limit BEFORE disk log reads and perform log I/O asynchronously.
        if (!rate.tryAccept(playerId, now, limits.rateMs())) {
            int minutes = (int) Math.max(1L, limits.rateMs() / 60_000L);
            return Manual.immediate(new Note(HubTexts.summaryRateLimit(minutes)));
        }
        long range = rangeStart(lastQuit);
        CompletableFuture<Answer> future;
        boolean launched;
        synchronized (gate) {
            CompletableFuture<Answer> existing = inFlightManual.get(range);
            if (existing != null) {
                future = existing;
                launched = false;
            } else {
                future = new CompletableFuture<>();
                inFlightManual.put(range, future);
                launched = true;
            }
        }
        if (launched) {
            executor.execute(
                    () -> {
                        try {
                            List<ChatLog.Line> lines = materials(range, now);
                            if (lines.isEmpty()) {
                                future.complete(new Note(HubTexts.SUMMARY_EMPTY));
                                return;
                            }
                            future.complete(summarizeOnWorker(lines, range, now));
                        } catch (RuntimeException ex) {
                            future.complete(new Note(HubTexts.SUMMARY_FAIL));
                        } finally {
                            synchronized (gate) {
                                inFlightManual.remove(range, future);
                            }
                        }
                    });
        }
        return new Manual(true, future);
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

    public boolean isServiceEnabled() {
        return available();
    }

    public Optional<List<String>> peekCachedSummary(Long lastQuit) {
        long now = clock.getAsLong();
        long range = rangeStart(lastQuit);
        synchronized (gate) {
            return cache.peek(now, range, limits.cacheMs());
        }
    }

    public long rateLimitRemainingMs(UUID playerId) {
        return rate.remainingMs(playerId, clock.getAsLong(), limits.rateMs());
    }

    public SummaryLimits limits() {
        return limits;
    }

    private boolean available() {
        return limits.configEnabled() && models.get() != null;
    }

    private Answer summarizeOnWorker(List<ChatLog.Line> lines, long rangeStart, long now) {
        if (lines.isEmpty()) {
            return new Note(HubTexts.SUMMARY_EMPTY);
        }
        long newest = lines.get(lines.size() - 1).epochMs();
        int count = lines.size();
        synchronized (gate) {
            Optional<List<String>> hit = cache.get(now, rangeStart, newest, count, limits.cacheMs());
            if (hit.isPresent()) {
                return new Lines(hit.get());
            }
        }
        return callModel(List.copyOf(lines), rangeStart);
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
            synchronized (gate) {
                cache.put(clock.getAsLong(), rangeStart, newest, count, chat);
            }
            return new Lines(chat);
        } catch (IOException ex) {
            return new Note(HubTexts.SUMMARY_FAIL);
        }
    }

    private static CompletableFuture<Answer> done(Answer answer) {
        return CompletableFuture.completedFuture(answer);
    }
}
