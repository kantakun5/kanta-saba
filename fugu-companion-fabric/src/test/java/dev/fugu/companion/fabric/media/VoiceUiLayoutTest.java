package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.emoji.EmojiPickerLayout;
import dev.fugu.companion.client.emoji.EmojiPickerLayout.Rect;
import dev.fugu.companion.fabric.media.VoiceUiLayout.Geometry;
import org.junit.jupiter.api.Test;

class VoiceUiLayoutTest {
    @Test
    void buttonSitsLeftOfEmojiWithoutOverlapAtNormalWidths() {
        for (int width : new int[] {320, 427, 854, 1280, 1920}) {
            int height = 240;
            Rect emoji = EmojiPickerLayout.chatEmojiButtonRect(width, height);
            Geometry geom = VoiceUiLayout.geometry(width, height, false);
            assertTrue(geom.button().width() > 0, "width=" + width);
            assertEquals(VoiceUiLayout.BUTTON_WIDTH, geom.button().width());
            assertEquals(VoiceUiLayout.BUTTON_HEIGHT, geom.button().height());
            assertEquals(emoji.x() - VoiceUiLayout.BUTTON_GAP - VoiceUiLayout.BUTTON_WIDTH, geom.button().x());
            assertFalse(VoiceUiLayout.intersects(geom.button(), emoji), "width=" + width);
            assertTrue(geom.button().x() >= 0 && geom.button().right() <= width);
            assertTrue(geom.button().y() >= 0 && geom.button().bottom() <= height);
        }
    }

    @Test
    void inputNeverOverlapsVoiceOrEmojiButtons() {
        for (int width : new int[] {120, 200, 320, 854, 1920}) {
            int height = 240;
            Rect emoji = EmojiPickerLayout.chatEmojiButtonRect(width, height);
            Geometry geom = VoiceUiLayout.geometry(width, height, false);
            assertFalse(VoiceUiLayout.intersects(geom.input(), emoji), "width=" + width);
            if (geom.button().width() > 0) {
                assertFalse(VoiceUiLayout.intersects(geom.input(), geom.button()), "width=" + width);
                assertTrue(geom.input().width() >= VoiceUiLayout.MIN_INPUT_WIDTH);
            }
            assertTrue(geom.input().right() <= width, "width=" + width);
        }
    }

    @Test
    void tinyWidthHidesButtonInsteadOfOverlapping() {
        for (int width : new int[] {40, 60, 80, 99}) {
            Geometry geom = VoiceUiLayout.geometry(width, 240, false);
            assertEquals(0, geom.button().width(), "width=" + width);
        }
        // At widths where the pre-existing emoji button itself fits beside the
        // minimum input, hiding the voice button keeps input/emoji disjoint.
        for (int width : new int[] {80, 99}) {
            Geometry geom = VoiceUiLayout.geometry(width, 240, false);
            Rect emoji = EmojiPickerLayout.chatEmojiButtonRect(width, 240);
            assertFalse(VoiceUiLayout.intersects(geom.input(), emoji), "width=" + width);
        }
        // Boundary just above the hidden range fits again.
        assertTrue(VoiceUiLayout.geometry(100, 240, false).button().width() > 0);
    }

    @Test
    void panelsFloatAboveInputAndButtonsStayInsidePanel() {
        for (boolean preview : new boolean[] {false, true}) {
            Geometry geom = VoiceUiLayout.geometry(854, 480, preview);
            assertTrue(geom.panel().width() > 0 && geom.panel().height() > 0);
            assertFalse(VoiceUiLayout.intersects(geom.panel(), geom.input()));
            assertFalse(VoiceUiLayout.intersects(geom.panel(), geom.button()));
            Rect emoji = EmojiPickerLayout.chatEmojiButtonRect(854, 480);
            assertFalse(VoiceUiLayout.intersects(geom.panel(), emoji));
            assertTrue(geom.panel().x() >= 0 && geom.panel().right() <= 854);
            assertTrue(geom.panel().y() >= 0);
            if (preview) {
                assertInside(geom.waveform(), geom.panel());
                assertInside(geom.play(), geom.panel());
                assertInside(geom.send(), geom.panel());
                assertInside(geom.discard(), geom.panel());
                assertFalse(VoiceUiLayout.intersects(geom.play(), geom.send()));
                assertFalse(VoiceUiLayout.intersects(geom.send(), geom.discard()));
                assertFalse(VoiceUiLayout.intersects(geom.play(), geom.discard()));
                assertFalse(VoiceUiLayout.intersects(geom.waveform(), geom.play()));
            } else {
                assertInside(geom.stop(), geom.panel());
                assertInside(geom.cancel(), geom.panel());
                assertFalse(VoiceUiLayout.intersects(geom.stop(), geom.cancel()));
            }
        }
    }

    @Test
    void narrowWidthsKeepPanelAndButtonsInsideScreen() {
        for (int width : new int[] {320, 360, 427}) {
            for (boolean preview : new boolean[] {false, true}) {
                Geometry geom = VoiceUiLayout.geometry(width, 240, preview);
                assertTrue(geom.panel().x() >= 0 && geom.panel().right() <= width, "width=" + width);
                assertTrue(geom.panel().y() >= 0 && geom.panel().bottom() <= 240, "width=" + width);
                if (preview) {
                    assertInside(geom.waveform(), geom.panel());
                    assertInside(geom.play(), geom.panel());
                    assertInside(geom.send(), geom.panel());
                    assertInside(geom.discard(), geom.panel());
                    assertFalse(VoiceUiLayout.intersects(geom.play(), geom.send()), "width=" + width);
                    assertFalse(VoiceUiLayout.intersects(geom.send(), geom.discard()), "width=" + width);
                    assertFalse(VoiceUiLayout.intersects(geom.play(), geom.discard()), "width=" + width);
                } else {
                    assertInside(geom.stop(), geom.panel());
                    assertInside(geom.cancel(), geom.panel());
                    assertFalse(VoiceUiLayout.intersects(geom.stop(), geom.cancel()), "width=" + width);
                }
            }
        }
    }

    @Test
    void pickerOpenNarrowsPanelOnNarrowScreen() {
        for (int width : new int[] {320, 360}) {
            Geometry geom = VoiceUiLayout.geometry(width, 240, true, true);
            Rect picker = EmojiPickerLayout.pickerLayout(width, 240).panel();
            assertFalse(VoiceUiLayout.intersects(geom.panel(), picker), "width=" + width);
            assertTrue(geom.panel().right() <= width, "width=" + width);
            assertInside(geom.play(), geom.panel());
            assertInside(geom.send(), geom.panel());
            assertInside(geom.discard(), geom.panel());
            assertFalse(VoiceUiLayout.intersects(geom.play(), geom.send()), "width=" + width);
            assertFalse(VoiceUiLayout.intersects(geom.send(), geom.discard()), "width=" + width);
        }
    }

    @Test
    void recordingPanelDoesNotCoverEmojiPickerRightSide() {
        Geometry geom = VoiceUiLayout.geometry(854, 480, false);
        Rect picker = EmojiPickerLayout.pickerLayout(854, 480).panel();
        assertFalse(VoiceUiLayout.intersects(geom.panel(), picker));
    }

    private static void assertInside(Rect inner, Rect outer) {
        assertTrue(inner.x() >= outer.x() && inner.y() >= outer.y(), inner + " inside " + outer);
        assertTrue(inner.right() <= outer.right() && inner.bottom() <= outer.bottom(), inner + " inside " + outer);
    }
}
