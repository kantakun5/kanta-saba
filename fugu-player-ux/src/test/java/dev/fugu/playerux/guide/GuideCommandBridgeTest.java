package dev.fugu.playerux.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** /guide コマンド・Companion ブリッジ・GUI スロット写像の単体テスト（Bukkit サーバー不要）。 */
class GuideCommandBridgeTest {

    private static final Logger LOG = Logger.getLogger("GuideCommandBridgeTest");

    /** 送信メッセージを記録する最小 Player/CommandSender プロキシ。 */
    private static final class FakePlayer implements java.lang.reflect.InvocationHandler {
        final UUID uuid = UUID.randomUUID();
        final List<String> messages = new ArrayList<>();
        Set<String> listeningChannels = Set.of();

        Player asPlayer() {
            return (Player)
                    Proxy.newProxyInstance(
                            Player.class.getClassLoader(), new Class<?>[] {Player.class}, this);
        }

        CommandSender asSender() {
            return (CommandSender)
                    Proxy.newProxyInstance(
                            CommandSender.class.getClassLoader(),
                            new Class<?>[] {CommandSender.class},
                            this);
        }

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
            String name = method.getName();
            return switch (name) {
                case "getUniqueId" -> uuid;
                case "getName" -> "tester";
                case "isOnline", "hasPermission" -> true;
                case "getListeningPluginChannels" -> listeningChannels;
                case "sendMessage" -> {
                    if (args != null && args.length == 1 && args[0] != null) {
                        messages.add(String.valueOf(args[0]));
                    }
                    yield null;
                }
                default -> defaultValue(method.getReturnType());
            };
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == double.class) {
                return 0.0d;
            }
            if (type == float.class) {
                return 0.0f;
            }
            if (type == Optional.class) {
                return Optional.empty();
            }
            if (type == String.class) {
                return "";
            }
            if (Set.class.isAssignableFrom(type)) {
                return Set.of();
            }
            if (List.class.isAssignableFrom(type)) {
                return List.of();
            }
            return null;
        }
    }

    private static GuideService newService(GuideStore store) {
        return new GuideService(
                store,
                true,
                Runnable::run,
                (playerId, key) -> {},
                (playerId, message) -> {},
                LOG);
    }

    @Test
    void statusNextHelpAndUsageGoToChat(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        try {
            GuideService service = newService(store);
            GuideCommand command = new GuideCommand(service, null, null);
            FakePlayer fake = new FakePlayer();
            Player player = fake.asPlayer();
            service.markStep(fake.uuid, AdventureGuideSteps.CH1_MENU);

            fake.messages.clear();
            assertTrue(command.onCommand(player, null, "guide", new String[] {"status"}));
            String joined = String.join("\n", fake.messages);
            assertTrue(joined.contains("進捗 1/21"), joined);
            assertTrue(joined.contains("第1章 はじめの一歩: 1/3（進行中）"), joined);
            assertTrue(joined.contains("第7章 拡張・やり込み: 0/3（未着手）"), joined);
            assertTrue(joined.contains("次の一歩"), joined);
            assertTrue(joined.contains("総合ガイドを開く"), joined);

            fake.messages.clear();
            assertTrue(command.onCommand(player, null, "guide", new String[] {"next"}));
            joined = String.join("\n", fake.messages);
            assertTrue(joined.contains("次の一歩"), joined);
            assertTrue(joined.contains("/kasegi"), joined);

            fake.messages.clear();
            assertTrue(command.onCommand(player, null, "guide", new String[] {"hint"}));
            assertTrue(String.join("\n", fake.messages).contains("ヒント:"));

            fake.messages.clear();
            assertTrue(command.onCommand(player, null, "guide", new String[] {"help"}));
            assertTrue(String.join("\n", fake.messages).contains("/guide status"), fake.messages.toString());

            fake.messages.clear();
            assertTrue(command.onCommand(player, null, "guide", new String[] {"bogus"}));
            assertTrue(String.join("\n", fake.messages).contains("使い方"), fake.messages.toString());
        } finally {
            store.close();
        }
    }

    @Test
    void nonPlayerSenderIsRejectedWithChat(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        try {
            GuideCommand command = new GuideCommand(newService(store), null, null);
            FakePlayer fake = new FakePlayer();
            assertTrue(
                    command.onCommand(
                            fake.asSender(), null, "guide", new String[] {"status"}));
            assertEquals(1, fake.messages.size());
            assertTrue(fake.messages.get(0).contains("プレイヤーのみ"), fake.messages.toString());
        } finally {
            store.close();
        }
    }

    @Test
    void tabCompletionListsSubcommandsOnlyOnFirstArg(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        try {
            GuideCommand command = new GuideCommand(newService(store), null, null);
            assertEquals(
                    List.of("status", "ui", "next", "help"),
                    command.onTabComplete(null, null, "guide", new String[] {""}));
            assertEquals(
                    List.of("status"),
                    command.onTabComplete(null, null, "guide", new String[] {"st"}));
            assertEquals(
                    List.of(),
                    command.onTabComplete(null, null, "guide", new String[] {"status", ""}));
        } finally {
            store.close();
        }
    }

    @Test
    void bridgeSendsOnlyWhenSubscribedElseGuidesToStatus(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        try {
            GuideService service = newService(store);
            List<byte[]> sent = new ArrayList<>();
            GuideCompanionBridge bridge =
                    new GuideCompanionBridge(service, (player, data) -> sent.add(data));

            FakePlayer unsubscribed = new FakePlayer();
            assertFalse(bridge.openUiForPlayer(unsubscribed.asPlayer()));
            assertTrue(sent.isEmpty());
            assertTrue(
                    unsubscribed.messages.stream().anyMatch(m -> m.contains("/guide status")),
                    unsubscribed.messages.toString());

            FakePlayer subscribed = new FakePlayer();
            subscribed.listeningChannels = Set.of(GuideWireCodec.S2C_CHANNEL);
            service.markStep(subscribed.uuid, AdventureGuideSteps.CH1_MENU);
            assertTrue(bridge.openUiForPlayer(subscribed.asPlayer()));
            assertEquals(1, sent.size());
            assertEquals(0x46475331, ByteBuffer.wrap(sent.get(0)).getInt());
        } finally {
            store.close();
        }
    }

    @Test
    void chestGuiSlotMappingsAreStable() {
        assertEquals(
                "ch1",
                GuideChestGui.chapterForTopSlot(10).orElseThrow().id());
        assertEquals(
                "ch7",
                GuideChestGui.chapterForTopSlot(16).orElseThrow().id());
        assertTrue(GuideChestGui.chapterForTopSlot(22).isEmpty());
        assertTrue(GuideChestGui.chapterForTopSlot(0).isEmpty());
        assertTrue(GuideChestGui.isDetailStepSlot(10));
        assertTrue(GuideChestGui.isDetailStepSlot(13));
        assertTrue(GuideChestGui.isDetailStepSlot(16));
        assertFalse(GuideChestGui.isDetailStepSlot(22)); // ゴール枠
    }

    @Test
    void chestGuiDetailTitleUsesDarkGrayForChapterPart() {
        // 明灰背景（#C6C6C6）上で WHITE は不可読なため、章名部分は DARK_GRAY であること。
        var chapter = GuideCatalog.chapterById("ch1").orElseThrow();
        var title = GuideChestGui.detailTitle(chapter);

        assertEquals(
                "冒険ガイド " + chapter.displayTitle(),
                PlainTextComponentSerializer.plainText().serialize(title));
        // プレフィックスは GOLD bold を維持。
        assertEquals(NamedTextColor.GOLD, GuideChestGui.DETAIL_TITLE_PREFIX.color());
        assertEquals(
                TextDecoration.State.TRUE,
                GuideChestGui.DETAIL_TITLE_PREFIX.style().decoration(TextDecoration.BOLD));
        assertEquals(1, title.children().size());
        var chapterPart = title.children().get(0);
        assertEquals(
                chapter.displayTitle(),
                PlainTextComponentSerializer.plainText().serialize(chapterPart));
        assertEquals(NamedTextColor.DARK_GRAY, chapterPart.color());
        assertNotEquals(NamedTextColor.WHITE, chapterPart.color());
        assertEquals(
                TextDecoration.State.FALSE, chapterPart.style().decoration(TextDecoration.BOLD));
    }
}
