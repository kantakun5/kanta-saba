package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class HuntDebugTest {
    @Test
    void defaultOffEmitsNothing() throws Exception {
        assertFalse(HuntDebug.DEFAULT);
        try (InputStream in = HuntDebug.class.getResourceAsStream("/config.yml")) {
            assertNotNull(in);
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(text.contains("debug-log: false"), text);
            assertFalse(text.contains("debug-log: true"), text);
        }
        List<String> lines = new ArrayList<>();
        HuntDebug.emit(HuntDebug.DEFAULT, lines::add, "hunt debug start kit=chogath move=rupture");
        HuntDebug.emit(false, lines::add, "hunt debug impact move=rupture");
        HuntDebug.emit(false, lines::add, "hunt debug ai kit=chogath move=rupture enabled=false");
        HuntDebug.emit(false, lines::add, "hunt debug cancel skill=digger kind=landing");
        HuntDebug.emit(false, lines::add, "hunt debug add tags=fugu_hunt_add,fugu_hunt_encounter");
        assertEquals(List.of(), lines);
    }

    @Test
    void enabledEmitsTheLine() {
        List<String> lines = new ArrayList<>();
        HuntDebug.emit(true, lines::add, "hunt debug start kit=chogath move=rupture");
        assertEquals(List.of("hunt debug start kit=chogath move=rupture"), lines);
    }
}
