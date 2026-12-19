package dev.fugu.playerux.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class GuideAdvancementRegistrarTest {

    @Test
    void buildsTwentyNineNodesWithExpectedKeysAndParentChain() {
        List<GuideAdvancementRegistrar.Node> nodes = GuideAdvancementRegistrar.buildNodes();
        assertEquals(29, nodes.size());
        Map<String, GuideAdvancementRegistrar.Node> byKey =
                nodes.stream().collect(Collectors.toMap(GuideAdvancementRegistrar.Node::key, n -> n));
        assertEquals(29, byKey.size());

        GuideAdvancementRegistrar.Node root = byKey.get(AdventureGuideSteps.ROOT_KEY);
        assertEquals("fugu:guide/root", root.key());
        assertEquals(null, root.parentKey());
        assertTrue(root.json().contains("\"background\""), root.json());
        assertTrue(root.json().contains("minecraft:compass"), root.json());

        for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
            String expectedParent = AdventureGuideSteps.ROOT_KEY;
            for (GuideCatalog.Step step : chapter.steps()) {
                GuideAdvancementRegistrar.Node node = byKey.get(step.advancementKey());
                assertTrue(node != null, step.advancementKey());
                assertEquals(expectedParent, node.parentKey(), step.id());
                assertTrue(node.json().contains("\"frame\":\"task\""), node.json());
                assertTrue(
                        node.json().contains(step.wireIcon()), step.id() + ": " + node.json());
                expectedParent = step.advancementKey();
            }
            GuideAdvancementRegistrar.Node goal = byKey.get(chapter.goalAdvancementKey());
            assertTrue(goal != null, chapter.goalAdvancementKey());
            assertEquals(expectedParent, goal.parentKey(), chapter.id() + " goal");
            assertTrue(goal.json().contains("\"frame\":\"goal\""), goal.json());
            assertTrue(goal.json().contains(chapter.wireIcon()), goal.json());
        }

        // 親ノードは必ず子より前に並ぶ（loadAdvancement の順序依存に備える）。
        Set<String> seen = new HashSet<>();
        for (GuideAdvancementRegistrar.Node node : nodes) {
            if (node.parentKey() != null) {
                assertTrue(seen.contains(node.parentKey()), node.key());
            }
            seen.add(node.key());
        }
    }

    @Test
    void everyNodeJsonIsWellFormedDataPackShape() {
        for (GuideAdvancementRegistrar.Node node : GuideAdvancementRegistrar.buildNodes()) {
            String json = node.json();
            assertTrue(json.startsWith("{") && json.endsWith("}"), node.key());
            assertEquals(count(json, '{'), count(json, '}'), node.key());
            assertEquals(count(json, '['), count(json, ']'), node.key());
            assertTrue(
                    json.contains("\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}"),
                    node.key() + ": " + json);
            assertTrue(json.contains("\"requirements\":[[\"done\"]]"), node.key());
            assertTrue(json.contains("\"show_toast\":true"), node.key());
            assertTrue(json.contains("\"announce_to_chat\":true"), node.key());
            assertTrue(json.contains("\"icon\":{\"id\":\"minecraft:"), node.key());
            assertTrue(json.contains("\"title\":{\"text\":\""), node.key());
            assertTrue(json.contains("\"description\":{\"text\":\""), node.key());
            // 表示タイトルが JSON にそのまま入っている（日本語そのまま・壊れていない）。
            assertFalse(json.contains("\\u"), node.key());
        }
    }

    @Test
    void jsonStringEscapesQuotesBackslashesAndControls() {
        assertEquals("\"plain\"", GuideAdvancementRegistrar.jsonString("plain"));
        assertEquals("\"a\\\"b\"", GuideAdvancementRegistrar.jsonString("a\"b"));
        assertEquals("\"a\\\\b\"", GuideAdvancementRegistrar.jsonString("a\\b"));
        assertEquals("\"a\\nb\"", GuideAdvancementRegistrar.jsonString("a\nb"));
        assertEquals(
                "\"a\\" + "u0001b\"",
                GuideAdvancementRegistrar.jsonString("a" + (char) 1 + "b"));
        assertEquals("\"ふぐ\"", GuideAdvancementRegistrar.jsonString("ふぐ"));
        assertEquals("\"\"", GuideAdvancementRegistrar.jsonString(null));
    }

    @Test
    void registerAllReturnsFalseWhenLoadAdvancementReturnsNull() throws IOException {
        // Bukkit.getUnsafe() は実サーバー依存で単体実行できないため、戻り値確認のソース契約を検証する。
        String source = readRegistrarSource();
        int loadIndex =
                source.indexOf("Bukkit.getUnsafe().loadAdvancement(key, node.json())");
        assertTrue(loadIndex >= 0, "loadAdvancement result must be captured");
        int nullIndex = source.indexOf("loadedAdvancement == null", loadIndex);
        assertTrue(nullIndex >= 0, "loadAdvancement result must be null-checked");
        int warningIndex = source.indexOf("logger().warning", nullIndex);
        int returnFalseIndex = source.indexOf("return false;", nullIndex);
        int loadedIndex = source.indexOf("loaded++;", nullIndex);
        assertTrue(
                warningIndex >= 0 && warningIndex < returnFalseIndex,
                "null result must be warned before failing");
        assertTrue(
                returnFalseIndex >= 0 && returnFalseIndex < loadedIndex,
                "null result must return false before loaded++");
    }

    private static String readRegistrarSource() throws IOException {
        Path moduleRelative =
                Path.of("src/main/java/dev/fugu/playerux/guide/GuideAdvancementRegistrar.java");
        Path path =
                Files.exists(moduleRelative)
                        ? moduleRelative
                        : Path.of("fugu-player-ux").resolve(moduleRelative);
        return Files.readString(path);
    }

    private static int count(String text, char target) {
        int n = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == target) {
                n++;
            }
        }
        return n;
    }
}
