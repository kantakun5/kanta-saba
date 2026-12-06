package dev.fugu.villager;

import dev.fugu.villager.TraderHaggleRules.HaggleConfig;
import dev.fugu.villager.TraderHaggleStore.HaggleState;
import dev.fugu.villager.TraderPersonality.HaggleDecision;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Orchestrates daily AI haggle turns, cooldowns, per-player concurrency locks, trade speech
 * reactions, and atomic persistence.
 */
public final class TraderHaggleService {
    public record TalkOutcome(boolean accepted, String notice, HaggleState state) {}

    private final TraderHaggleStore store;
    private final TraderAiClient aiClient;
    private final HaggleConfig config;
    private final Executor mainThreadExecutor;
    private final Clock clock;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastTalkAtMs = new ConcurrentHashMap<>();

    public TraderHaggleService(
            JavaPlugin plugin,
            TraderHaggleStore store,
            TraderAiClient aiClient,
            HaggleConfig config) {
        this(
                store,
                aiClient,
                config,
                task -> Bukkit.getScheduler().runTask(plugin, task),
                Clock.systemUTC());
    }

    TraderHaggleService(
            TraderHaggleStore store,
            TraderAiClient aiClient,
            HaggleConfig config,
            Executor mainThreadExecutor,
            Clock clock) {
        this.store = store;
        this.aiClient = aiClient;
        this.config = config == null ? HaggleConfig.defaults() : config;
        this.mainThreadExecutor = mainThreadExecutor == null ? Runnable::run : mainThreadExecutor;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public HaggleConfig config() {
        return config;
    }

    public String currentDayKey() {
        return TraderRestockService.dayKey(clock.instant());
    }

    public int haggleDiscountBps(UUID playerId, String traderId, int tier) {
        if (!config.enabled() || playerId == null || traderId == null) {
            return 0;
        }
        HaggleState st = store.getOrDefault(currentDayKey(), playerId, traderId, tier);
        return TraderHaggleRules.clampTotalDiscountBps(
                st.discountBps(), config.maxDiscountBps(), config.maxMarkupBps());
    }

    public HaggleState stateOf(UUID playerId, TraderDefinition def, int tier) {
        if (playerId == null || def == null) {
            return HaggleState.initial(tier);
        }
        String day = currentDayKey();
        HaggleState st = store.getOrDefault(day, playerId, def.id(), tier);
        if (st.lastSpeech().isBlank()) {
            TraderPersonality p = TraderPersonality.forTrader(def.id(), def.name(), def.genre());
            st = new HaggleState(
                    st.mood(),
                    st.discountBps(),
                    st.turnsUsed(),
                    st.locked(),
                    p.greeting(tier, st.mood()),
                    st.locked() ? "ANNOYED" : "NEUTRAL",
                    st.chatLog());
            store.updateSpeechInMemory(day, playerId, def.id(), st);
        }
        return st;
    }

    public HaggleState recordReaction(
            UUID playerId, TraderDefinition def, int tier, String speech, String emotion) {
        if (playerId == null || def == null) {
            return HaggleState.initial(tier);
        }
        String day = currentDayKey();
        HaggleState st = stateOf(playerId, def, tier);
        String cleanSpeech = TraderHaggleRules.sanitizeReply(speech, 140);
        String normEmotion = TraderHaggleRules.normalizeEmotion(emotion);
        HaggleState next =
                new HaggleState(
                        st.mood(),
                        st.discountBps(),
                        st.turnsUsed(),
                        st.locked(),
                        cleanSpeech,
                        normEmotion,
                        st.chatLog())
                        .appendChat(def.name(), cleanSpeech, false);
        store.updateSpeechInMemory(day, playerId, def.id(), next);
        return next;
    }

    public void submitTalk(
            Player player,
            TraderDefinition def,
            int tier,
            String rawInput,
            Consumer<TalkOutcome> onComplete) {
        if (player == null || def == null) {
            if (onComplete != null) {
                onComplete.accept(new TalkOutcome(false, "対象が無効です", HaggleState.initial(tier)));
            }
            return;
        }
        submitTalk(player.getUniqueId(), player.getName(), def, tier, rawInput, onComplete);
    }

    void submitTalk(
            UUID playerId,
            String playerName,
            TraderDefinition def,
            int tier,
            String rawInput,
            Consumer<TalkOutcome> onComplete) {
        String day = currentDayKey();
        HaggleState current = stateOf(playerId, def, tier);
        TraderPersonality persona = TraderPersonality.forTrader(def.id(), def.name(), def.genre());

        if (!config.enabled()) {
            finish(onComplete, new TalkOutcome(false, "交渉機能は現在無効です", current));
            return;
        }
        String cleanInput = TraderHaggleRules.sanitizeInput(rawInput, config.maxInputChars());
        if (cleanInput.isBlank()) {
            finish(onComplete, new TalkOutcome(false, "メッセージを入力してください", current));
            return;
        }
        if (current.locked() || current.turnsUsed() >= config.maxTurnsPerDay()) {
            HaggleState lockedState =
                    new HaggleState(
                            current.mood(),
                            current.discountBps(),
                            current.turnsUsed(),
                            true,
                            persona.lockedSpeech(),
                            "ANNOYED",
                            current.chatLog())
                            .appendChat(playerName, cleanInput, true)
                            .appendChat(def.name(), persona.lockedSpeech(), false);
            store.putAndSave(day, playerId, def.id(), lockedState);
            finish(
                    onComplete,
                    new TalkOutcome(false, "本日の交渉回数は上限に達しました", lockedState));
            return;
        }
        long nowMs = clock.millis();
        Long prevAt = lastTalkAtMs.get(playerId);
        if (prevAt != null && nowMs - prevAt < config.cooldownMs()) {
            finish(onComplete, new TalkOutcome(false, "少し間を置いてから話しかけてください", current));
            return;
        }
        if (inFlight.putIfAbsent(playerId, Boolean.TRUE) != null) {
            finish(onComplete, new TalkOutcome(false, "相手の返答を待っています…", current));
            return;
        }
        lastTalkAtMs.put(playerId, nowMs);
        try {
            aiClient.negotiateAsync(
                            persona,
                            tier,
                            current.mood(),
                            current.discountBps(),
                            current.turnsUsed(),
                            config.maxTurnsPerDay(),
                            cleanInput,
                            current.chatLog(),
                            featuredItemNames(def))
                    .whenComplete(
                            (decision, error) -> {
                                try {
                                    mainThreadExecutor.execute(
                                            () -> {
                                                TalkOutcome outcome = null;
                                                try {
                                                    String nowDay = currentDayKey();
                                                    if (!day.equals(nowDay)) {
                                                        HaggleState fresh =
                                                                store.getOrDefault(
                                                                        nowDay,
                                                                        playerId,
                                                                        def.id(),
                                                                        tier);
                                                        outcome =
                                                                new TalkOutcome(
                                                                        false,
                                                                        "営業日が切り替わりました。もう一度話しかけてください",
                                                                        fresh);
                                                    } else {
                                                        HaggleState latest =
                                                                store.getOrDefault(
                                                                        day, playerId, def.id(), tier);
                                                        if (latest.locked()
                                                                || latest.turnsUsed()
                                                                        >= config.maxTurnsPerDay()) {
                                                            outcome =
                                                                    new TalkOutcome(
                                                                            false,
                                                                            "本日の交渉回数は上限に達しました",
                                                                            latest);
                                                        } else {
                                                            HaggleDecision useDecision =
                                                                    decision != null
                                                                            ? decision
                                                                            : persona.fallbackNegotiate(
                                                                                    cleanInput,
                                                                                    latest.mood(),
                                                                                    latest.discountBps(),
                                                                                    latest.turnsUsed(),
                                                                                    config.maxTurnsPerDay(),
                                                                                    tier);
                                                            int nextTurns = latest.turnsUsed() + 1;
                                                            int nextMood =
                                                                    TraderHaggleRules.clampMood(
                                                                            latest.mood() + useDecision.moodDelta());
                                                            int nextDiscount =
                                                                    TraderHaggleRules.clampTotalDiscountBps(
                                                                            latest.discountBps()
                                                                                    + useDecision.discountDeltaBps(),
                                                                            config.maxDiscountBps(),
                                                                            config.maxMarkupBps());
                                                            boolean moodBroken =
                                                                    nextMood <= TraderHaggleRules.BREAKDOWN_MOOD_THRESHOLD;
                                                            if (moodBroken) {
                                                                nextDiscount =
                                                                        Math.max(
                                                                                -config.maxMarkupBps(),
                                                                                Math.min(0, nextDiscount));
                                                            }
                                                            boolean locked =
                                                                    moodBroken
                                                                            || nextTurns >= config.maxTurnsPerDay();
                                                            String emotion =
                                                                    moodBroken
                                                                            ? "ANNOYED"
                                                                            : useDecision.emotion();
                                                            String reply = useDecision.reply();
                                                            HaggleState updated =
                                                                    new HaggleState(
                                                                                    nextMood,
                                                                                    nextDiscount,
                                                                                    nextTurns,
                                                                                    locked,
                                                                                    reply,
                                                                                    emotion,
                                                                                    latest.chatLog())
                                                                            .appendChat(playerName, cleanInput, true)
                                                                            .appendChat(def.name(), reply, false);
                                                            store.putAndSave(day, playerId, def.id(), updated);
                                                            String notice =
                                                                    moodBroken
                                                                            ? "交渉決裂！機嫌を損ねて本日の値引きが消滅しました"
                                                                            : "";
                                                            outcome = new TalkOutcome(true, notice, updated);
                                                        }
                                                    }
                                                } finally {
                                                    inFlight.remove(playerId);
                                                }
                                                if (outcome != null) {
                                                    finish(onComplete, outcome);
                                                }
                                            });
                                } catch (RuntimeException ex) {
                                    inFlight.remove(playerId);
                                    finish(onComplete, new TalkOutcome(false, "交渉処理に失敗しました", current));
                                }
                            });
        } catch (RuntimeException ex) {
            inFlight.remove(playerId);
            finish(onComplete, new TalkOutcome(false, "交渉処理に失敗しました", current));
        }
    }

    public boolean isInFlight(UUID playerId) {
        return playerId != null && inFlight.containsKey(playerId);
    }

    public void resetPlayer(UUID playerId, String traderId) {
        if (playerId == null) {
            return;
        }
        lastTalkAtMs.remove(playerId);
        store.reset(currentDayKey(), playerId, traderId);
    }

    static java.util.List<String> featuredItemNames(TraderDefinition def) {
        if (def == null || def.items().isEmpty()) {
            return java.util.List.of();
        }
        java.util.List<String> names = new java.util.ArrayList<>();
        for (TraderItem item : def.items()) {
            if (item == null) {
                continue;
            }
            String label;
            if (item.isBag()) {
                label = item.bagRarity() + "バッグ";
            } else if (item.potionType() != null && !item.potionType().isBlank()) {
                label = item.potionType().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
            } else if (item.material() != null) {
                label = item.material().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
            } else {
                continue;
            }
            if (!names.contains(label)) {
                names.add(label);
            }
            if (names.size() >= 6) {
                break;
            }
        }
        return java.util.List.copyOf(names);
    }

    private static void finish(Consumer<TalkOutcome> cb, TalkOutcome outcome) {
        if (cb != null) {
            cb.accept(outcome);
        }
    }
}
