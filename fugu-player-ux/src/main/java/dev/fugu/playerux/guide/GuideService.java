package dev.fugu.playerux.guide;

import dev.fugu.api.guide.AdventureGuideSink;
import dev.fugu.api.guide.AdventureGuideSteps;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * B-287「冒険ガイド」の進行サービス（{@link AdventureGuideSink} 実装）。
 *
 * <p>固定契約: 任意スレッドから安全に呼ばれる（既知ステップのみ受理・既達成は no-op・並行重複でも
 * 1回だけ記録）。状態はまず {@link GuideStore} へ永続化し、保存完了（{@code saveAsync()} の
 * future 完了）後にメインスレッド（{@link TaskPort} 経由）で実績 criteria を付与する。
 * 保存の例外時もログしたうえで criteria 付与へ進む（呼び出し元は巻き込まない）。
 * 3ステップ全達成で章ゴールも付与し、章完了チャットはプレイヤー生涯1回（永続化済みフラグ）、
 * 全7章完了チャットも1回だけ送る。章完了遷移とゴール／通知の判定は {@link GuideState} の
 * 1ロック内（{@link GuideState#applyStep(String)}）で原子的に確定するため、並行呼び出しでも
 * ゴール付与・通知は二重にならない。
 *
 * <p>{@link #syncOnJoin(UUID)} は保存済みステップ/ゴールの criteria を再付与するだけで、
 * 既存プラグイン状態の走査や過去分の遡及判定は一切しない。ガイド無効・未知ID・例外時は
 * no-op/ログのみで呼び出し元に影響させない（例外を投げない）。
 */
public final class GuideService implements AdventureGuideSink, Listener {

    /** メインスレッドへのディスパッチ（本番は Bukkit scheduler、テストはインライン実行）。 */
    @FunctionalInterface
    public interface TaskPort {
        void sync(Runnable task);
    }

    /** 実績 criteria 付与ポート（本番は {@code awardCriteria("done")}、テストは記録のみ）。アドバンスメント未登録時はログのみ。 */
    @FunctionalInterface
    public interface CriteriaAwarder {
        void award(UUID playerId, String advancementKey);
    }

    /** チャット送信ポート（本番はオンライン確認付きでプレイヤーへ送信、テストは記録のみ）。 */
    @FunctionalInterface
    public interface ChatPort {
        void say(UUID playerId, String message);
    }

    public static final String CHAPTER_DONE_CHAT_TEMPLATE =
            "[冒険ガイド] 第%d章「%s」を完了！報酬は実績報酬として付与されます。次は /guide";
    public static final String ALL_DONE_CHAT =
            "[冒険ガイド] 全7章を完了しました！長旅お疲れさまです。次は /guide status で振り返れます。";

    private final GuideStore store;
    private final boolean enabled;
    private final TaskPort tasks;
    private final CriteriaAwarder awarder;
    private final ChatPort chat;
    private final Logger logger;

    public GuideService(
            GuideStore store,
            boolean enabled,
            TaskPort tasks,
            CriteriaAwarder awarder,
            ChatPort chat,
            Logger logger) {
        this.store = store;
        this.enabled = enabled;
        this.tasks = tasks;
        this.awarder = awarder;
        this.chat = chat;
        this.logger = logger == null ? Logger.getLogger(GuideService.class.getName()) : logger;
    }

    public boolean enabled() {
        return enabled;
    }

    public GuideStore store() {
        return store;
    }

    // ------------------------------------------------------------------ sink

    @Override
    public void markStep(UUID playerId, String stepId) {
        try {
            if (!enabled || playerId == null || stepId == null || stepId.isBlank()) {
                return;
            }
            String normalized = stepId.trim();
            if (!GuideCatalog.isKnownStep(normalized)) {
                return;
            }
            GuideState state = store.getOrCreate(playerId);
            // 章完了遷移・ゴール通知・全章通知は GuideState の1ロック内で原子的に確定する
            // （旧実装: markDone→完了判定→通知フラグ立てが非原子で、並行時にゴール付与が重複し得た）。
            GuideState.MarkTransition transition = state.applyStep(normalized);
            if (!transition.newlyMarked()) {
                return; // 既達成は no-op（並行重複でも記録・付与は1回だけ）
            }
            GuideCatalog.Chapter chapter =
                    GuideCatalog.chapterOfStep(normalized).orElse(null);
            // ゴール付与対象は「今回の記録で章が完了した」遷移のときのみ（付与対象リストを確定済み）。
            String chapterGoalKey =
                    transition.chapterJustCompleted() && chapter != null
                            ? chapter.goalAdvancementKey()
                            : null;
            String stepKey = AdventureGuideSteps.stepAdvancementKey(normalized);
            String chapterChat =
                    transition.announceChapter() && chapter != null
                            ? CHAPTER_DONE_CHAT_TEMPLATE.formatted(
                                    chapter.number(), chapter.title())
                            : null;
            boolean announceAll = transition.announceAll();
            Runnable awardAndChat =
                    () -> {
                        try {
                            awarder.award(playerId, stepKey);
                            if (chapterGoalKey != null) {
                                awarder.award(playerId, chapterGoalKey);
                            }
                            if (chapterChat != null) {
                                chat.say(playerId, chapterChat);
                            }
                            if (announceAll) {
                                chat.say(playerId, ALL_DONE_CHAT);
                            }
                        } catch (Throwable ex) {
                            logger.log(Level.WARNING, "guide award/chat failed", ex);
                        }
                    };
            // criteria 付与の前に永続化し、保存完了後にメインスレッドで付与する（保存済み状態を正本にする）。
            // saveAsync() は通常、書込失敗も内部で握りつぶして通常完了するが、例外完了時も
            // ログしたうえで criteria 付与へ進める（進捗の在セッション付与を落とさない。仕様判断）。
            CompletableFuture<Void> saved;
            try {
                saved = store.saveAsync();
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "guide saveAsync failed; awarding criteria anyway", ex);
                tasks.sync(awardAndChat);
                return;
            }
            if (saved == null) {
                tasks.sync(awardAndChat);
                return;
            }
            saved.whenComplete(
                    (unused, ex) -> {
                        if (ex != null) {
                            logger.log(
                                    Level.WARNING,
                                    "guide saveAsync completed exceptionally; awarding criteria anyway",
                                    ex);
                        }
                        try {
                            tasks.sync(awardAndChat);
                        } catch (Throwable dispatchEx) {
                            logger.log(Level.WARNING, "guide award dispatch failed", dispatchEx);
                        }
                    });
        } catch (Throwable ex) {
            // 呼び出し元（他プラグインの成功処理）を巻き込まない。
            logger.log(Level.FINE, "guide markStep failed", ex);
        }
    }

    // ------------------------------------------------------------------ join sync

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (event != null && event.getPlayer() != null) {
            syncOnJoin(event.getPlayer().getUniqueId());
        }
    }

    /**
     * 参加時に保存済み達成ステップ/ゴールの criteria を再付与するだけ。
     * 既存プラグイン状態は走査しない（遡及なし）。保存済みエントリが無いプレイヤーは何もしない。
     */
    public void syncOnJoin(UUID playerId) {
        try {
            if (!enabled || playerId == null) {
                return;
            }
            Optional<GuideState> found = store.get(playerId);
            if (found.isEmpty()) {
                return;
            }
            GuideState state = found.get();
            Set<String> done = state.doneStepsCopy();
            if (done.isEmpty()) {
                return;
            }
            tasks.sync(
                    () -> {
                        try {
                            for (String stepId : AdventureGuideSteps.ALL_STEPS) {
                                if (done.contains(stepId)) {
                                    awarder.award(
                                            playerId,
                                            AdventureGuideSteps.stepAdvancementKey(stepId));
                                }
                            }
                            for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
                                if (GuideCatalog.isGoalDone(done, chapter)) {
                                    awarder.award(playerId, chapter.goalAdvancementKey());
                                }
                            }
                        } catch (Throwable ex) {
                            logger.log(Level.WARNING, "guide join sync failed", ex);
                        }
                    });
        } catch (Throwable ex) {
            logger.log(Level.FINE, "guide syncOnJoin failed", ex);
        }
    }

    // ------------------------------------------------------------------ read views

    public boolean isDone(UUID playerId, String stepId) {
        if (playerId == null) {
            return false;
        }
        return store.get(playerId).map(s -> s.isDone(stepId)).orElse(false);
    }

    /** 達成済みステップIDのコピー（未記録プレイヤーは空集合）。 */
    public Set<String> doneSteps(UUID playerId) {
        if (playerId == null) {
            return Set.of();
        }
        return store.get(playerId).map(GuideState::doneStepsCopy).orElse(Set.of());
    }

    public int completedSteps(UUID playerId) {
        return doneSteps(playerId).size();
    }

    public boolean isGoalDone(UUID playerId, String chapterId) {
        GuideCatalog.Chapter chapter =
                GuideCatalog.chapterById(chapterId).orElse(null);
        return chapter != null && GuideCatalog.isGoalDone(doneSteps(playerId), chapter);
    }

    /** 未達成の最初のステップ（章順）。全完了時は empty。 */
    public Optional<GuideCatalog.Step> nextStep(UUID playerId) {
        return GuideCatalog.nextStep(doneSteps(playerId));
    }
}
