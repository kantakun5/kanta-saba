package dev.fugu.companion.client.guide;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * One chapter of the adventure guide (B-287): immutable, self-validating.
 *
 * <p>A chapter carries exactly 3 steps whose ids are prefixed with this chapter's id
 * ({@code ch1/…} for chapter {@code ch1}), an icon matching {@code ^minecraft:[a-z0-9_]+$}, and a
 * {@code goalDone} flag that must agree with "all 3 steps done" (the chapter goal is derived from
 * its steps, design §4.3).
 */
public record GuideChapter(
        String id, String title, String subtitle, String icon, boolean goalDone, List<GuideStep> steps) {
    public static final int MAX_TITLE_LENGTH = 48;
    public static final int MAX_SUBTITLE_LENGTH = 48;
    public static final int EXPECTED_STEP_COUNT = 3;

    private static final Pattern CHAPTER_ID_PATTERN = Pattern.compile("^ch[1-7]$");
    private static final Pattern ICON_PATTERN = Pattern.compile("^minecraft:[a-z0-9_]+$");

    public GuideChapter {
        if (id == null || !CHAPTER_ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid guide chapter id: " + id);
        }
        GuideStep.requireText(title, MAX_TITLE_LENGTH, "title");
        GuideStep.requireText(subtitle, MAX_SUBTITLE_LENGTH, "subtitle");
        if (icon == null || !ICON_PATTERN.matcher(icon).matches()) {
            throw new IllegalArgumentException("invalid guide chapter icon: " + icon);
        }
        if (steps == null) {
            throw new IllegalArgumentException("steps must not be null");
        }
        if (steps.size() != EXPECTED_STEP_COUNT) {
            throw new IllegalArgumentException(
                    "chapter " + id + " must have exactly " + EXPECTED_STEP_COUNT
                            + " steps: " + steps.size());
        }
        List<GuideStep> copy = new ArrayList<>(steps.size());
        for (GuideStep step : steps) {
            if (step == null) {
                throw new IllegalArgumentException("steps must not contain null");
            }
            if (!step.id().startsWith(id + "/")) {
                throw new IllegalArgumentException(
                        "step " + step.id() + " does not belong to chapter " + id);
            }
            copy.add(step);
        }
        steps = List.copyOf(copy);
        boolean allDone = copy.stream().allMatch(GuideStep::done);
        if (goalDone != allDone) {
            throw new IllegalArgumentException(
                    "chapter " + id + " goalDone=" + goalDone + " disagrees with step states");
        }
    }

    /** Number of completed steps in this chapter (0..3). */
    public int doneCount() {
        int count = 0;
        for (GuideStep step : steps) {
            if (step.done()) {
                count++;
            }
        }
        return count;
    }
}
