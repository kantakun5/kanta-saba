package dev.fugu.life.core;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Deterministic daily-quest drawing (spec 3.2.3 / 6.1(6)). Fully deterministic:
 * seed = SHA-256(dayKey:playerUuid:questDefVersion:rerollCount), digest =
 * SHA-256(seedBytes || slot i32be || step i32be), idx = u64(digest[0..8]) mod |C|.
 * Standard generation and reroll always use step 0.
 */
public final class LifeQuestDrawer {
    public static final int MAX_DRAW_STEP = 15;
    private static final Pattern TEMPLATE_ID_PATTERN = Pattern.compile("^[a-z0-9_.-]{1,64}$");

    private LifeQuestDrawer() {
    }

    public enum QuestTier {
        BEGINNER,
        INTERMEDIATE,
        EXPERT;

        public int ordinalValue() {
            return ordinal();
        }

        public static QuestTier fromOrdinal(int ordinal) {
            QuestTier[] values = values();
            if (ordinal < 0 || ordinal >= values.length) {
                throw new IllegalArgumentException("tier ordinal: " + ordinal);
            }
            return values[ordinal];
        }
    }

    public record QuestCandidate(QuestTier tier, LifeJobId jobId, String templateId,
                                 int goal, long rewardMinor, long rewardXp) {
        public QuestCandidate {
            Objects.requireNonNull(tier, "tier");
            Objects.requireNonNull(jobId, "jobId");
            Objects.requireNonNull(templateId, "templateId");
            if (!TEMPLATE_ID_PATTERN.matcher(templateId).matches()) {
                throw new IllegalArgumentException("templateId: " + templateId);
            }
            if (goal < 1) {
                throw new IllegalArgumentException("goal must be >= 1");
            }
            if (rewardMinor < 0L || rewardXp < 0L) {
                throw new IllegalArgumentException("reward must be >= 0");
            }
        }

        public int tierOrdinal() {
            return tier.ordinal();
        }

        public int jobOrdinal() {
            return jobId.ordinal();
        }
    }

    public static final class InsufficientCandidatesException extends IllegalArgumentException {
        public InsufficientCandidatesException(String message) {
            super(message);
        }
    }

    public record DrawResult(QuestCandidate candidate, int slot, int step, int candidateCount,
                             String digestSha256Hex, BigInteger u64, int idx) {
    }

    public static Comparator<QuestCandidate> canonicalOrder() {
        return Comparator.comparingInt(QuestCandidate::tierOrdinal)
                .thenComparingInt(QuestCandidate::jobOrdinal)
                .thenComparing(QuestCandidate::templateId);
    }

    /** Stable canonical sort (tier, job, templateId unsigned ASCII order) with duplicate rejection. */
    public static List<QuestCandidate> normalizeCatalog(List<QuestCandidate> catalog) {
        Objects.requireNonNull(catalog, "catalog");
        List<QuestCandidate> sorted = new ArrayList<>(catalog);
        sorted.sort(canonicalOrder());
        Set<String> seenTemplates = new HashSet<>();
        for (QuestCandidate candidate : sorted) {
            Objects.requireNonNull(candidate, "candidate");
            if (!seenTemplates.add(candidate.templateId())) {
                throw new IllegalArgumentException("duplicate templateId: " + candidate.templateId());
            }
        }
        return List.copyOf(sorted);
    }

    /**
     * SHA-256 over the canonical serialization of questDefVersion plus every sorted
     * candidate {@code (tier, jobId, templateId, goal, rewardMinor, rewardXp)},
     * one {@code tier|jobOrdinal|templateId|goal|rewardMinor|rewardXp} line each.
     */
    public static String catalogFingerprintSha256(int questDefVersion, List<QuestCandidate> catalog) {
        if (questDefVersion < 1) {
            throw new IllegalArgumentException("questDefVersion must be >= 1");
        }
        List<QuestCandidate> sorted = normalizeCatalog(catalog);
        StringBuilder sb = new StringBuilder();
        sb.append("life-quest-catalog:v1:").append(questDefVersion).append('\n');
        for (QuestCandidate c : sorted) {
            sb.append(c.tierOrdinal()).append('|')
                    .append(c.jobOrdinal()).append('|')
                    .append(c.templateId()).append('|')
                    .append(c.goal()).append('|')
                    .append(c.rewardMinor()).append('|')
                    .append(c.rewardXp()).append('\n');
        }
        return HexFormat.of().formatHex(sha256(sb.toString().getBytes(StandardCharsets.UTF_8)));
    }

    public static byte[] seedBytes(String dayKey, UUID playerUuid, int questDefVersion, int rerollCount) {
        if (!LifePayoutCalculator.isValidDayKey(dayKey)) {
            throw new IllegalArgumentException("dayKey: " + dayKey);
        }
        Objects.requireNonNull(playerUuid, "playerUuid");
        if (questDefVersion < 1) {
            throw new IllegalArgumentException("questDefVersion must be >= 1");
        }
        if (rerollCount != 0 && rerollCount != 1) {
            throw new IllegalArgumentException("rerollCount must be 0 or 1");
        }
        String seedInput = dayKey + ":" + playerUuid.toString().toLowerCase(Locale.ROOT)
                + ":" + questDefVersion + ":" + rerollCount;
        return sha256(seedInput.getBytes(StandardCharsets.UTF_8));
    }

    public static String seedInput(String dayKey, UUID playerUuid, int questDefVersion, int rerollCount) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return dayKey + ":" + playerUuid.toString().toLowerCase(Locale.ROOT)
                + ":" + questDefVersion + ":" + rerollCount;
    }

    /** Draws one candidate from an already filtered, canonically sorted candidate list. */
    public static DrawResult draw(byte[] seedBytes, int slot, int step, List<QuestCandidate> candidates) {
        Objects.requireNonNull(seedBytes, "seedBytes");
        if (seedBytes.length != 32) {
            throw new IllegalArgumentException("seedBytes must be 32 bytes");
        }
        if (slot < 0 || slot > 2) {
            throw new IllegalArgumentException("slot: " + slot);
        }
        if (step < 0 || step > MAX_DRAW_STEP) {
            throw new InsufficientCandidatesException("DRAW_EXHAUSTED: step " + step);
        }
        Objects.requireNonNull(candidates, "candidates");
        if (candidates.isEmpty()) {
            throw new InsufficientCandidatesException("empty candidate list for slot " + slot);
        }
        byte[] drawInput = new byte[40];
        System.arraycopy(seedBytes, 0, drawInput, 0, 32);
        putInt32Be(drawInput, 32, slot);
        putInt32Be(drawInput, 36, step);
        byte[] digest = sha256(drawInput);
        BigInteger u64 = new BigInteger(1, copyOf(digest, 8));
        int idx = u64.mod(BigInteger.valueOf((long) candidates.size())).intValueExact();
        return new DrawResult(candidates.get(idx), slot, step, candidates.size(),
                HexFormat.of().formatHex(digest), u64, idx);
    }

    private static byte[] copyOf(byte[] bytes, int length) {
        byte[] out = new byte[length];
        System.arraycopy(bytes, 0, out, 0, length);
        return out;
    }

    private static void putInt32Be(byte[] out, int offset, int value) {
        out[offset] = (byte) (value >>> 24);
        out[offset + 1] = (byte) (value >>> 16);
        out[offset + 2] = (byte) (value >>> 8);
        out[offset + 3] = (byte) value;
    }

    /**
     * Filters by tier == slot, then the frozen initial-main scope (slot 0 uses
     * initialMain0 only, slot 1 uses initialMain1 only, slot 2 all jobs), then
     * exclusion. {@code normalizedCatalog} must be canonically sorted;
     * {@link #drawInitial} / {@link #drawReroll} apply the full contract.
     */
    public static List<QuestCandidate> filterCandidates(List<QuestCandidate> normalizedCatalog, int slot,
                                                          LifeJobId initialMain0, LifeJobId initialMain1,
                                                          Collection<String> excludedTemplateIds) {
        Objects.requireNonNull(normalizedCatalog, "normalizedCatalog");
        if (slot < 0 || slot > 2) {
            throw new IllegalArgumentException("slot: " + slot);
        }
        LifeJobId scopedJob = null;
        if (slot == 0) {
            scopedJob = initialMain0;
        } else if (slot == 1) {
            scopedJob = initialMain1;
        }
        Set<String> excluded = excludedTemplateIds == null ? Set.of() : new HashSet<>(excludedTemplateIds);
        List<QuestCandidate> out = new ArrayList<>();
        for (QuestCandidate candidate : normalizedCatalog) {
            if (candidate.tierOrdinal() != slot) {
                continue;
            }
            if (scopedJob != null && candidate.jobId() != scopedJob) {
                continue;
            }
            if (excluded.contains(candidate.templateId())) {
                continue;
            }
            out.add(candidate);
        }
        return List.copyOf(out);
    }

    /**
     * Initial generation (rerollCount 0, step 0 per slot). Earlier slots' templateIds
     * are excluded from later slots. Throws without partial results when any slot is empty.
     */
    public static List<QuestCandidate> drawInitial(String dayKey, UUID playerUuid, int questDefVersion,
                                                     LifeJobId initialMain0, LifeJobId initialMain1,
                                                     List<QuestCandidate> catalog) {
        List<QuestCandidate> normalized = normalizeCatalog(catalog);
        byte[] seed = seedBytes(dayKey, playerUuid, questDefVersion, 0);
        List<QuestCandidate> selected = new ArrayList<>(3);
        List<String> excluded = new ArrayList<>();
        for (int slot = 0; slot <= 2; slot++) {
            List<QuestCandidate> candidates = filterCandidates(normalized, slot, initialMain0, initialMain1, excluded);
            if (candidates.isEmpty()) {
                throw new InsufficientCandidatesException("INSUFFICIENT_QUEST_CANDIDATES slot=" + slot);
            }
            DrawResult result = draw(seed, slot, 0, candidates);
            selected.add(result.candidate());
            excluded.add(result.candidate().templateId());
        }
        return List.copyOf(selected);
    }

    /**
     * Reroll (rerollCount 1, step 0 for the target slot) using the frozen initial
     * mains from generation day, never the player's current mains. All three current
     * frame templateIds are excluded. Throws when no candidate remains.
     */
    public static QuestCandidate drawReroll(String dayKey, UUID playerUuid, int questDefVersion,
                                              LifeJobId initialMain0, LifeJobId initialMain1,
                                              List<QuestCandidate> catalog,
                                              List<QuestCandidate> currentFrame, int targetSlot) {
        Objects.requireNonNull(currentFrame, "currentFrame");
        if (currentFrame.size() != 3) {
            throw new IllegalArgumentException("current frame must have 3 slots");
        }
        List<QuestCandidate> normalized = normalizeCatalog(catalog);
        byte[] seed = seedBytes(dayKey, playerUuid, questDefVersion, 1);
        List<String> excluded = new ArrayList<>(3);
        for (QuestCandidate current : currentFrame) {
            excluded.add(Objects.requireNonNull(current, "currentFrame element").templateId());
        }
        List<QuestCandidate> candidates = filterCandidates(normalized, targetSlot, initialMain0, initialMain1, excluded);
        if (candidates.isEmpty()) {
            throw new InsufficientCandidatesException("INSUFFICIENT_REROLL_CANDIDATES slot=" + targetSlot);
        }
        return draw(seed, targetSlot, 0, candidates).candidate();
    }

    /** Bonus target: frozen initial main head, or the slot-0 quest job when no main was set. */
    public static LifeJobId bonusTargetJob(LifeJobId initialMain0, LifeJobId slot0JobId) {
        if (initialMain0 != null) {
            return initialMain0;
        }
        return Objects.requireNonNull(slot0JobId, "slot0JobId");
    }

    /** Ascending-ordinal normalized main jobs (0..2 distinct jobs), for freezing. */
    public static List<LifeJobId> normalizeMainJobs(Collection<LifeJobId> mainJobs) {
        Objects.requireNonNull(mainJobs, "mainJobs");
        List<LifeJobId> sorted = new ArrayList<>(mainJobs);
        for (LifeJobId job : sorted) {
            Objects.requireNonNull(job, "main job");
        }
        sorted.sort(Comparator.comparingInt(LifeJobId::ordinal));
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i) == sorted.get(i - 1)) {
                throw new IllegalArgumentException("duplicate main job: " + sorted.get(i));
            }
        }
        if (sorted.size() > 2) {
            throw new IllegalArgumentException("at most 2 main jobs");
        }
        return List.copyOf(sorted);
    }

    static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String sha256Hex(byte[] input) {
        return HexFormat.of().formatHex(sha256(input));
    }
}
