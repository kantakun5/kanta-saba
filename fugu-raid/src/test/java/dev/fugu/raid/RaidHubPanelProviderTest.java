package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.raid.RaidHubPanelProvider.ActionOutcome;
import dev.fugu.raid.RaidHubPanelProvider.OpSnapshot;
import dev.fugu.raid.RaidHubPanelProvider.StatusSnapshot;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class RaidHubPanelProviderTest {
    private static final UUID PLAYER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Test
    void supportsRaidStatusAndOpRaidOnly() {
        FakeRuntime rt = new FakeRuntime();
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);
        assertEquals(Set.of("raid_status", "op_raid"), provider.supportedEntryIds());
    }

    @Test
    void raidStatusRejectsWithoutUsePermissionFailClosed() {
        FakeRuntime rt = new FakeRuntime();
        rt.usePermission = false;
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "raid_status")).join();
        assertEquals("権限なし", view.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, view.statusTone());
        assertTrue(view.actions().isEmpty());

        HubPanelView actView =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Tester", "raid_status", RaidHubPanelProvider.ACT_OPEN_UI))
                        .join();
        assertEquals("権限なし", actView.statusBadge());
        assertEquals(-1, rt.lastOpenedTab);
    }

    @Test
    void raidStatusInspectAndActionsReflectState() {
        FakeRuntime rt = new FakeRuntime();
        rt.statusSnapshot =
                new StatusSnapshot(
                        false,
                        "ACTIVE",
                        true,
                        "run-9",
                        "Tier 2",
                        315L,
                        2,
                        true,
                        false,
                        "熟練探索者",
                        10,
                        8,
                        3,
                        25_000L,
                        "Tier 2",
                        true,
                        true,
                        true,
                        2,
                        4,
                        List.of("★Tester", "✓Mate"),
                        1,
                        4,
                        1_800L,
                        false);
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "raid_status")).join();
        assertEquals("raid_status", view.entryId());
        assertEquals(4, view.metrics().size());
        assertEquals(3, view.sections().size());
        assertEquals(5, view.actions().size());
        assertNull(view.input());

        assertTrue(findAction(view, RaidHubPanelProvider.ACT_OPEN_UI).enabled());
        assertTrue(findAction(view, RaidHubPanelProvider.ACT_JOIN_RUN).enabled());
        assertFalse(findAction(view, RaidHubPanelProvider.ACT_CANCEL_WAIT).enabled());
        assertTrue(findAction(view, RaidHubPanelProvider.ACT_SELL_ARTIFACTS).enabled());
        assertTrue(findAction(view, RaidHubPanelProvider.ACT_REFRESH).enabled());

        HubPanelView opened =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Tester", "raid_status", RaidHubPanelProvider.ACT_OPEN_UI))
                        .join();
        assertEquals(0, rt.lastOpenedTab);
        assertEquals(HubPanelView.TONE_OK, opened.noticeTone());

        HubPanelView joined =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Tester", "raid_status", RaidHubPanelProvider.ACT_JOIN_RUN))
                        .join();
        assertTrue(rt.joinCalled);
        assertTrue(joined.refreshDashboard());

        HubPanelView sold =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID,
                                        "Tester",
                                        "raid_status",
                                        RaidHubPanelProvider.ACT_SELL_ARTIFACTS))
                        .join();
        assertTrue(rt.sellCalled);
        assertTrue(sold.refreshDashboard());
    }

    @Test
    void joinProcessingOutcomeShowsWarnProcessingAndConfirmedShowsOk() {
        // B-271 P2-4: an async join that has not settled must be displayed as
        // processing (warn tone, refresh, explicit non-success message) — never as a
        // completed/success join; only a confirmed outcome shows the OK tone.
        FakeRuntime rt = new FakeRuntime();
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);

        rt.joinOutcome =
                ActionOutcome.processing("参加を受け付けました（処理中）。確定結果はチャットでご確認ください");
        HubPanelView processing =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Tester", "raid_status", RaidHubPanelProvider.ACT_JOIN_RUN))
                        .join();
        assertTrue(rt.joinCalled);
        assertEquals(HubPanelView.TONE_WARN, processing.noticeTone(), "processing must not look like success");
        assertTrue(processing.refreshDashboard());
        assertTrue(processing.notice().contains("処理中"));
        assertFalse(processing.notice().contains("参加しました！"));

        rt.joinOutcome = ActionOutcome.okRefresh("レイドランに参加しました");
        HubPanelView confirmed =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Tester", "raid_status", RaidHubPanelProvider.ACT_JOIN_RUN))
                        .join();
        assertEquals(HubPanelView.TONE_OK, confirmed.noticeTone());
        assertTrue(confirmed.refreshDashboard());
        assertEquals("レイドランに参加しました", confirmed.notice());
    }

    @Test
    void opRaidRejectsNonAdminFailClosedOnInspectAndAct() {
        FakeRuntime rt = new FakeRuntime();
        rt.adminOrOp = false;
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);

        HubPanelView inspectView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "op_raid")).join();
        assertEquals("権限なし", inspectView.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, inspectView.statusTone());
        assertTrue(inspectView.actions().isEmpty());

        HubPanelView actView =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Tester", "op_raid", RaidHubPanelProvider.ACT_OP_END))
                        .join();
        assertEquals("権限なし", actView.statusBadge());
        assertFalse(rt.endCalled);
    }

    @Test
    void opRaidProvidesInputAndHandlesAdminActionsAndInputParsing() {
        FakeRuntime rt = new FakeRuntime();
        rt.adminOrOp = true;
        rt.opSnapshot =
                new OpSnapshot(
                        false,
                        "IDLE",
                        false,
                        "",
                        "",
                        0L,
                        0,
                        18,
                        RaidRoomCatalog.CATALOG_SIZE,
                        0,
                        14,
                        "metrics=ok",
                        "world=fugu_raid built=true",
                        List.of());
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(PLAYER_ID, "Admin", "op_raid")).join();
        assertNotNull(view.input());
        assertEquals(HubPanelView.Input.MODE_TEXT, view.input().mode());
        assertEquals(32, view.input().maxLength());
        assertEquals(4, view.metrics().size());
        assertEquals(2, view.sections().size());
        assertEquals(6, view.actions().size());
        assertFalse(findAction(view, RaidHubPanelProvider.ACT_OP_END).enabled());
        assertTrue(findAction(view, RaidHubPanelProvider.ACT_OP_REBUILD).enabled());

        HubPanelView opUi =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Admin", "op_raid", RaidHubPanelProvider.ACT_OPEN_OP_UI))
                        .join();
        assertEquals(4, rt.lastOpenedTab);
        assertEquals(HubPanelView.TONE_OK, opUi.noticeTone());

        HubPanelView codexUi =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID,
                                        "Admin",
                                        "op_raid",
                                        RaidHubPanelProvider.ACT_OPEN_CODEX_UI))
                        .join();
        assertEquals(3, rt.lastOpenedTab);
        assertEquals(HubPanelView.TONE_OK, codexUi.noticeTone());

        HubPanelView rebuildValid =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID,
                                        "Admin",
                                        "op_raid",
                                        RaidHubPanelProvider.ACT_OP_REBUILD,
                                        "987654"))
                        .join();
        assertEquals("987654", rt.lastSeedInput);
        assertEquals(HubPanelView.TONE_OK, rebuildValid.noticeTone());

        HubPanelView rebuildBad =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID,
                                        "Admin",
                                        "op_raid",
                                        RaidHubPanelProvider.ACT_OP_REBUILD,
                                        "not-a-number"))
                        .join();
        assertEquals(HubPanelView.TONE_WARN, rebuildBad.noticeTone());

        HubPanelView resetCd =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID,
                                        "Admin",
                                        "op_raid",
                                        RaidHubPanelProvider.ACT_OP_RESETCD,
                                        "TargetPlayer"))
                        .join();
        assertEquals("TargetPlayer", rt.lastResetCdInput);
        assertEquals(HubPanelView.TONE_OK, resetCd.noticeTone());
    }

    @Test
    void openUiActionsAreDisabledWhenInRaidWorldAndRejectedOnClick() {
        FakeRuntime rt = new FakeRuntime();
        rt.adminOrOp = true;
        rt.inRaid = true;
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);

        HubPanelView statusView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "raid_status")).join();
        assertFalse(findAction(statusView, RaidHubPanelProvider.ACT_OPEN_UI).enabled());

        HubPanelView opView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_ID, "Admin", "op_raid")).join();
        assertFalse(findAction(opView, RaidHubPanelProvider.ACT_OPEN_OP_UI).enabled());
        assertFalse(findAction(opView, RaidHubPanelProvider.ACT_OPEN_CODEX_UI).enabled());

        HubPanelView rejectedStatus =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Tester", "raid_status", RaidHubPanelProvider.ACT_OPEN_UI))
                        .join();
        assertEquals(HubPanelView.TONE_WARN, rejectedStatus.noticeTone());
        assertEquals(-1, rt.lastOpenedTab);

        HubPanelView rejectedOp =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Admin", "op_raid", RaidHubPanelProvider.ACT_OPEN_OP_UI))
                        .join();
        assertEquals(HubPanelView.TONE_WARN, rejectedOp.noticeTone());
        assertEquals(-1, rt.lastOpenedTab);

        HubPanelView rejectedCodex =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_ID, "Admin", "op_raid", RaidHubPanelProvider.ACT_OPEN_CODEX_UI))
                        .join();
        assertEquals(HubPanelView.TONE_WARN, rejectedCodex.noticeTone());
        assertEquals(-1, rt.lastOpenedTab);
    }

    private static HubPanelView.Action findAction(HubPanelView view, String id) {
        return view.actions().stream()
                .filter(a -> id.equals(a.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing action " + id));
    }

    private static final class FakeRuntime implements RaidHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean online = true;
        boolean usePermission = true;
        boolean adminOrOp = false;
        boolean inRaid = false;
        int lastOpenedTab = -1;
        boolean joinCalled;
        boolean cancelCalled;
        boolean sellCalled;
        boolean endCalled;
        String lastSeedInput;
        String lastResetCdInput;
        ActionOutcome joinOutcome = ActionOutcome.okRefresh("joined");

        StatusSnapshot statusSnapshot =
                new StatusSnapshot(
                        false,
                        "IDLE",
                        false,
                        "",
                        "",
                        0L,
                        0,
                        false,
                        false,
                        "見習い",
                        0,
                        0,
                        0,
                        0L,
                        "Tier 1",
                        false,
                        false,
                        false,
                        1,
                        4,
                        List.of(),
                        0,
                        0,
                        0L,
                        false);

        OpSnapshot opSnapshot =
                new OpSnapshot(
                        false,
                        "IDLE",
                        false,
                        "",
                        "",
                        0L,
                        0,
                        0,
                        RaidRoomCatalog.CATALOG_SIZE,
                        0,
                        0,
                        "metrics=none",
                        "status=ok",
                        List.of());

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void runOnMain(Runnable task) {
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public boolean hasUsePermission(UUID playerId) {
            return usePermission;
        }

        @Override
        public boolean isAdminOrOp(UUID playerId) {
            return adminOrOp;
        }

        @Override
        public boolean isInRaidOrActive(UUID playerId) {
            return inRaid;
        }

        @Override
        public boolean openCompanionUi(UUID playerId, int tab) {
            if (inRaid) {
                return false;
            }
            lastOpenedTab = tab;
            return true;
        }

        @Override
        public ActionOutcome joinActiveRun(UUID playerId) {
            joinCalled = true;
            return joinOutcome;
        }

        @Override
        public ActionOutcome cancelPendingWait(UUID playerId) {
            cancelCalled = true;
            return ActionOutcome.okRefresh("cancelled");
        }

        @Override
        public ActionOutcome sellArtifacts(UUID playerId) {
            sellCalled = true;
            return ActionOutcome.okRefresh("sold");
        }

        @Override
        public StatusSnapshot readStatusSnapshot(UUID playerId) {
            if (!inRaid || statusSnapshot.inRaidWorld()) {
                return statusSnapshot;
            }
            return new StatusSnapshot(
                    true,
                    statusSnapshot.runStateName(),
                    statusSnapshot.runBusy(),
                    statusSnapshot.activeRunId(),
                    statusSnapshot.activeTierName(),
                    statusSnapshot.remainingSec(),
                    statusSnapshot.participantCount(),
                    statusSnapshot.canJoinActiveRun(),
                    statusSnapshot.canCancelWait(),
                    statusSnapshot.rankName(),
                    statusSnapshot.runsStarted(),
                    statusSnapshot.extractions(),
                    statusSnapshot.bossKills(),
                    statusSnapshot.totalLootCoins(),
                    statusSnapshot.selectedTierName(),
                    statusSnapshot.inParty(),
                    statusSnapshot.isPartyLeader(),
                    statusSnapshot.partyAllReady(),
                    statusSnapshot.partyMemberCount(),
                    statusSnapshot.partyMaxMembers(),
                    statusSnapshot.partyMemberSummaries(),
                    statusSnapshot.incomingInviteCount(),
                    statusSnapshot.carriedArtifactCount(),
                    statusSnapshot.carriedArtifactCoins(),
                    statusSnapshot.exchangeInFlight());
        }

        @Override
        public ActionOutcome adminEndRun(UUID playerId) {
            endCalled = true;
            return ActionOutcome.okRefresh("ended");
        }

        @Override
        public ActionOutcome adminRebuild(UUID playerId, String seedInput) {
            lastSeedInput = seedInput;
            if (seedInput != null && !seedInput.isBlank()) {
                try {
                    Long.parseLong(seedInput.trim());
                } catch (NumberFormatException ex) {
                    return ActionOutcome.fail("invalid seed");
                }
            }
            return ActionOutcome.ok("rebuilt");
        }

        @Override
        public ActionOutcome adminResetCooldown(UUID playerId, String targetInput) {
            lastResetCdInput = targetInput;
            return ActionOutcome.ok("reset");
        }

        @Override
        public OpSnapshot readOpSnapshot(UUID playerId) {
            if (!inRaid || opSnapshot.inRaidWorld()) {
                return opSnapshot;
            }
            return new OpSnapshot(
                    true,
                    opSnapshot.runStateName(),
                    opSnapshot.runActiveOrStarting(),
                    opSnapshot.activeRunId(),
                    opSnapshot.activeTierName(),
                    opSnapshot.remainingSec(),
                    opSnapshot.participantCount(),
                    opSnapshot.uniqueTemplates(),
                    opSnapshot.totalTemplates(),
                    opSnapshot.aliveMobs(),
                    opSnapshot.plannedMobs(),
                    opSnapshot.metricsLine(),
                    opSnapshot.statusLine(),
                    opSnapshot.participantNames());
        }
    }
}
