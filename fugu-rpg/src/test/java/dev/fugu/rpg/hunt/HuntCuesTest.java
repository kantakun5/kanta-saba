package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HuntCuesTest {
    @Test
    void fourArtsHaveStableTags() {
        assertEquals("fugu_cue_slash", HuntCues.SLASH.tag());
        assertEquals("fugu_cue_spinning", HuntCues.SPIN.tag());
        assertEquals("fugu_cue_beam", HuntCues.BEAM.tag());
        assertEquals("fugu_cue_combo", HuntCues.COMBO.tag());
        assertEquals("fugu_cue_blink", HuntCues.BLINK.tag());
        assertEquals("fugu_cue_defeat", HuntCues.DEFEAT.tag());
        assertEquals("slash", HuntCues.SLASH.id());
        assertEquals("spinning", HuntCues.SPIN.id());
        assertEquals("のこぶんぶん", HuntCues.SLASH.clip());
        assertEquals("回転はさきり", HuntCues.SPIN.clip());
        assertEquals("すごいビーム", HuntCues.BEAM.clip());
        assertEquals("すごいビームしたあとのこぶん", HuntCues.COMBO.clip());
        assertEquals(4, HuntMove.values().length);
    }
}
