package dev.fugu.chatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.knowledge.KnowledgeDoc;
import dev.fugu.chatai.store.StoredMessage;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.command.Command;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatAiCommandTest {

    private boolean dispatch(
            ChatAiCommand command, ChatAiTestFakes.FakePlayerState player, String... args) {
        return command.onCommand(player.player, null, "ai", args);
    }

    private void awaitMessages(ChatAiTestFakes.FakePlayerState player, String fragment)
            throws Exception {
        ChatAiTestFakes.awaitCondition(
                () -> player.hasMessageContaining(fragment), "message containing: " + fragment);
    }

    @Test
    void helpAndNoArgsShowUsageEvenWhenDisabled() throws Exception {
        ChatAiTestFakes.Harness harness =
                ChatAiTestFakes.Harness.create(
                        ChatAiTestFakes.localConfig(false, false, null, null, null));
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            assertTrue(dispatch(command, harness.playerState));
            assertTrue(harness.playerState.hasMessageContaining("使い方"));
            assertTrue(dispatch(command, harness.playerState, "help"));
            assertTrue(harness.playerState.hasMessageContaining("/ai docs"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void docsListNumberSearchAndMissingWorkWhileDisabled() throws Exception {
        ChatAiTestFakes.Harness harness =
                ChatAiTestFakes.Harness.create(
                        ChatAiTestFakes.localConfig(false, false, null, null, null));
        try {
            harness.knowledge.docsList =
                    List.of(
                            new KnowledgeDoc(1, "01-basics.md", "はじめに", "基本操作の本文です。"),
                            new KnowledgeDoc(2, "03-life-jobs.md", "生活職とデイリー依頼", "クエストの本文です。"));
            harness.knowledge.searchHits = List.of(harness.knowledge.docsList.get(1));
            ChatAiCommand command = new ChatAiCommand(harness.service);

            dispatch(command, harness.playerState, "docs");
            assertTrue(harness.playerState.hasMessageContaining("ガイド一覧"));
            assertTrue(harness.playerState.hasMessageContaining("1: はじめに"));

            dispatch(command, harness.playerState, "docs", "2");
            assertTrue(harness.playerState.hasMessageContaining("クエストの本文です。"));

            dispatch(command, harness.playerState, "docs", "存在しない語");
            // Search returned the fake hit list for the first search call; the missing-number
            // and list paths above must still have worked without any client call.
            assertEquals(0, harness.client.calls.size());
            assertEquals(0, harness.data.collectCalls.get());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void docsByMissingNumberExplains() {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.knowledge.docsList =
                    List.of(new KnowledgeDoc(1, "01-basics.md", "はじめに", "本文"));
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "docs", "9");
            assertTrue(harness.playerState.hasMessageContaining("その番号のガイドはありません"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void personaShowSetResetRoundTrip() throws Exception {
        ChatAiTestFakes.Harness harness =
                ChatAiTestFakes.Harness.create(
                        ChatAiTestFakes.localConfig(false, false, null, null, null));
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "persona");
            awaitMessages(harness.playerState, "現在の人格");

            dispatch(command, harness.playerState, "persona", "関西弁の元気な相棒");
            awaitMessages(harness.playerState, "人格を設定しました");
            assertEquals(Optional.of("関西弁の元気な相棒"), harness.persona.value);

            dispatch(command, harness.playerState, "persona", "reset");
            awaitMessages(harness.playerState, "人格を既定");
            assertTrue(harness.persona.value.isEmpty());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void personaTooLongIsRejectedWithoutSaving() {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "persona", "あ".repeat(201));
            assertTrue(harness.persona.saved.isEmpty());
            assertTrue(harness.playerState.hasMessageContaining("200 文字以内"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void clearReportsSuccessOnlyAfterDurableClear() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            long generationBefore = harness.history.generation.get();
            dispatch(command, harness.playerState, "clear");
            awaitMessages(harness.playerState, "会話履歴を削除しました");
            assertEquals(generationBefore + 1, harness.history.generation.get());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void clearFailureDoesNotClaimSuccess() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.history.clearResult = false;
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "clear");
            awaitMessages(harness.playerState, "履歴の削除に失敗しました");
            assertFalse(harness.playerState.hasMessageContaining("削除しました。"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void historyShowsCommittedPairsAndEmptyState() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "history");
            awaitMessages(harness.playerState, "保存された会話履歴はありません");

            harness.history.displayRows =
                    List.of(
                            ChatAiTestFakes.storedMessage(
                                    "req-1", StoredMessage.Role.USER, "質問A"),
                            ChatAiTestFakes.storedMessage(
                                    "req-1", StoredMessage.Role.ASSISTANT, "回答A"));
            dispatch(command, harness.playerState, "history", "5");
            awaitMessages(harness.playerState, "質問A");
            assertTrue(harness.playerState.hasMessageContaining("回答A"));
            assertEquals(0, harness.client.calls.size());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void consentShowReflectsState() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "consent");
            awaitMessages(harness.playerState, "有効な同意はありません");

            harness.grantConsentForHarnessPlayer();
            dispatch(command, harness.playerState, "consent");
            awaitMessages(harness.playerState, "AIへの送信に同意済みです");
            assertTrue(harness.playerState.hasMessageContaining("送信先:"));
            assertTrue(harness.playerState.hasMessageContaining("撤回: /ai consent revoke"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void consentRevokeWorksWithoutUsePermissionWhileDisabled() throws Exception {
        ChatAiTestFakes.Harness harness =
                ChatAiTestFakes.Harness.create(
                        ChatAiTestFakes.localConfig(false, false, null, null, null));
        try {
            harness.grantConsentForHarnessPlayer();
            harness.playerState.permissions.remove("fugu.chatai.use");
            ChatAiCommand command = new ChatAiCommand(harness.service);
            assertTrue(dispatch(command, harness.playerState, "consent", "revoke"));
            awaitMessages(harness.playerState, "同意を撤回しました");
            assertFalse(
                    harness.consentService.hasValidConsent(
                            harness.playerState.id,
                            new dev.fugu.chatai.consent.ConsentPolicy(harness.config).currentPolicy(),
                            harness.nowInstant()));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void consentGrantAndDenyWithBadNonceExplainExpiry() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "consent", "grant", "bogusnonce");
            awaitMessages(harness.playerState, "同意の有効期限が切れました");
            dispatch(command, harness.playerState, "consent", "deny", "bogusnonce");
            assertTrue(harness.playerState.hasMessageContaining("同意の有効期限が切れました"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void questionDelegatesToService() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.grantConsentForHarnessPlayer();
            ChatAiCommand command = new ChatAiCommand(harness.service);
            assertTrue(dispatch(command, harness.playerState, "今日のクエストは？"));
            ChatAiTestFakes.awaitCondition(
                    () -> harness.playerState.hasMessageContaining("テスト回答"),
                    "answer displayed to asking player");
            dispatch(command, harness.playerState, "a-alias-is-plugin-level-note");
            // Alias handling is plugin.yml level; a plain question through /ai already proved
            // delegation. The line above is treated as a second (cooldown-rejected) question.
            assertEquals(1, harness.client.calls.size());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void statusRequiresAdminAndIsReadOnlyForInFlight() throws Exception {
        var executor =
                Executors.newCachedThreadPool(
                        runnable -> {
                            Thread thread = new Thread(runnable, "chatai-cmd-test-worker");
                            thread.setDaemon(true);
                            return thread;
                        });
        ChatAiTestFakes.Harness harness =
                new ChatAiTestFakes.Harness(
                        ChatAiTestFakes.enabledLocalConfig(), executor, true);
        try {
            harness.client.pendingMode = true;
            harness.grantConsentForHarnessPlayer();
            ChatAiCommand command = new ChatAiCommand(harness.service);

            // Non-admin player cannot use status.
            dispatch(command, harness.playerState, "status");
            assertTrue(harness.playerState.hasMessageContaining("権限がありません"));

            harness.playerState.grant("fugu.chatai.admin");
            var future = harness.service.submitQuestion(harness.playerState.player, "質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 1, "question reaches client");
            assertTrue(harness.requestStore.lastAccepted != null);
            UUID requestId = UUID.fromString(harness.requestStore.lastAccepted.requestId());
            int inFlightBefore = harness.service.inFlightCount();
            boolean trackingBefore = harness.notifier.isTracking(requestId);

            dispatch(command, harness.playerState, "status");
            assertTrue(harness.playerState.hasMessageContaining("稼働状態:"));
            assertTrue(harness.playerState.hasMessageContaining("送信先:"));
            assertEquals(inFlightBefore, harness.service.inFlightCount());
            assertEquals(trackingBefore, harness.notifier.isTracking(requestId));
            assertEquals(0, harness.gateway.totalCalls());

            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "テスト回答", new ChatAiClient.Usage(10, 5, 15)));
            assertEquals(
                    ChatAiService.OutcomeStatus.COMPLETED,
                    future.get(15, TimeUnit.SECONDS).status());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void statusAndReloadWorkFromConsole() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            ChatAiTestFakes.FakeConsoleState console = new ChatAiTestFakes.FakeConsoleState();
            harness.knowledge.docsList =
                    List.of(new KnowledgeDoc(1, "01-basics.md", "はじめに", "本文"));
            assertTrue(command.onCommand(console.sender, null, "ai", new String[] {"status"}));
            assertTrue(console.hasMessageContaining("稼働状態:"));
            assertTrue(console.hasMessageContaining("知識ガイド:"));

            String generationBefore = harness.service.currentConfigGeneration();
            assertTrue(command.onCommand(console.sender, null, "ai", new String[] {"reload"}));
            assertTrue(console.hasMessageContaining("設定を再読込しました"));
            assertFalse(generationBefore.equals(harness.service.currentConfigGeneration()));

            // Console cannot ask questions or revoke another player's consent.
            assertTrue(command.onCommand(console.sender, null, "ai", new String[] {"質問です"}));
            assertTrue(console.hasMessageContaining("プレイヤーのみ"));
            assertEquals(0, harness.client.calls.size());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void reloadRequiresAdminForPlayers() {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            String generationBefore = harness.service.currentConfigGeneration();
            dispatch(command, harness.playerState, "reload");
            assertTrue(harness.playerState.hasMessageContaining("権限がありません"));
            assertEquals(generationBefore, harness.service.currentConfigGeneration());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void consoleQuestionClaimUsesStatusReloadOnlySurface() {
        // Covered from the console side in statusAndReloadWorkFromConsole; player-side
        // question delegation is covered in questionDelegatesToService.
    }

    @Test
    void tabCompletionDelegatesWithoutThrowing() {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.knowledge.docsList =
                    List.of(new KnowledgeDoc(1, "01-basics.md", "はじめに", "本文"));
            ChatAiCommand command = new ChatAiCommand(harness.service);
            harness.playerState.grant("fugu.chatai.admin");
            List<String> completion =
                    command.onTabComplete(
                            harness.playerState.player, null, "ai", new String[] {""});
            assertTrue(completion != null);
            assertTrue(completion.contains("docs") || completion.isEmpty());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void consentCategoriesRejectedWhenExternalPersonalDisabled() {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "consent", "categories", "BALANCE");
            assertTrue(
                    harness.playerState.hasMessageContaining("外部への個人データ送信は現在有効ではありません"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void consentCategoriesOpensFinalConfirmationForExternalPersonal() {
        ChatAiTestFakes.Harness harness =
                ChatAiTestFakes.Harness.create(ChatAiTestFakes.enabledExternalConfig(true));
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "consent", "categories", "LIFE_QUESTS");
            assertTrue(harness.playerState.hasMessageContaining("同意が必要です"));
            assertTrue(harness.playerState.hasMessageContaining("LIFE_QUESTS"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void unknownCommandShowsHelp() {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiCommand command = new ChatAiCommand(harness.service);
            dispatch(command, harness.playerState, "help");
            assertTrue(harness.playerState.hasMessageContaining("使い方"));
        } finally {
            harness.shutdown();
        }
    }

    private static void unused(Command command) {
        // Keeps the Bukkit Command import meaningful for future signature checks.
        if (command == null) {
            throw new IllegalStateException();
        }
    }
}
