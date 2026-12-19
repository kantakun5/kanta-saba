package dev.fugu.chatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProgressNotifierTest {

    private ChatAiTestFakes.FakePlayerState playerState;
    private ChatAiTestFakes.MutableTicker nano;
    private ChatAiTestFakes.MutableTicker tick;
    private ChatAiTestFakes.FakeGateway gateway;
    private ProgressNotifier notifier;
    private AtomicBoolean allow;
    private ProgressNotifier.DisplayGate gate;

    @BeforeEach
    void setUp() {
        playerState = new ChatAiTestFakes.FakePlayerState();
        nano = new ChatAiTestFakes.MutableTicker(0L);
        tick = new ChatAiTestFakes.MutableTicker(0L);
        gateway = new ChatAiTestFakes.FakeGateway();
        notifier = new ProgressNotifier(gateway, false, nano, tick);
        allow = new AtomicBoolean(true);
        gate = (player, requestId) -> allow.get();
    }

    private UUID beginRequest() {
        UUID requestId = UUID.randomUUID();
        notifier.begin(playerState.player, requestId, gate);
        return requestId;
    }

    @Test
    void beginShowsAcceptedOnlyWhenGateAllows() {
        UUID allowed = beginRequest();
        assertTrue(playerState.hasMessageContaining("質問を受け付けました。"));
        assertTrue(notifier.isTracking(allowed));

        allow.set(false);
        UUID denied = UUID.randomUUID();
        int before = playerState.messages.size();
        notifier.begin(playerState.player, denied, gate);
        assertEquals(before, playerState.messages.size());
        assertFalse(notifier.isTracking(denied));
    }

    @Test
    void thinkingStageWaitsAtLeast300ms() {
        UUID requestId = beginRequest();
        nano.addMillis(100);
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.THINKING, gate);
        assertFalse(playerState.hasMessageContaining("思考中"));
        nano.addMillis(200);
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.THINKING, gate);
        assertTrue(playerState.hasMessageContaining("思考中"));
    }

    @Test
    void investigatingStageWaitsAtLeast500msSinceLastShownStage() {
        UUID requestId = beginRequest();
        nano.addMillis(300);
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.THINKING, gate);
        nano.addMillis(300);
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.INVESTIGATING, gate);
        assertFalse(playerState.hasMessageContaining("調査中"));
        nano.addMillis(200);
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.INVESTIGATING, gate);
        assertTrue(playerState.hasMessageContaining("調査中"));
    }

    @Test
    void stagesAreShownInOrderAndOutOfOrderStagesAreSuppressed() {
        UUID requestId = beginRequest();
        nano.addMillis(1_000);
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.INVESTIGATING, gate);
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.COMPOSING, gate);
        nano.addMillis(1_000);
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.THINKING, gate);
        int accepted = indexOf("質問を受け付けました。");
        int investigating = indexOf("調査中");
        int composing = indexOf("回答を作成中");
        assertTrue(accepted >= 0 && investigating > accepted && composing > investigating);
        assertFalse(playerState.hasMessageContaining("思考中"));
    }

    @Test
    void fastCompletionOmitsUnshownStagesButStillAnswers() {
        UUID requestId = beginRequest();
        notifier.stage(playerState.player, requestId, ProgressNotifier.Stage.THINKING, gate);
        notifier.complete(playerState.player, requestId, "即答です", gate);
        assertFalse(playerState.hasMessageContaining("思考中"));
        assertTrue(playerState.hasMessageContaining("[フグAI] 即答です"));
        assertFalse(notifier.isTracking(requestId));
    }

    @Test
    void completeUsesCustomPersonaHeaderWhenAsked() {
        UUID requestId = beginRequest();
        notifier.complete(playerState.player, requestId, "やあ", gate, true);
        // The first outgoing line after acceptance carries the [AI] header.
        assertTrue(playerState.messages.stream().anyMatch(m -> m.startsWith("[AI] やあ")));
    }

    @Test
    void completeIsExactlyOnce() {
        UUID requestId = beginRequest();
        notifier.complete(playerState.player, requestId, "一度だけ", gate);
        int afterFirst = playerState.messages.size();
        notifier.complete(playerState.player, requestId, "二度目は出ない", gate);
        assertEquals(afterFirst, playerState.messages.size());
        assertFalse(playerState.hasMessageContaining("二度目は出ない"));
    }

    @Test
    void gateClosingBetweenAnswerChunksSuppressesTheRest() {
        UUID requestId = beginRequest();
        AtomicInteger gateCalls = new AtomicInteger(0);
        ProgressNotifier.DisplayGate closingGate =
                (player, id) -> gateCalls.getAndIncrement() == 0;
        String longAnswer = "あ".repeat(600);
        notifier.complete(playerState.player, requestId, longAnswer, closingGate);
        // Exactly one answer chunk (the first) was sent before the gate closed.
        long answerChunks =
                playerState.messages.stream().filter(m -> m.contains("あ")).count();
        assertEquals(1, answerChunks);
    }

    @Test
    void failAndFailUnknownSendTerminalMessagesAndClearTracking() {
        UUID failed = beginRequest();
        notifier.fail(playerState.player, failed, gate);
        assertTrue(playerState.hasMessageContaining("応答を取得できませんでした"));
        assertFalse(notifier.isTracking(failed));

        UUID unknown = beginRequest();
        notifier.failUnknown(playerState.player, unknown, gate);
        assertTrue(playerState.hasMessageContaining("処理結果を確認中です"));
        assertFalse(notifier.isTracking(unknown));
    }

    @Test
    void cancelSuppressesLaterOutputForThatRequestOnly() {
        UUID first = beginRequest();
        UUID second = beginRequest();
        notifier.cancel(first);
        assertFalse(notifier.isTracking(first));
        assertTrue(notifier.isTracking(second));
        notifier.complete(playerState.player, first, "古い回答", gate);
        assertFalse(playerState.hasMessageContaining("古い回答"));
        notifier.complete(playerState.player, second, "新しい回答", gate);
        assertTrue(playerState.hasMessageContaining("新しい回答"));
    }

    @Test
    void cancelPlayerStopsOnlyThatPlayersRequests() {
        ChatAiTestFakes.FakePlayerState other = new ChatAiTestFakes.FakePlayerState();
        UUID mine = beginRequest();
        UUID theirs = UUID.randomUUID();
        notifier.begin(other.player, theirs, gate);
        notifier.cancelPlayer(playerState.id);
        assertFalse(notifier.isTracking(mine));
        assertTrue(notifier.isTracking(theirs));
        notifier.complete(other.player, theirs, "相手の回答", gate);
        assertTrue(other.hasMessageContaining("相手の回答"));
    }

    @Test
    void defaultConstructorsNeverTouchTheActionBarGateway() {
        ChatAiTestFakes.FakeGateway recording = new ChatAiTestFakes.FakeGateway();
        ProgressNotifier chatOnly = new ProgressNotifier(recording);
        UUID requestId = UUID.randomUUID();
        ProgressNotifier.DisplayGate always = (player, id) -> true;
        chatOnly.begin(playerState.player, requestId, always);
        chatOnly.stage(playerState.player, requestId, ProgressNotifier.Stage.COMPOSING, always);
        chatOnly.complete(playerState.player, requestId, "チャットのみ", always);
        assertEquals(0, recording.totalCalls());
        assertEquals(0, playerState.directActionBarSends.get());
        assertTrue(playerState.hasMessageContaining("チャットのみ"));
        assertFalse(chatOnly.isActionBarEnabled());
    }

    @Test
    void enabledBarWithUnavailableGatewayStaysChatOnlyAndNeverSendsDirectly() {
        ProgressNotifier enabled = new ProgressNotifier(gateway, true, nano, tick);
        gateway.free = false;
        UUID requestId = beginRequestOn(enabled);
        nano.addMillis(1_000);
        tick.addNanos(10);
        enabled.stage(playerState.player, requestId, ProgressNotifier.Stage.COMPOSING, gate);
        enabled.complete(playerState.player, requestId, "バーなしでも回答", gate);
        assertTrue(playerState.hasMessageContaining("バーなしでも回答"));
        assertEquals(0, playerState.directActionBarSends.get());
        // At most the single initial acquire attempt may reach an unavailable gateway;
        // renew/release must never be invented without a held lease.
        assertTrue(gateway.acquireCalls.get() <= 1);
        assertEquals(0, gateway.renewCalls.get());
    }

    @Test
    void isTrackingIsReadOnly() {
        UUID requestId = beginRequest();
        assertTrue(notifier.isTracking(requestId));
        assertTrue(notifier.isTracking(requestId));
        notifier.complete(playerState.player, requestId, "まだ出る", gate);
        assertTrue(playerState.hasMessageContaining("まだ出る"));
    }

    @Test
    void stageForUnknownRequestIsIgnored() {
        notifier.stage(
                playerState.player, UUID.randomUUID(), ProgressNotifier.Stage.THINKING, gate);
        assertTrue(playerState.messages.isEmpty());
    }

    private UUID beginRequestOn(ProgressNotifier target) {
        UUID requestId = UUID.randomUUID();
        target.begin(playerState.player, requestId, gate);
        return requestId;
    }

    private int indexOf(String fragment) {
        for (int index = 0; index < playerState.messages.size(); index++) {
            if (playerState.messages.get(index).contains(fragment)) {
                return index;
            }
        }
        return -1;
    }
}
