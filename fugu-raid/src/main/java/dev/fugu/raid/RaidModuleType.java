package dev.fugu.raid;

/** Module role in the prototype layout. */
public enum RaidModuleType {
    ENTRANCE("入口"),
    EXIT("出口"),
    SECONDARY_EXIT("予備出口"),
    CORRIDOR("通路"),
    JUNCTION("分岐"),
    LOOT("戦利品部屋"),
    ELEVATOR("昇降室"),
    BOSS_ARENA("ボスアリーナ");

    private final String display;

    RaidModuleType(String display) {
        this.display = display;
    }

    public String display() {
        return display;
    }
}
