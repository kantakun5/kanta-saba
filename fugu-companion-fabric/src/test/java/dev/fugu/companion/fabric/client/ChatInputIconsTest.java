package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * B-276: 8x8 monochrome chat button icons (microphone + five faces) and the
 * source contract that the voice/emoji buttons draw them instead of the old
 * single-kanji labels.
 */
class ChatInputIconsTest {

    @Test
    void micAndFacesAre8x8HashDotOnlyAndNotEmpty() {
        assertEquals(8, ChatInputIcons.ICON_SIZE);
        assertEquals(8, ChatInputIcons.iconSize());
        assertIcon(ChatInputIcons.micRows(), "mic");
        assertEquals(5, ChatInputIcons.faceCount());
        for (int i = 0; i < ChatInputIcons.faceCount(); i++) {
            assertIcon(ChatInputIcons.faceRows(i), "face " + i);
        }
    }

    @Test
    void micAndFacesMatchGoldenRows() {
        String[] expectedMic = {
            "...##...",
            "..####..",
            "..####..",
            "..####..",
            "#.####.#",
            "#.####.#",
            "#..##..#",
            ".######.",
        };
        assertArrayEquals(expectedMic, ChatInputIcons.micRows(), "mic golden rows");

        String[][] expectedFaces = {
            {
                ".######.",
                "#......#",
                "#.#..#.#",
                "#......#",
                "#......#",
                "#.#..#.#",
                "#..##..#",
                ".######.",
            },
            {
                ".######.",
                "#......#",
                "#.#..#.#",
                "#......#",
                "#.####.#",
                "#.####.#",
                "#......#",
                ".######.",
            },
            {
                ".######.",
                "#......#",
                "#.#.##.#",
                "#......#",
                "#......#",
                "#..##..#",
                "#......#",
                ".######.",
            },
            {
                ".######.",
                "#......#",
                "#.#..#.#",
                "#.#..#.#",
                "#..##..#",
                "#..##..#",
                "#......#",
                ".######.",
            },
            {
                ".######.",
                "#......#",
                "#.#..#.#",
                "#......#",
                "#......#",
                "#.####.#",
                "#..##..#",
                ".######.",
            },
        };
        assertEquals(expectedFaces.length, ChatInputIcons.faceCount(), "face count");
        for (int i = 0; i < expectedFaces.length; i++) {
            assertArrayEquals(expectedFaces[i], ChatInputIcons.faceRows(i), "face " + i + " golden rows");
        }
    }

    private static void assertIcon(String[] rows, String what) {
        assertEquals(ChatInputIcons.ICON_SIZE, rows.length, what + " row count");
        int filled = 0;
        for (String row : rows) {
            assertEquals(ChatInputIcons.ICON_SIZE, row.length(), what + " row length: " + row);
            for (int i = 0; i < row.length(); i++) {
                char c = row.charAt(i);
                assertTrue(c == '#' || c == '.', what + " only #/. allowed, got '" + c + "' in " + row);
                if (c == '#') {
                    filled++;
                }
            }
        }
        assertTrue(filled >= 20, what + " must have enough filled pixels, got " + filled);
    }

    @Test
    void fiveFacesAreAllDistinct() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < ChatInputIcons.faceCount(); i++) {
            String joined = String.join("/", ChatInputIcons.faceRows(i));
            assertTrue(seen.add(joined), "face " + i + " duplicates an earlier face");
        }
        assertEquals(5, seen.size());
    }

    @Test
    void pickFaceIndexStaysInRangeIsDeterministicAndCoversAllFaces() {
        Random first = new Random(42L);
        Random second = new Random(42L);
        List<Integer> firstPicks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            int picked = ChatInputIcons.pickFaceIndex(first);
            assertTrue(picked >= 0 && picked < ChatInputIcons.faceCount(), "pick out of range: " + picked);
            assertEquals(picked, ChatInputIcons.pickFaceIndex(second), "same seed must be deterministic");
            firstPicks.add(picked);
        }
        assertEquals(50, firstPicks.size());

        Set<Integer> seen = new HashSet<>();
        Random random = new Random(20261219L);
        for (int i = 0; i < 500; i++) {
            seen.add(ChatInputIcons.pickFaceIndex(random));
        }
        assertEquals(Set.of(0, 1, 2, 3, 4), seen, "all five faces should appear over many picks");

        Set<Integer> seeded = new HashSet<>();
        for (long seed = 0; seed < 200; seed++) {
            seeded.add(ChatInputIcons.pickFaceIndex(new Random(seed)));
        }
        assertTrue(seeded.size() > 1, "multiple seeds should produce multiple faces: " + seeded);
    }

    @Test
    void pickFaceIndexWithNullRandomReturnsZero() {
        assertEquals(0, ChatInputIcons.pickFaceIndex(null));
    }

    @Test
    void clampFaceIndexClampsNegativeOverflowAndKeepsNormalValues() {
        assertEquals(0, ChatInputIcons.clampFaceIndex(-100));
        assertEquals(0, ChatInputIcons.clampFaceIndex(-1));
        assertEquals(0, ChatInputIcons.clampFaceIndex(0));
        assertEquals(2, ChatInputIcons.clampFaceIndex(2));
        assertEquals(4, ChatInputIcons.clampFaceIndex(4));
        assertEquals(4, ChatInputIcons.clampFaceIndex(5));
        assertEquals(4, ChatInputIcons.clampFaceIndex(100));
    }

    @Test
    void faceRowsNormalizesIndexByModulo() {
        assertArrayEquals(ChatInputIcons.faceRows(0), ChatInputIcons.faceRows(5));
        assertArrayEquals(ChatInputIcons.faceRows(4), ChatInputIcons.faceRows(-1));
        assertArrayEquals(ChatInputIcons.faceRows(2), ChatInputIcons.faceRows(7));
    }

    @Test
    void rowsAreDefensiveCopies() {
        String[] mic = ChatInputIcons.micRows();
        mic[0] = "########";
        assertFalse(Arrays.equals(mic, ChatInputIcons.micRows()), "micRows must return a copy");
        String[] face = ChatInputIcons.faceRows(0);
        face[0] = "########";
        assertFalse(Arrays.equals(face, ChatInputIcons.faceRows(0)), "faceRows must return a copy");
    }

    @Test
    void drawGuardsAreNoOps() {
        assertDoesNotThrow(() -> ChatInputIcons.drawMic(null, 0, 0, 22, 12, 0xFF222222));
        assertDoesNotThrow(() -> ChatInputIcons.drawFace(null, 0, 0, 0, 22, 12, 0xFF222222));
        assertDoesNotThrow(() -> ChatInputIcons.drawMic(null, 0, 0, 0, 12, 0xFF222222));
        assertDoesNotThrow(() -> ChatInputIcons.drawFace(null, 99, 0, 0, 22, 0, 0xFF222222));
        assertDoesNotThrow(() -> ChatInputIcons.drawFace(null, -1, 0, 0, -1, -1, 0xFF222222));
    }

    @Test
    void emojiButtonFaceIndexHookStartsInRange() {
        int index = ChatEmojiUi.chatButtonFaceIndexForTest();
        assertTrue(
                index >= 0 && index < ChatInputIcons.faceCount(),
                "chat button face index out of range: " + index);
    }

    @Test
    void voiceButtonDrawsMicIconAndNoKanjiLabelRemains() {
        String source =
                readClientSource("dev/fugu/companion/fabric/client/voice/ChatVoiceUi.java");
        String body =
                between(source, "private static void drawVoiceButton", "private static void drawRecordingPanel");
        assertTrue(
                body.contains("ChatInputIcons.drawMic"), "drawVoiceButton must draw the mic icon");
        assertTrue(
                compact(body)
                        .contains(
                                "ChatInputIcons.drawMic(g,button.x(),button.y(),button.width(),button.height(),McUiPalette.TEXT_PRIMARY)"),
                "drawVoiceButton must draw the mic icon at the button rect in TEXT_PRIMARY");
        assertFalse(body.contains("\"声\""), "drawVoiceButton must not keep the old label literal");
    }

    @Test
    void emojiButtonDrawsRandomFacePickedOnChatInit() {
        String source = readClientSource("dev/fugu/companion/fabric/client/ChatEmojiUi.java");
        String buttonBody =
                between(source, "private static void renderChatButton", "private static void renderPicker");
        assertTrue(buttonBody.contains("ChatInputIcons.drawFace"), "renderChatButton must draw a face icon");
        assertTrue(
                compact(buttonBody)
                        .contains(
                                "ChatInputIcons.drawFace(g,chatButtonFaceIndex,btn.x(),btn.y(),btn.width(),btn.height(),McUiPalette.TEXT_PRIMARY)"),
                "renderChatButton must draw the picked face at the button rect in TEXT_PRIMARY");
        assertFalse(buttonBody.contains("\"絵\""), "renderChatButton must not keep the old label literal");

        String initBody = between(source, "public static void onChatInit", "public static void onAfterSetInitialFocus");
        assertTrue(
                initBody.contains("ChatInputIcons.pickFaceIndex(FACE_RANDOM)"),
                "onChatInit must re-pick the button face");
        assertTrue(source.contains("chatButtonFaceIndexForTest()"), "test hook must exist");
    }

    /** Removes all whitespace so multiline call sites can be matched flexibly. */
    private static String compact(String text) {
        return text.replaceAll("\\s+", "");
    }

    private static String between(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        assertTrue(start >= 0, "missing marker: " + startMarker);
        int end = source.indexOf(endMarker, start);
        assertTrue(end > start, "missing end marker after " + startMarker + ": " + endMarker);
        return source.substring(start, end);
    }

    private static String readClientSource(String relative) {
        Path moduleRelative = Path.of("src/client/java/" + relative);
        Path path =
                Files.exists(moduleRelative)
                        ? moduleRelative
                        : Path.of("fugu-companion-fabric/src/client/java/" + relative);
        assertTrue(Files.exists(path), "client source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }
}
