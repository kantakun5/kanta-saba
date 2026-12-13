package dev.fugu.paper.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class CoordsGuiTest {
    @Test
    void visibilityButtonsCoverFourModes() {
        assertEquals("coords visibility public", CoordsGui.PUBLIC);
        assertEquals("coords visibility approximate", CoordsGui.APPROX);
        assertEquals("coords visibility party", CoordsGui.PARTY);
        assertEquals("coords visibility hidden", CoordsGui.HIDDEN);
    }

    @Test
    void partyButtonUsesLightBlueDyeAtItsOwnSlot() {
        CoordsGui.ButtonSpec party = CoordsGui.buttonSpec(CoordsGui.PARTY);
        assertNotNull(party);
        assertEquals(Material.LIGHT_BLUE_DYE, party.material());
        assertEquals(CoordsGui.PARTY_SLOT, party.slot());
        assertEquals("TAB: パーティ限定", party.label());
    }

    @Test
    void buttonSlotsAreCollisionFreeAndModesOccupySlots11To15() {
        List<Integer> slots =
                CoordsGui.BUTTONS.stream().map(CoordsGui.ButtonSpec::slot).toList();
        assertEquals(slots.size(), new HashSet<>(slots).size(), "button slots must not collide");
        for (String action :
                List.of(CoordsGui.SHARE, CoordsGui.PUBLIC, CoordsGui.APPROX, CoordsGui.PARTY, CoordsGui.HIDDEN)) {
            CoordsGui.ButtonSpec spec = CoordsGui.buttonSpec(action);
            assertNotNull(spec, action);
            assertTrue(
                    spec.slot() >= 11 && spec.slot() <= 15,
                    action + " must sit in the 11..15 row, was slot " + spec.slot());
        }
        assertEquals(11, CoordsGui.buttonSpec(CoordsGui.SHARE).slot());
        assertEquals(12, CoordsGui.buttonSpec(CoordsGui.PUBLIC).slot());
        assertEquals(13, CoordsGui.buttonSpec(CoordsGui.APPROX).slot());
        assertEquals(14, CoordsGui.buttonSpec(CoordsGui.PARTY).slot());
        assertEquals(15, CoordsGui.buttonSpec(CoordsGui.HIDDEN).slot());
        assertEquals(26, CoordsGui.buttonSpec(CoordsGui.CLOSE).slot());
    }

    @Test
    void allFourVisibilityButtonsAreInTheLayoutConsumedByOpen() {
        assertEquals(Material.LIME_DYE, CoordsGui.buttonSpec(CoordsGui.PUBLIC).material());
        assertEquals(Material.YELLOW_DYE, CoordsGui.buttonSpec(CoordsGui.APPROX).material());
        assertEquals(Material.LIGHT_BLUE_DYE, CoordsGui.buttonSpec(CoordsGui.PARTY).material());
        assertEquals(Material.GRAY_DYE, CoordsGui.buttonSpec(CoordsGui.HIDDEN).material());
    }

    @Test
    void titleIsGoldAndBold() {
        assertEquals(NamedTextColor.GOLD, CoordsGui.TITLE.color());
        assertEquals(TextDecoration.State.TRUE, CoordsGui.TITLE.decoration(TextDecoration.BOLD));
    }
}
