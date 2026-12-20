package dev.fugu.playerux.guide;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * プレイヤーごとの冒険ガイド進行状態（{@code plugins/FuguPlayerUx/guide.yml}、schema-version 1）。
 * 全ミューテータはステート自身への synchronized とし、ストアのスナップショットも同じロック下で
 * コピーするため、バックグラウンドライターが半端な遷移を観測しない。
 *
 * <p>章ゴール完了は「その章の3ステップすべて達成」から導出する。{@code announcedGoals} /
 * {@code allAnnounced} はチャット通知をプレイヤー生涯1回に留めるための永続化済みフラグ。
 */
public final class GuideState {

    /** Immutable copy used for persistence snapshots and unit-test assertions. */
    public record Snapshot(
            UUID playerId,
            List<String> doneSteps,
            List<String> announcedGoals,
            boolean allAnnounced) {}

    private final UUID playerId;
    private final Set<String> doneSteps = new LinkedHashSet<>();
    private final Set<String> announcedGoals = new LinkedHashSet<>();
    private boolean allAnnounced;

    public GuideState(UUID playerId) {
        this.playerId = playerId;
    }

    private GuideState(Snapshot s) {
        this.playerId = s.playerId();
        this.doneSteps.addAll(s.doneSteps());
        this.announcedGoals.addAll(s.announcedGoals());
        this.allAnnounced = s.allAnnounced();
    }

    static GuideState fromSnapshot(Snapshot s) {
        return new GuideState(s);
    }

    public UUID playerId() {
        return playerId;
    }

    public synchronized Snapshot snapshot() {
        // 保存時はカタログ順（ALL_STEPS 順）に正規化し、差分を読みやすくする。
        List<String> orderedDone = new ArrayList<>(doneSteps.size());
        for (String stepId : AdventureGuideSteps.ALL_STEPS) {
            if (doneSteps.contains(stepId)) {
                orderedDone.add(stepId);
            }
        }
        List<String> orderedGoals = new ArrayList<>(announcedGoals.size());
        for (String chapterId : AdventureGuideSteps.CHAPTER_IDS) {
            if (announcedGoals.contains(chapterId)) {
                orderedGoals.add(chapterId);
            }
        }
        return new Snapshot(
                playerId, List.copyOf(orderedDone), List.copyOf(orderedGoals), allAnnounced);
    }

    /**
     * ステップ達成の遷移結果（1ロック内で確定した判定）。
     *
     * @param newlyMarked 今回の呼び出しで初めて達成として記録したか（既達成・未知IDは false）
     * @param chapterJustCompleted 今回の記録で章が初めて完了したか（ゴール付与対象はこのときのみ）
     * @param announceChapter 章完了チャットを今回送るべきか（完了遷移かつ未通知のときのみ）
     * @param announceAll 全章完了チャットを今回送るべきか（全章完了遷移かつ未通知のときのみ）
     */
    public record MarkTransition(
            boolean newlyMarked, boolean chapterJustCompleted, boolean announceChapter, boolean announceAll) {
        static final MarkTransition NOOP = new MarkTransition(false, false, false, false);
    }

    /** ステップ達成を記録する。既達成・未知IDの場合は false（no-op）。 */
    public synchronized boolean markDone(String stepId) {
        if (!GuideCatalog.isKnownStep(stepId)) {
            return false;
        }
        return doneSteps.add(stepId);
    }

    /**
     * ステップ達成を記録し、章完了・ゴール通知・全章通知の判定までを1つのロック内で原子的に行う。
     * 並行に別ステップが達成されても、章完了遷移（ゴール付与対象）はちょうど1回だけ報告される。
     * 既達成・未知IDの場合は {@link MarkTransition#NOOP}。
     */
    public synchronized MarkTransition applyStep(String stepId) {
        if (!GuideCatalog.isKnownStep(stepId) || doneSteps.contains(stepId)) {
            return MarkTransition.NOOP;
        }
        doneSteps.add(stepId);
        GuideCatalog.Chapter chapter = GuideCatalog.chapterOfStep(stepId).orElse(null);
        boolean chapterJustCompleted =
                chapter != null && GuideCatalog.isGoalDone(doneSteps, chapter);
        boolean announceChapter = false;
        if (chapterJustCompleted && !announcedGoals.contains(chapter.id())) {
            announcedGoals.add(chapter.id());
            announceChapter = true;
        }
        boolean announceAll = false;
        if (allChaptersCompleteInternal() && !allAnnounced) {
            allAnnounced = true;
            announceAll = true;
        }
        return new MarkTransition(true, chapterJustCompleted, announceChapter, announceAll);
    }

    private boolean allChaptersCompleteInternal() {
        for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
            if (!GuideCatalog.isGoalDone(doneSteps, chapter)) {
                return false;
            }
        }
        return true;
    }

    public synchronized boolean isDone(String stepId) {
        return stepId != null && doneSteps.contains(stepId);
    }

    public synchronized Set<String> doneStepsCopy() {
        return Set.copyOf(doneSteps);
    }

    public synchronized int doneCount() {
        return GuideCatalog.doneCount(doneSteps);
    }

    public synchronized boolean isChapterComplete(String chapterId) {
        return GuideCatalog.chapterById(chapterId)
                .map(chapter -> GuideCatalog.isGoalDone(doneSteps, chapter))
                .orElse(false);
    }

    public synchronized boolean allChaptersComplete() {
        for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
            if (!GuideCatalog.isGoalDone(doneSteps, chapter)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 章完了チャットの「1回だけ」フラグを立てる。初めて立ったときのみ true。
     * 呼び出し側（サービス）は章が実際に完了したときだけ呼ぶこと。
     */
    public synchronized boolean markGoalAnnounced(String chapterId) {
        if (!GuideCatalog.chapterById(chapterId).isPresent() || announcedGoals.contains(chapterId)) {
            return false;
        }
        announcedGoals.add(chapterId);
        return true;
    }

    public synchronized boolean isGoalAnnounced(String chapterId) {
        return chapterId != null && announcedGoals.contains(chapterId);
    }

    /** 全章完了チャットの「1回だけ」フラグを立てる。初めて立ったときのみ true。 */
    public synchronized boolean markAllAnnounced() {
        if (allAnnounced) {
            return false;
        }
        allAnnounced = true;
        return true;
    }

    public synchronized boolean allAnnounced() {
        return allAnnounced;
    }
}
