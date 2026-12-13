package dev.fugu.companion.bot;

/**
 * B-247 showcase helpers: builds the {@code data modify entity} commands that copy the
 * player's held item into the showcase display entities. Targets are resolved by the
 * per-entity unique tags ({@code fugu_b247_disp_<idx>} / {@code fugu_b247_frame_<idx>} /
 * {@code fugu_b247_drop}) — never by distance — so the copy always hits the intended entity.
 * Kept separate from {@code CookingUiBotScenario} so that scenario file retains exactly the
 * three world-exposure copies checked by {@code CookingUiFabricContractTest}.
 */
final class CookingShowcaseHelper {

    private CookingShowcaseHelper() {}

    static String copySelectedToDisplayCmd(int idx) {
        return "data modify entity @e[type=minecraft:item_display,tag=fugu_b247_disp_"
                + idx
                + ",limit=1] item set from entity @s SelectedItem";
    }

    static String copySelectedToFrameCmd(int idx) {
        return "data modify entity @e[type=minecraft:glow_item_frame,tag=fugu_b247_frame_"
                + idx
                + ",limit=1] Item set from entity @s SelectedItem";
    }

    static String copySelectedToDropCmd() {
        return "data modify entity @e[type=minecraft:item,tag=fugu_b247_drop,limit=1] Item set from entity @s SelectedItem";
    }
}
