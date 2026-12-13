package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CoordsCommandTest {
    @Test
    void visibilityModesAreFourModesInHelpOrder() {
        assertEquals(
                List.of("public", "approximate", "party", "hidden"), CoordsCommand.VISIBILITY_MODES);
        assertEquals(
                "モード: public / approximate / party / hidden", CoordsCommand.VISIBILITY_HELP);
    }

    @Test
    void tabCompletionsIncludePartyAndFilterByPrefix() {
        assertEquals(
                List.of("public", "approximate", "party", "hidden"),
                CoordsCommand.visibilityCompletions(""));
        assertEquals(List.of("party"), CoordsCommand.visibilityCompletions("pa"));
        assertEquals(List.of("party"), CoordsCommand.visibilityCompletions("PART"));
        assertTrue(CoordsCommand.visibilityCompletions("xyz").isEmpty());
    }
}
