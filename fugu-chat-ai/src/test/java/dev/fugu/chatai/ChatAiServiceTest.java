package dev.fugu.chatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatAiServiceTest {

    private ChatAiService.AskOutcome awaitOutcome(CompletableFuture<ChatAiService.AskOutcome> future)
            throws Exception {
        return future.get(15, TimeUnit.SECONDS);
    }

    private ChatAiTestFakes.Harness pendingHarness(ChatAiConfig config) {
        return harnessWithExecutor(
                config,
                Executors.newCachedThreadPool(
                        runnable -> {
                            Thread thread = new Thread(runnable, "chatai-test-worker");
                            thread.setDaemon(true);
                            return thread;
                        }),
                true);
    }

    private ChatAiTestFakes.Harness harnessWithExecutor(
            ChatAiConfig config, ExecutorService executor, boolean pendingClient) {
        ChatAiTestFakes.Harness harness = new ChatAiTestFakes.Harness(config, executor, true);
        harness.client.pendingMode = pendingClient;
        return harness;
    }

    private static ExecutorService fixedPool(int threads) {
        return Executors.newFixedThreadPool(
                threads,
                runnable -> {
                    Thread thread = new Thread(runnable, "chatai-test-fixed");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    @Test
    void disabledBeforeStartAndWhenConfigDisabled() throws Exception {
        ChatAiTestFakes.Harness notStarted =
                new ChatAiTestFakes.Harness(ChatAiTestFakes.enabledLocalConfig(), Runnable::run, false);
        try {
            var outcome =
                    awaitOutcome(
                            notStarted.service.submitQuestion(
                                    notStarted.playerState.player, "質問です"));
            assertEquals(ChatAiService.OutcomeStatus.DISABLED, outcome.status());
            assertEquals(0, notStarted.client.calls.size());
            assertTrue(notStarted.playerState.hasMessageContaining("停止中"));
        } finally {
            notStarted.shutdown();
        }

        ChatAiTestFakes.Harness disabled =
                ChatAiTestFakes.Harness.create(
                        ChatAiTestFakes.localConfig(false, true, null, null, null));
        try {
            var outcome =
                    awaitOutcome(
                            disabled.service.submitQuestion(disabled.playerState.player, "質問です"));
            assertEquals(ChatAiService.OutcomeStatus.DISABLED, outcome.status());
            assertEquals(0, disabled.client.calls.size());
        } finally {
            disabled.shutdown();
        }
    }

    @Test
    void routeNotReadyIsDisabledWithoutConsentGuidanceOrCollection() throws Exception {
        ChatAiTestFakes.Harness harness =
                ChatAiTestFakes.Harness.create(
                        ChatAiTestFakes.localConfig(true, false, null, null, null));
        try {
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問です"));
            assertEquals(ChatAiService.OutcomeStatus.DISABLED, outcome.status());
            assertEquals(0, harness.data.captureCalls.get());
            assertEquals(0, harness.client.calls.size());
            assertTrue(harness.playerState.components.isEmpty());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void tooLongQuestionIsRejectedWithoutClientCall() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(
                                    harness.playerState.player, "a".repeat(201)));
            assertEquals(ChatAiService.OutcomeStatus.REJECTED, outcome.status());
            assertEquals(0, harness.client.calls.size());
            assertTrue(harness.playerState.hasMessageContaining("200 文字以内"));
            assertFalse(harness.limiter.isInFlight(harness.playerState.id));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void missingConsentShowsGuidanceWithoutCollectingAndGrantDoesNotResend() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(
                                    harness.playerState.player, "今日のクエストは？"));
            assertEquals(ChatAiService.OutcomeStatus.REJECTED, outcome.status());
            assertEquals(0, harness.data.captureCalls.get());
            assertEquals(0, harness.data.collectCalls.get());
            assertEquals(0, harness.client.calls.size());
            assertTrue(harness.requestStore.reserved.isEmpty());
            assertTrue(harness.playerState.hasMessageContaining("同意が必要です"));
            assertTrue(harness.playerState.hasMessageContaining("送信先:"));
            assertTrue(harness.playerState.hasMessageContaining("/ai consent revoke"));

            String nonce = extractGrantNonce(harness.playerState);
            assertFalse(nonce.isBlank());
            assertTrue(harness.service.grantConsentByNonce(harness.playerState.player, nonce));
            // Granting must not resend the held question automatically.
            assertEquals(0, harness.client.calls.size());

            var second =
                    awaitOutcome(
                            harness.service.submitQuestion(
                                    harness.playerState.player, "今日のクエストは？"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, second.status());
            assertEquals(1, harness.client.calls.size());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void successfulQuestionCommitsOnceDisplaysOnceAndCountsDaily() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiTestFakes.FakePlayerState bystander = new ChatAiTestFakes.FakePlayerState();
            bystander.grant("fugu.chatai.use");
            harness.grantConsentForHarnessPlayer();

            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(
                                    harness.playerState.player, "今日のクエストは？"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, outcome.status());
            assertEquals("テスト回答", outcome.answer());
            assertFalse(outcome.requestId().isBlank());

            assertEquals(1, harness.requestStore.commits.size());
            var commit = harness.requestStore.commits.get(0);
            assertEquals("今日のクエストは？", commit.userText());
            assertEquals("テスト回答", commit.assistantText());
            assertTrue(commit.saveHistory());
            assertEquals(outcome.requestId(), commit.accepted().requestId());
            assertEquals(
                    harness.service.loginGenerationOf(harness.playerState.id),
                    commit.accepted().loginGeneration());
            assertEquals(
                    harness.service.currentConfigGeneration(), commit.accepted().configGeneration());
            assertEquals(harness.history.generation.get(), commit.accepted().historyGeneration());
            assertNotEquals("", commit.accepted().dayKey());
            assertEquals("local", commit.accepted().provider());

            assertEquals(1, harness.budget.confirms.size());
            assertEquals(10L, harness.budget.confirms.get(0)[0]);
            assertEquals(5L, harness.budget.confirms.get(0)[1]);
            assertEquals(0L, harness.budget.confirms.get(0)[2]);
            assertTrue(harness.budget.released.isEmpty());
            assertTrue(harness.budget.unknownPending.isEmpty());

            String dayKey = ChatRateLimiter.dayKeyTokyo(harness.wallMs.get());
            assertEquals(1, harness.limiter.dailyCount(harness.playerState.id, dayKey));
            assertFalse(harness.limiter.isInFlight(harness.playerState.id));

            assertTrue(harness.playerState.hasMessageContaining("質問を受け付けました。"));
            assertTrue(harness.playerState.hasMessageContaining("[フグAI] テスト回答"));
            assertTrue(bystander.messages.isEmpty());
            assertTrue(
                    harness.data.lastNeeded.contains(ConsentPolicy.Category.LIFE_QUESTS),
                    "needed=" + harness.data.lastNeeded);
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void cooldownRejectsImmediateSecondQuestion() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.grantConsentForHarnessPlayer();
            var first =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "1つ目"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, first.status());
            var second =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "2つ目"));
            assertEquals(ChatAiService.OutcomeStatus.REJECTED, second.status());
            assertEquals(1, harness.client.calls.size());
            assertTrue(harness.playerState.hasMessageContaining("少し待ってください"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void dailyLimitRejectsAfterCooldownWithLimitOne() throws Exception {
        ChatAiConfig config =
                ChatAiTestFakes.localConfig(
                        true,
                        true,
                        new ChatAiConfig.Limits(10, 1, 200),
                        null,
                        null);
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.Harness.create(config);
        try {
            harness.grantConsentForHarnessPlayer();
            var first =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "1つ目"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, first.status());
            harness.nanoTicker.addMillis(11_000);
            var second =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "2つ目"));
            assertEquals(ChatAiService.OutcomeStatus.REJECTED, second.status());
            assertEquals(1, harness.client.calls.size());
            assertTrue(harness.playerState.hasMessageContaining("利用上限"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void personalInFlightRejectsSecondQuestionWhileFirstPending() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.grantConsentForHarnessPlayer();
            var firstFuture =
                    harness.service.submitQuestion(harness.playerState.player, "1つ目");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 1, "first question reaches client");

            var second =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "2つ目"));
            assertEquals(ChatAiService.OutcomeStatus.REJECTED, second.status());
            assertTrue(harness.playerState.hasMessageContaining("前の質問に回答を作成中"));

            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "テスト回答", new ChatAiClient.Usage(10, 5, 15)));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, awaitOutcome(firstFuture).status());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void globalConcurrencyRejectsThirdPlayer() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.grantConsentForHarnessPlayer();
            ChatAiTestFakes.FakePlayerState secondPlayer = new ChatAiTestFakes.FakePlayerState();
            secondPlayer.grant("fugu.chatai.use");
            harness.service.onPlayerJoin(secondPlayer.player);
            harness.grantConsentFor(secondPlayer);
            ChatAiTestFakes.FakePlayerState thirdPlayer = new ChatAiTestFakes.FakePlayerState();
            thirdPlayer.grant("fugu.chatai.use");
            harness.service.onPlayerJoin(thirdPlayer.player);
            harness.grantConsentFor(thirdPlayer);

            var first = harness.service.submitQuestion(harness.playerState.player, "1人目");
            var second = harness.service.submitQuestion(secondPlayer.player, "2人目");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 2, "two questions reach client");

            var third =
                    awaitOutcome(harness.service.submitQuestion(thirdPlayer.player, "3人目"));
            assertEquals(ChatAiService.OutcomeStatus.REJECTED, third.status());
            assertTrue(thirdPlayer.hasMessageContaining("混み合っています"));

            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "テスト回答", new ChatAiClient.Usage(10, 5, 15)));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, awaitOutcome(first).status());
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, awaitOutcome(second).status());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void notBilledFailureRollsBackWithoutSavingOrCounting() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.client.immediate = ChatAiClient.ChatResult.notBilledFailure("http_500");
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.FAILED, outcome.status());
            assertTrue(harness.requestStore.commits.isEmpty());
            assertEquals(1, harness.budget.released.size());
            assertTrue(harness.budget.unknownPending.isEmpty());
            assertEquals(List.of(true), List.copyOf(harness.requestStore.failBillingFlags));
            assertFalse(harness.limiter.isInFlight(harness.playerState.id));
            String dayKey = ChatRateLimiter.dayKeyTokyo(harness.wallMs.get());
            assertEquals(0, harness.limiter.dailyCount(harness.playerState.id, dayKey));
            assertTrue(harness.playerState.hasMessageContaining("応答を取得できませんでした"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void billingUnknownFailureKeepsBudgetPendingAndDoesNotSave() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.client.immediate =
                    ChatAiClient.ChatResult.billingUnknownFailure("timeout");
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.UNKNOWN_PENDING, outcome.status());
            assertTrue(harness.requestStore.commits.isEmpty());
            assertTrue(harness.budget.released.isEmpty());
            assertEquals(1, harness.budget.unknownPending.size());
            assertEquals(List.of(false), List.copyOf(harness.requestStore.failBillingFlags));
            assertTrue(harness.playerState.hasMessageContaining("処理結果を確認中です"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void clientTimeoutExceptionIsBillingUnknown() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.client.nextFuture =
                    CompletableFuture.failedFuture(new java.util.concurrent.TimeoutException());
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.UNKNOWN_PENDING, outcome.status());
            assertTrue(harness.requestStore.commits.isEmpty());
            assertEquals(1, harness.budget.unknownPending.size());
            assertTrue(harness.budget.released.isEmpty());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void emptyFormattedAnswerIsBillingUnknown() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.client.immediate =
                    ChatAiClient.ChatResult.success("   ", new ChatAiClient.Usage(10, 5, 15));
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.UNKNOWN_PENDING, outcome.status());
            assertTrue(harness.requestStore.commits.isEmpty());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void budgetReserveEmptyFailsBeforeSend() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.budget.reserveEmpty = true;
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.FAILED, outcome.status());
            assertEquals(0, harness.client.calls.size());
            assertTrue(harness.requestStore.commits.isEmpty());
            assertTrue(harness.requestStore.cancelNotSentCalls.get() >= 1);
            assertTrue(harness.budget.released.isEmpty());
            assertFalse(harness.limiter.isInFlight(harness.playerState.id));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void commitRollbackFalseDoesNotDisplayOrCount() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.requestStore.commitResult = Boolean.FALSE;
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.FAILED, outcome.status());
            assertFalse(harness.playerState.hasMessageContaining("テスト回答"));
            assertEquals(1, harness.budget.confirms.size());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void commitExceptionIsUnknownPendingWithoutResend() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.requestStore.commitException = new IllegalStateException("fake commit lost");
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.UNKNOWN_PENDING, outcome.status());
            assertEquals(1, harness.client.calls.size());
            assertEquals(1, harness.budget.unknownPending.size());
            assertFalse(harness.playerState.hasMessageContaining("テスト回答"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void clearDuringPendingClientCallDiscardsAnswerAndHistory() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.grantConsentForHarnessPlayer();
            var future =
                    harness.service.submitQuestion(harness.playerState.player, "消えるはずの質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 1, "question reaches client");
            assertTrue(
                    harness.service.clearHistory(harness.playerState.id).get(10, TimeUnit.SECONDS));

            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "消えてはいけない回答", new ChatAiClient.Usage(10, 5, 15)));
            var outcome = awaitOutcome(future);
            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, outcome.status());
            assertTrue(harness.requestStore.commits.isEmpty());
            assertFalse(harness.playerState.hasMessageContaining("消えてはいけない回答"));
            // Billing really happened, so the reservation is confirmed rather than released.
            assertEquals(1, harness.budget.confirms.size());
            assertTrue(harness.budget.released.isEmpty());

            harness.client.pendingMode = false;
            harness.nanoTicker.addMillis(11_000);
            var after =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "次の質問"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, after.status());
            assertEquals(1, harness.requestStore.commits.size());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void revokeDuringPendingDiscardsAnswer() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.grantConsentForHarnessPlayer();
            var future =
                    harness.service.submitQuestion(harness.playerState.player, "質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 1, "question reaches client");
            harness.service.invalidatePlayer(harness.playerState.id);
            assertTrue(harness.service.revokeConsent(harness.playerState.player));

            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "見せてはいけない回答", new ChatAiClient.Usage(10, 5, 15)));
            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, awaitOutcome(future).status());
            assertTrue(harness.requestStore.commits.isEmpty());
            assertFalse(harness.playerState.hasMessageContaining("見せてはいけない回答"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void reloadDuringPendingCancelsAndBumpsGeneration() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.grantConsentForHarnessPlayer();
            String generationBefore = harness.service.currentConfigGeneration();
            var future =
                    harness.service.submitQuestion(harness.playerState.player, "質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 1, "question reaches client");
            harness.service.reload(harness.config);
            assertNotEquals(generationBefore, harness.service.currentConfigGeneration());

            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "旧世代の回答", new ChatAiClient.Usage(10, 5, 15)));
            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, awaitOutcome(future).status());
            assertTrue(harness.requestStore.commits.isEmpty());
            assertFalse(harness.playerState.hasMessageContaining("旧世代の回答"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void invalidationAfterCommitDecisionSuppressesDisplayButKeepsCommit() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.grantConsentForHarnessPlayer();
            AtomicReference<ChatAiService> serviceRef = new AtomicReference<>(harness.service);
            harness.requestStore.onCommit =
                    () -> serviceRef.get().invalidatePlayer(harness.playerState.id);
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            // The TX itself committed; only the late display is suppressed (history keeps it).
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, outcome.status());
            assertEquals(1, harness.requestStore.commits.size());
            assertFalse(harness.playerState.hasMessageContaining("テスト回答"));
            String dayKey = ChatRateLimiter.dayKeyTokyo(harness.wallMs.get());
            assertEquals(1, harness.limiter.dailyCount(harness.playerState.id, dayKey));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void externalQuestionOnlyCollectsNothingAndSendsNoHistoryOrPersona() throws Exception {
        ChatAiTestFakes.Harness harness =
                ChatAiTestFakes.Harness.create(ChatAiTestFakes.enabledExternalConfig(false));
        try {
            harness.grantConsentForHarnessPlayer();
            harness.persona.value = java.util.Optional.of("人格テキスト");
            harness.history.recentRows =
                    List.of(
                            ChatAiTestFakes.storedMessage(
                                    "req-old",
                                    dev.fugu.chatai.store.StoredMessage.Role.USER,
                                    "昔の質問"));
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(
                                    harness.playerState.player, "今日のクエストは？"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, outcome.status());
            assertEquals(0, harness.data.collectCalls.get());
            assertEquals(ConsentPolicy.Scope.EXTERNAL, harness.prompt.lastScope);
            assertEquals("", harness.prompt.lastInput.personaText());
            assertTrue(harness.prompt.lastInput.recentHistory().isEmpty());
            assertTrue(harness.prompt.lastInput.relatedHistory().isEmpty());
            assertFalse(harness.prompt.lastInput.playerData().balanceMinor().available());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void externalPersonalCollectsOnlyApprovedAndNeededCategories() throws Exception {
        ChatAiTestFakes.Harness harness =
                ChatAiTestFakes.Harness.create(ChatAiTestFakes.enabledExternalConfig(true));
        try {
            ConsentPolicy.Policy policy =
                    new ConsentPolicy(harness.config)
                            .policyFor(
                                    ConsentPolicy.Scope.EXTERNAL,
                                    Set.of(ConsentPolicy.Category.LIFE_QUESTS));
            harness.grantConsentFor(harness.playerState, policy, Set.of(ConsentPolicy.Category.LIFE_QUESTS));

            var quest =
                    awaitOutcome(
                            harness.service.submitQuestion(
                                    harness.playerState.player, "今日のクエストは？"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, quest.status());
            assertEquals(Set.of(ConsentPolicy.Category.LIFE_QUESTS), harness.data.lastNeeded);
            assertEquals(
                    Set.of(ConsentPolicy.Category.LIFE_QUESTS), harness.prompt.lastApproved);
            assertTrue(
                    harness.prompt.lastNeeded.contains(ConsentPolicy.Category.LIFE_QUESTS));

            harness.nanoTicker.addMillis(11_000);
            var money =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "お金はいくら？"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, money.status());
            // BALANCE was not approved, so the second question collects nothing at all.
            assertEquals(1, harness.data.collectCalls.get());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void slowAnswerShowsStagesInOrderBeforeAnswer() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.grantConsentForHarnessPlayer();
            var future =
                    harness.service.submitQuestion(harness.playerState.player, "遅い質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 1, "question reaches client");
            harness.nanoTicker.addMillis(2_000);
            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "遅い回答", new ChatAiClient.Usage(10, 5, 15)));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, awaitOutcome(future).status());
            int accepted = indexOf(harness.playerState, "質問を受け付けました。");
            int composing = indexOf(harness.playerState, "回答を作成中");
            int answer = indexOf(harness.playerState, "遅い回答");
            assertTrue(accepted >= 0, harness.playerState.joinedMessages());
            assertTrue(composing > accepted, harness.playerState.joinedMessages());
            assertTrue(answer > composing, harness.playerState.joinedMessages());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void canDisplayTracksInFlightLifecycle() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.grantConsentForHarnessPlayer();
            var future =
                    harness.service.submitQuestion(harness.playerState.player, "質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.requestStore.lastAccepted != null, "request reserved");
            String requestId = harness.requestStore.lastAccepted.requestId();
            assertTrue(harness.service.canDisplay(harness.playerState.player, requestId));
            harness.service.invalidatePlayer(harness.playerState.id);
            assertFalse(harness.service.canDisplay(harness.playerState.player, requestId));
            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "テスト回答", new ChatAiClient.Usage(10, 5, 15)));
            awaitOutcome(future);
            assertFalse(harness.service.canDisplay(harness.playerState.player, requestId));
            assertFalse(harness.service.canDisplay(harness.playerState.player, "not-a-uuid"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void neededCategoriesMapQuestionTopics() {
        assertTrue(
                ChatAiService.neededCategoriesFor("今日のクエストは？")
                        .contains(ConsentPolicy.Category.LIFE_QUESTS));
        Set<ConsentPolicy.Category> hunter = ChatAiService.neededCategoriesFor("ハンターのレベルは？");
        assertTrue(hunter.contains(ConsentPolicy.Category.COMBAT));
        assertTrue(hunter.contains(ConsentPolicy.Category.JOBS));
        assertTrue(
                ChatAiService.neededCategoriesFor("お金はいくら持ってる？")
                        .contains(ConsentPolicy.Category.BALANCE));
        assertTrue(ChatAiService.neededCategoriesFor("天気は？").isEmpty());
    }

    @Test
    void submitWithoutUsePermissionIsRejected() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            ChatAiTestFakes.FakePlayerState noPerm = new ChatAiTestFakes.FakePlayerState();
            harness.service.onPlayerJoin(noPerm.player);
            var outcome =
                    awaitOutcome(harness.service.submitQuestion(noPerm.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.REJECTED, outcome.status());
            assertEquals(0, harness.client.calls.size());
            if (harness.client.calls.size() != 0) {
                fail("client must not be called without permission");
            }
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void queuedQuestionIsBlockedAfterRevokeWhileWorkersBusy() throws Exception {
        ChatAiTestFakes.Harness harness =
                harnessWithExecutor(ChatAiTestFakes.enabledLocalConfig(), fixedPool(2), true);
        try {
            harness.grantConsentForHarnessPlayer();
            ChatAiTestFakes.FakePlayerState secondPlayer = new ChatAiTestFakes.FakePlayerState();
            secondPlayer.grant("fugu.chatai.use");
            harness.service.onPlayerJoin(secondPlayer.player);
            harness.grantConsentFor(secondPlayer);

            var first = harness.service.submitQuestion(harness.playerState.player, "先行1");
            var second = harness.service.submitQuestion(secondPlayer.player, "先行2");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 2, "two questions reach client");
            // Both workers are busy in the client call; this question only queues (no flight).
            var queued =
                    harness.service.submitQuestion(harness.playerState.player, "キュー内の質問");

            // Main-thread equivalent of /ai consent revoke: epoch advance + local consent close.
            harness.service.invalidatePlayer(harness.playerState.id);
            assertTrue(
                    harness.service
                            .consentService()
                            .closeLocally(harness.playerState.id, harness.nowInstant()));
            assertTrue(harness.service.revokeConsent(harness.playerState.player));

            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "テスト回答", new ChatAiClient.Usage(10, 5, 15)));
            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, awaitOutcome(first).status());
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, awaitOutcome(second).status());
            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, awaitOutcome(queued).status());
            assertEquals(2, harness.client.calls.size());
            assertTrue(
                    harness.requestStore.commits.stream()
                            .noneMatch(commit -> "キュー内の質問".equals(commit.userText())));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void queuedQuestionIsBlockedAfterClearWhileWorkersBusy() throws Exception {
        ChatAiTestFakes.Harness harness =
                harnessWithExecutor(ChatAiTestFakes.enabledLocalConfig(), fixedPool(2), true);
        try {
            harness.grantConsentForHarnessPlayer();
            ChatAiTestFakes.FakePlayerState secondPlayer = new ChatAiTestFakes.FakePlayerState();
            secondPlayer.grant("fugu.chatai.use");
            harness.service.onPlayerJoin(secondPlayer.player);
            harness.grantConsentFor(secondPlayer);

            var first = harness.service.submitQuestion(harness.playerState.player, "先行1");
            var second = harness.service.submitQuestion(secondPlayer.player, "先行2");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 2, "two questions reach client");
            var queued =
                    harness.service.submitQuestion(harness.playerState.player, "キュー内の質問");

            assertTrue(
                    harness.service.clearHistory(harness.playerState.id).get(15, TimeUnit.SECONDS));

            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "テスト回答", new ChatAiClient.Usage(10, 5, 15)));
            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, awaitOutcome(first).status());
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, awaitOutcome(second).status());
            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, awaitOutcome(queued).status());
            assertEquals(2, harness.client.calls.size());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void dayKeyIsCapturedAtSubmitAcrossTokyoBoundary() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.client.pendingMode = false;
            harness.wallMs.set(Instant.parse("2026-12-18T16:59:59Z").toEpochMilli());
            harness.data.collectEntered = new CountDownLatch(1);
            harness.data.collectGate = new CountDownLatch(1);
            harness.grantConsentForHarnessPlayer();

            var future =
                    harness.service.submitQuestion(harness.playerState.player, "境界跨ぎの質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.data.collectEntered.getCount() == 0, "collect entered");
            // Worker crosses Tokyo 02:00 (2026-12-19 02:00:01 JST) while collecting.
            harness.wallMs.set(Instant.parse("2026-12-18T17:00:01Z").toEpochMilli());
            harness.data.collectGate.countDown();

            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, awaitOutcome(future).status());
            assertEquals(1, harness.requestStore.reserved.size());
            assertEquals("2026-12-18", harness.requestStore.reserved.get(0).dayKey());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void cancelBeforeHandoffHasZeroClientCalls() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.client.pendingMode = false;
            harness.grantConsentForHarnessPlayer();
            CountDownLatch promptEntered = new CountDownLatch(1);
            CountDownLatch promptGate = new CountDownLatch(1);
            harness.prompt.beforeBuild =
                    () -> {
                        promptEntered.countDown();
                        try {
                            promptGate.await(15, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    };

            var future = harness.service.submitQuestion(harness.playerState.player, "質問");
            ChatAiTestFakes.awaitCondition(
                    () -> promptEntered.getCount() == 0, "prompt build entered");
            harness.service.invalidatePlayer(harness.playerState.id);
            assertTrue(
                    harness.service
                            .consentService()
                            .closeLocally(harness.playerState.id, harness.nowInstant()));
            promptGate.countDown();

            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, awaitOutcome(future).status());
            assertEquals(0, harness.client.calls.size());
            assertTrue(harness.requestStore.commits.isEmpty());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void handoffFirstThenCancelDiscardsAnswer() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.grantConsentForHarnessPlayer();
            var future = harness.service.submitQuestion(harness.playerState.player, "質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.client.calls.size() == 1, "question handed off to client");

            harness.service.invalidatePlayer(harness.playerState.id);
            assertTrue(
                    harness.service
                            .consentService()
                            .closeLocally(harness.playerState.id, harness.nowInstant()));
            harness.client.completeAllPending(
                    ChatAiClient.ChatResult.success(
                            "引渡し後の回答", new ChatAiClient.Usage(10, 5, 15)));

            assertEquals(ChatAiService.OutcomeStatus.CANCELLED, awaitOutcome(future).status());
            assertEquals(1, harness.client.calls.size());
            assertTrue(harness.requestStore.commits.isEmpty());
            assertFalse(harness.playerState.hasMessageContaining("引渡し後の回答"));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void handoffDeadlineExpiredHasZeroClientCalls() throws Exception {
        ChatAiTestFakes.Harness harness = pendingHarness(ChatAiTestFakes.enabledLocalConfig());
        try {
            harness.client.pendingMode = false;
            harness.data.collectEntered = new CountDownLatch(1);
            harness.data.collectGate = new CountDownLatch(1);
            harness.grantConsentForHarnessPlayer();

            var future = harness.service.submitQuestion(harness.playerState.player, "質問");
            ChatAiTestFakes.awaitCondition(
                    () -> harness.data.collectEntered.getCount() == 0, "collect entered");
            harness.nanoTicker.addMillis(31_000);
            harness.data.collectGate.countDown();

            assertEquals(ChatAiService.OutcomeStatus.FAILED, awaitOutcome(future).status());
            assertEquals(0, harness.client.calls.size());
            assertEquals(1, harness.budget.released.size());
            assertTrue(harness.requestStore.commits.isEmpty());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void durableDailyLimitRejectsAfterRestartSimulation() throws Exception {
        ChatAiTestFakes.FakeRequestStore.enforceDurableDaily = true;
        try {
            ChatAiConfig config =
                    ChatAiTestFakes.localConfig(
                            true, true, new ChatAiConfig.Limits(10, 1, 200), null, null);
            ChatAiTestFakes.Harness first = ChatAiTestFakes.Harness.create(config);
            ChatAiTestFakes.Harness second = null;
            try {
                first.grantConsentForHarnessPlayer();
                var accepted =
                        awaitOutcome(
                                first.service.submitQuestion(first.playerState.player, "1件目"));
                assertEquals(ChatAiService.OutcomeStatus.COMPLETED, accepted.status());
                assertEquals(1, first.requestStore.lastDailyLimit);

                // Restart equivalent: fresh service/limiter memory, same player identity and
                // the same durable daily counts in the fake ledger.
                second = ChatAiTestFakes.Harness.create(config);
                second.service.onPlayerJoin(first.playerState.player);
                second.grantConsentFor(first.playerState);
                var rejected =
                        awaitOutcome(
                                second.service.submitQuestion(
                                        first.playerState.player, "日次超過の質問"));
                assertEquals(ChatAiService.OutcomeStatus.REJECTED, rejected.status());
                assertTrue(first.playerState.hasMessageContaining("利用上限"));
                assertEquals(0, second.client.calls.size());
                assertTrue(second.requestStore.commits.isEmpty());
                assertFalse(second.limiter.isInFlight(first.playerState.id));
            } finally {
                first.shutdown();
                if (second != null) {
                    second.shutdown();
                }
            }
        } finally {
            ChatAiTestFakes.FakeRequestStore.enforceDurableDaily = false;
        }
    }

    @Test
    void reloadKeepsSameLimiterInstanceAndDailyCount() throws Exception {
        ChatAiTestFakes.Harness harness = ChatAiTestFakes.create();
        try {
            harness.grantConsentForHarnessPlayer();
            var outcome =
                    awaitOutcome(
                            harness.service.submitQuestion(harness.playerState.player, "質問"));
            assertEquals(ChatAiService.OutcomeStatus.COMPLETED, outcome.status());
            ChatRateLimiter before = harness.service.rateLimiter();
            String dayKey = ChatRateLimiter.dayKeyTokyo(harness.wallMs.get());
            assertEquals(1, before.dailyCount(harness.playerState.id, dayKey));

            harness.service.reload(
                    ChatAiTestFakes.localConfig(
                            true, true, new ChatAiConfig.Limits(10, 99, 200), null, null));

            assertSame(before, harness.service.rateLimiter());
            assertEquals(1, before.dailyCount(harness.playerState.id, dayKey));
        } finally {
            harness.shutdown();
        }
    }

    private static String extractGrantNonce(ChatAiTestFakes.FakePlayerState state) {
        for (net.kyori.adventure.text.Component component : state.components) {
            String command = runCommandOf(component);
            if (command.startsWith("/ai consent grant ")) {
                return command.substring("/ai consent grant ".length()).trim();
            }
            for (var child : component.children()) {
                String childCommand = runCommandOf(child);
                if (childCommand.startsWith("/ai consent grant ")) {
                    return childCommand.substring("/ai consent grant ".length()).trim();
                }
            }
        }
        return "";
    }

    private static String runCommandOf(net.kyori.adventure.text.Component component) {
        var event = component.clickEvent();
        if (event != null
                && net.kyori.adventure.text.event.ClickEvent.Action.RUN_COMMAND.equals(event.action())
                && event.payload()
                        instanceof net.kyori.adventure.text.event.ClickEvent.Payload.Text text) {
            return text.value();
        }
        return "";
    }

    private static int indexOf(ChatAiTestFakes.FakePlayerState state, String fragment) {
        for (int index = 0; index < state.messages.size(); index++) {
            if (state.messages.get(index).contains(fragment)) {
                return index;
            }
        }
        return -1;
    }
}
