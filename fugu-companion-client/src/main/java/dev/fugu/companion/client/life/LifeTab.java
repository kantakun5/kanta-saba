package dev.fugu.companion.client.life;

/** The five tabs of the {@code FuguLifeScreen} hub (design §6.1, in display order). */
public enum LifeTab {
    ROSTER("roster", "生活職一覧"),
    SKILLS("skills", "スキル＆熟練"),
    QUESTS("quests", "ギルド依頼"),
    ECONOMY("economy", "収支・税・国庫"),
    MILESTONES("milestones", "実績＆マルチ特典");

    private final String id;
    private final String label;

    LifeTab(String id, String label) {
        this.id = id;
        this.label = label;
    }

    public String id() {
        return id;
    }

    public String label() {
        return label;
    }

    /** Zero-based tab index, identical to {@link #ordinal()}. */
    public int index() {
        return ordinal();
    }

    /** Tab for an index, clamped into {@code 0..4}. */
    public static LifeTab fromIndex(int index) {
        int safe = Math.max(0, Math.min(values().length - 1, index));
        return values()[safe];
    }

    public static String labelOf(int index) {
        return fromIndex(index).label();
    }

    public static String idOf(int index) {
        return fromIndex(index).id();
    }
}
