package dev.fugu.discord.hub.summary;

import dev.fugu.discord.hub.HubTexts;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Decides when to summarize and shares one model call across joiners. */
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

    private final ChatLog log;
    private final SummaryCache cache;
    private final SummaryRateLimit rate;
    private final SummaryLimits limits;
    private final Supplier<SummaryModel> models;
    private final LongSupplier clock;
    private final Executor executor;
    private final Object gate = new Object();
    private CompletableFuture<Answer> inFlight;

    public ChatSummaryService(
            ChatLog log,
            SummaryCache cache,
            SummaryRateLimit rate,
            SummaryLimits limits,
            Supplier<SummaryModel> models,
            LongSupplier clock,
            Executor executor) {
        this.log = log;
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
        long now = clock.getAsLong();
        int since = lastQuit == null ? 0 : log.countAfter(lastQuit, now);
        ChatSummaryGate.Auto decision =
                ChatSummaryGate.decide(
                        lastQuit, now, limits.offlineMs(), since, limits.minMessages());
        if (decision != ChatSummaryGate.Auto.SEND) {
            return done(new Silent());
        }
        return summarize(log.lines(now));
    }

    public Manual manual(UUID playerId) {
        if (!available()) {
            return Manual.immediate(new Note(HubTexts.SUMMARY_OFF));
        }
        long now = clock.getAsLong();
        List<ChatLog.Line> lines = log.lines(now);
        if (lines.isEmpty()) {
            return Manual.immediate(new Note(HubTexts.SUMMARY_EMPTY));
        }
        if (!rate.tryAccept(playerId, now, limits.rateMs())) {
            int minutes = (int) Math.max(1L, limits.rateMs() / 60_000L);
            return Manual.immediate(new Note(HubTexts.summaryRateLimit(minutes)));
        }
        boolean cached = cacheHit(lines, now);
        return new Manual(!cached, summarize(lines));
    }

    private boolean available() {
        return limits.configEnabled() && models.get() != null;
    }

    private boolean cacheHit(List<ChatLog.Line> lines, long now) {
        if (lines.isEmpty()) {
            return false;
        }
        ChatLog.Line last = lines.get(lines.size() - 1);
        return cache.get(now, last.epochMs(), lines.size(), limits.cacheMs()).isPresent();
    }

    private CompletableFuture<Answer> summarize(List<ChatLog.Line> lines) {
        if (lines.isEmpty()) {
            return done(new Note(HubTexts.SUMMARY_EMPTY));
        }
        long newest = lines.get(lines.size() - 1).epochMs();
        int count = lines.size();
        long now = clock.getAsLong();
        synchronized (gate) {
            Optional<List<String>> hit = cache.get(now, newest, count, limits.cacheMs());
            if (hit.isPresent()) {
                return done(new Lines(hit.get()));
            }
            if (inFlight != null) {
                return inFlight;
            }
            CompletableFuture<Answer> created = new CompletableFuture<>();
            inFlight = created;
            List<ChatLog.Line> snapshot = List.copyOf(lines);
            executor.execute(
                    () -> {
                        Answer answer = callModel(snapshot);
                        synchronized (gate) {
                            if (inFlight == created) {
                                inFlight = null;
                            }
                        }
                        created.complete(answer);
                    });
            return created;
        }
    }

    private Answer callModel(List<ChatLog.Line> snapshot) {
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
            cache.put(clock.getAsLong(), newest, count, chat);
            return new Lines(chat);
        } catch (IOException ex) {
            return new Note(HubTexts.SUMMARY_FAIL);
        }
    }

    private static CompletableFuture<Answer> done(Answer answer) {
        return CompletableFuture.completedFuture(answer);
    }
}
