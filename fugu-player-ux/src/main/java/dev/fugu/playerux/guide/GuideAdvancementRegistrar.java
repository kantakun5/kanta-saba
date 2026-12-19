package dev.fugu.playerux.guide;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-287 カスタム実績29ノード（root + 21ステップ + 7ゴール）の登録。
 *
 * <p>起動時メインスレッドで {@code Bukkit.getUnsafe().loadAdvancement} を使い、
 * {@code fugu:guide/root} → 各章 {@code step1 → step2 → step3 → goal} の鎖を作る。
 * 既存キーがあれば再登録しない（reload 冪等）。disable では削除しない（進捗保護）。
 * 1.21+ データパック形式（{@code display.icon = {"id":"minecraft:..."}}, title/description は
 * {@code {"text":"..."}}）で生成する。登録失敗・例外はログし false を返してガイド初期化だけを
 * 隔離停止させる（呼び出し側が try/catch で隔離する）。
 */
public final class GuideAdvancementRegistrar {

    /** 1ノードの登録定義（キー・親キー・JSON）。 */
    public record Node(String key, String parentKey, String json) {}

    private static final String ROOT_TITLE = "ふぐ冒険ガイド";
    private static final String ROOT_DESCRIPTION =
            "必須プラグインを相互に繋ぐ7章のガイド。順番に縛られず、好きな行動から進められます。";
    private static final String TAB_BACKGROUND = "minecraft:textures/block/oak_planks.png";

    private final JavaPlugin plugin;

    public GuideAdvancementRegistrar(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public Logger logger() {
        return plugin != null ? plugin.getLogger() : Logger.getLogger(GuideAdvancementRegistrar.class.getName());
    }

    /** 純粋な29ノード定義（Bukkit 不要・単体テスト可能）。親ノードは先に並ぶ順序を保証する。 */
    public static List<Node> buildNodes() {
        List<Node> nodes = new ArrayList<>(29);
        nodes.add(
                new Node(
                        AdventureGuideSteps.ROOT_KEY,
                        null,
                        advancementJson(
                                null,
                                "minecraft:compass",
                                ROOT_TITLE,
                                ROOT_DESCRIPTION,
                                "task",
                                TAB_BACKGROUND)));
        for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
            String parent = AdventureGuideSteps.ROOT_KEY;
            for (GuideCatalog.Step step : chapter.steps()) {
                nodes.add(
                        new Node(
                                step.advancementKey(),
                                parent,
                                advancementJson(
                                        parent,
                                        step.wireIcon(),
                                        step.title(),
                                        step.hint(),
                                        "task",
                                        null)));
                parent = step.advancementKey();
            }
            nodes.add(
                    new Node(
                            chapter.goalAdvancementKey(),
                            parent,
                            advancementJson(
                                    parent,
                                    chapter.wireIcon(),
                                    chapter.goalTitle(),
                                    "第"
                                            + chapter.number()
                                            + "章の3ステップをすべて達成しました！ "
                                            + chapter.relatedNote(),
                                    "goal",
                                    null)));
        }
        return List.copyOf(nodes);
    }

    /**
     * 29ノードを登録する（メインスレッド専用）。既存キーはスキップする。
     * 失敗時はログして false を返し、ガイド初期化の隔離停止を呼び出し側に委ねる。
     */
    public boolean registerAll() {
        try {
            List<Node> nodes = buildNodes();
            int loaded = 0;
            int skipped = 0;
            for (Node node : nodes) {
                NamespacedKey key = NamespacedKey.fromString(node.key());
                if (key == null) {
                    logger().warning("B-287 guide advancement invalid key: " + node.key());
                    return false;
                }
                if (Bukkit.getAdvancement(key) != null) {
                    skipped++;
                    continue;
                }
                Advancement loadedAdvancement =
                        Bukkit.getUnsafe().loadAdvancement(key, node.json());
                if (loadedAdvancement == null) {
                    logger().warning(
                            "B-287 guide advancement load returned null: " + node.key());
                    return false;
                }
                loaded++;
            }
            logger().info(
                    "B-287 guide advancements registered="
                            + loaded
                            + " total="
                            + nodes.size()
                            + " skippedExisting="
                            + skipped);
            return true;
        } catch (Throwable ex) {
            logger().log(
                    Level.WARNING,
                    "B-287 guide advancements failed to register; disabling guide only",
                    ex);
            return false;
        }
    }

    static String advancementJson(
            String parentKey,
            String iconId,
            String title,
            String description,
            String frame,
            String background) {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        if (parentKey != null) {
            sb.append("\"parent\":").append(jsonString(parentKey)).append(',');
        }
        sb.append("\"display\":{");
        sb.append("\"icon\":{\"id\":").append(jsonString(iconId)).append("},");
        sb.append("\"title\":{\"text\":").append(jsonString(title)).append("},");
        sb.append("\"description\":{\"text\":").append(jsonString(description)).append("},");
        sb.append("\"frame\":").append(jsonString(frame)).append(',');
        if (background != null) {
            sb.append("\"background\":").append(jsonString(background)).append(',');
        }
        sb.append("\"show_toast\":true,");
        sb.append("\"announce_to_chat\":true,");
        sb.append("\"hidden\":false");
        sb.append("},");
        sb.append("\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}},");
        sb.append("\"requirements\":[[\"done\"]]");
        sb.append('}');
        return sb.toString();
    }

    /** JSON 文字列リテラル（ダブルクォート付き）。制御文字は \\uXXXX へエスケープする。 */
    static String jsonString(String value) {
        String safe = value == null ? "" : value;
        StringBuilder sb = new StringBuilder(safe.length() + 2);
        sb.append('"');
        for (int i = 0; i < safe.length(); i++) {
            char c = safe.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
