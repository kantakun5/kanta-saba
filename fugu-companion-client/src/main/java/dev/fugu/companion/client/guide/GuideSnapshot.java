package dev.fugu.companion.client.guide;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable adventure-guide snapshot carried by {@code fugu:guide_s2c} (B-287).
 *
 * <p>Self-validating: exactly 7 chapters ({@code ch1}..{@code ch7} in order) with 3 steps each,
 * {@code totalSteps} fixed at 21, {@code completedSteps} in 0..21 and equal to the number of done
 * steps, unique step ids, and a {@code nextStepId} that is empty only when every step is done and
 * otherwise names a known, not-yet-done step.
 */
public record GuideSnapshot(
        int completedSteps, int totalSteps, String nextStepId, List<GuideChapter> chapters) {
    public static final int TOTAL_STEPS = 21;
    public static final int CHAPTER_COUNT = 7;

    public GuideSnapshot {
        if (totalSteps != TOTAL_STEPS) {
            throw new IllegalArgumentException("totalSteps must be " + TOTAL_STEPS + ": " + totalSteps);
        }
        if (completedSteps < 0 || completedSteps > TOTAL_STEPS) {
            throw new IllegalArgumentException(
                    "completedSteps out of range 0.." + TOTAL_STEPS + ": " + completedSteps);
        }
        if (nextStepId == null) {
            throw new IllegalArgumentException("nextStepId must not be null");
        }
        if (nextStepId.length() > GuideStep.MAX_ID_LENGTH) {
            throw new IllegalArgumentException("nextStepId exceeds "
                    + GuideStep.MAX_ID_LENGTH + " chars: " + nextStepId.length());
        }
        GuideStep.requireNoControlChars(nextStepId, "nextStepId");
        if (chapters == null) {
            throw new IllegalArgumentException("chapters must not be null");
        }
        if (chapters.size() != CHAPTER_COUNT) {
            throw new IllegalArgumentException(
                    "chapters must contain exactly " + CHAPTER_COUNT + ": " + chapters.size());
        }
        List<GuideChapter> copy = new ArrayList<>(CHAPTER_COUNT);
        Set<String> stepIds = new HashSet<>();
        int doneCount = 0;
        for (int i = 0; i < CHAPTER_COUNT; i++) {
            GuideChapter chapter = chapters.get(i);
            if (chapter == null) {
                throw new IllegalArgumentException("chapters must not contain null");
            }
            String expectedId = "ch" + (i + 1);
            if (!expectedId.equals(chapter.id())) {
                throw new IllegalArgumentException(
                        "chapter at index " + i + " must be " + expectedId + ": " + chapter.id());
            }
            for (GuideStep step : chapter.steps()) {
                if (!stepIds.add(step.id())) {
                    throw new IllegalArgumentException("duplicate step id: " + step.id());
                }
                if (step.done()) {
                    doneCount++;
                }
            }
            copy.add(chapter);
        }
        if (completedSteps != doneCount) {
            throw new IllegalArgumentException(
                    "completedSteps=" + completedSteps + " disagrees with done step count " + doneCount);
        }
        if (completedSteps == TOTAL_STEPS) {
            if (!nextStepId.isEmpty()) {
                throw new IllegalArgumentException(
                        "nextStepId must be empty when all steps are done: " + nextStepId);
            }
        } else {
            GuideStep next = null;
            for (GuideChapter chapter : copy) {
                for (GuideStep step : chapter.steps()) {
                    if (step.id().equals(nextStepId)) {
                        next = step;
                    }
                }
            }
            if (next == null) {
                throw new IllegalArgumentException("nextStepId is not a known step: " + nextStepId);
            }
            if (next.done()) {
                throw new IllegalArgumentException("nextStepId points at a done step: " + nextStepId);
            }
        }
        chapters = List.copyOf(copy);
    }

    public boolean isComplete() {
        return completedSteps == TOTAL_STEPS;
    }

    /** The next step to tackle, or empty when every step is done. */
    public Optional<GuideStep> nextStep() {
        if (nextStepId.isEmpty()) {
            return Optional.empty();
        }
        return findStep(nextStepId);
    }

    public Optional<GuideStep> findStep(String stepId) {
        if (stepId == null) {
            return Optional.empty();
        }
        for (GuideChapter chapter : chapters) {
            for (GuideStep step : chapter.steps()) {
                if (step.id().equals(stepId)) {
                    return Optional.of(step);
                }
            }
        }
        return Optional.empty();
    }

    /** Index (0..6) of the chapter owning {@code stepId}, or -1 when unknown. */
    public int chapterIndexOf(String stepId) {
        if (stepId == null) {
            return -1;
        }
        for (int i = 0; i < chapters.size(); i++) {
            if (stepId.startsWith(chapters.get(i).id() + "/")) {
                return i;
            }
        }
        return -1;
    }
}
