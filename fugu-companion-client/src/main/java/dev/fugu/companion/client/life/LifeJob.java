package dev.fugu.companion.client.life;

import java.util.List;

/**
 * The seven life jobs (wire ordinal {@code 0..6}, same declaration order as
 * {@code fugu-life-core} {@code LifeJobId}) plus the §6.1 direct-command table.
 * Commands are stored without a leading slash, matching {@code HubCatalog} command names.
 */
public enum LifeJob {
    MINER("採掘師", List.of("shop")),
    HARVESTER_CHEF("農林料理師", List.of("cook")),
    ANGLER("漁師", List.of("fish")),
    BLACKSMITH("鍛冶職人", List.of("forge", "craftlevel")),
    ALCHEMIST("錬金術師", List.of("alchemy")),
    ARCHITECT("建築士", List.of()),
    EXPLORER("探検家", List.of());

    /** §6.1 direct commands; an empty list means the job has no direct button. */
    public static final List<String> SECTION_6_1_COMMANDS =
            List.of("fish", "alchemy", "craftlevel", "forge", "cook", "shop");

    private final String japaneseName;
    private final List<String> directCommands;

    LifeJob(String japaneseName, List<String> directCommands) {
        this.japaneseName = japaneseName;
        this.directCommands = directCommands;
    }

    public String japaneseName() {
        return japaneseName;
    }

    /** Wire ordinal {@code u8} value, identical to {@link #ordinal()}. */
    public int wireOrdinal() {
        return ordinal();
    }

    /** Primary direct command without a slash, or {@code ""} when the job has none. */
    public String directCommand() {
        return directCommands.isEmpty() ? "" : directCommands.get(0);
    }

    /** Primary direct command for display, e.g. {@code "/fish"}; {@code ""} when none. */
    public String directCommandDisplay() {
        return directCommand().isEmpty() ? "" : "/" + directCommand();
    }

    /** All direct commands for this job in display order (never {@code null}). */
    public List<String> directCommands() {
        return directCommands;
    }

    public boolean hasDirectCommand() {
        return !directCommands.isEmpty();
    }

    public static boolean isValidOrdinal(int ordinal) {
        return ordinal >= 0 && ordinal < values().length;
    }

    /** Job for a wire ordinal, or {@code null} when out of range. */
    public static LifeJob fromOrdinal(int ordinal) {
        return isValidOrdinal(ordinal) ? values()[ordinal] : null;
    }

    /** Japanese name for a wire ordinal, or {@code ""} when out of range. */
    public static String japaneseNameOf(int ordinal) {
        LifeJob job = fromOrdinal(ordinal);
        return job == null ? "" : job.japaneseName();
    }

    /** Primary direct command for a wire ordinal, or {@code ""} when none/out of range. */
    public static String directCommandOf(int ordinal) {
        LifeJob job = fromOrdinal(ordinal);
        return job == null ? "" : job.directCommand();
    }
}
