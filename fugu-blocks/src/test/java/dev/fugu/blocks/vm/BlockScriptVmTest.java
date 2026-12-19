package dev.fugu.blocks.vm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.compat.OptionalPluginPresence;
import dev.fugu.blocks.compat.OptionalProtectionAdapter;
import dev.fugu.blocks.compat.ProtectionDecision;
import dev.fugu.blocks.vm.BlockScriptVm.Axis;
import dev.fugu.blocks.vm.BlockScriptVm.AuthorizationResult;
import dev.fugu.blocks.vm.BlockScriptVm.CausalBudgetToken;
import dev.fugu.blocks.vm.BlockScriptVm.VmExecutionRequest;
import dev.fugu.blocks.vm.BlockScriptVm.VmExecutionResult;
import dev.fugu.blocks.vm.BlockScriptVm.VmOutcome;
import dev.fugu.blocks.vm.BlockScriptVm.VmSubjectKind;
import dev.fugu.blocks.vm.VmPulsePort.ActivePulse;
import dev.fugu.blocks.vm.VmPulsePort.PulseRequest;
import dev.fugu.blocks.vm.VmPulsePort.PulseRequestKind;
import dev.fugu.blocks.vm.VmPulsePort.PulseResult;
import dev.fugu.blocks.vm.VmWorldPort.TeleportDestination;
import dev.fugu.blocks.vm.VmWorldPort.TeleportSafetyEvidence;
import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockScriptAst.Condition;
import dev.fugu.contracts.blocks.BlockScriptAst.ScriptNode;
import dev.fugu.contracts.blocks.BlockScriptAst.Trigger;
import dev.fugu.contracts.blocks.BlockToolKind;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * VM runtime gates (design 4.3): 3 subjects x 4 axes, protection UNKNOWN fail-closed,
 * causal token 256/257, 20t cooldowns (19t deny / 20t allow), 64/65 per-tick budget,
 * safe teleport and pulse start/extend/restore delegation.
 */
class BlockScriptVmTest {
    private static final String ACTOR = "actor-1";

    private static BlockPhysicsSpec solid() {
        return new BlockPhysicsSpec(BlockRenderLayer.SOLID, 0, true, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
    }

    private static BlockPhysicsSpec nonConductive() {
        return new BlockPhysicsSpec(BlockRenderLayer.SOLID, 0, false, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
    }

    private static VmExecutionRequest.Builder base(Trigger trigger) {
        return VmExecutionRequest.builder(trigger)
                .actorUuid(ACTOR)
                .worldUuid("world-uuid").worldName("world")
                .coords(10, 64, -5)
                .blockDefId("def1").creatorUuid("creator-1")
                .lifecycleState(BlockLifecycleState.ACTIVE)
                .cellState("ACTIVE")
                .revisions(1L, 1L)
                .visibility("PRIVATE")
                .actorAliveOnline(true).chunkLoaded(true).withinBorder(true).sameWorld(true)
                .physics(solid())
                .placement("p1", 1L)
                .serverTick(100L)
                .chanceRollPercent(50);
    }

    private static VmExecutionRequest breakRequest() {
        return base(Trigger.ON_BREAK)
                .breakTokenValid(true).frozenRecordPresent(true).placedRowAbsent(true)
                .build();
    }

    private static TeleportSafetyEvidence teleportEvidence(
            double actualDistance, boolean footing, boolean headroom, boolean chunkLoaded) {
        return new TeleportSafetyEvidence("world-uuid", "world-uuid", "world",
                14.0, 64.0, -5.0, actualDistance,
                true, true, chunkLoaded, footing, headroom, true);
    }

    private static BlockScriptVm vm(VmTestFakes.RecordingWorldPort world, VmTestFakes.RecordingPulsePort pulse) {
        return new BlockScriptVm(world, pulse);
    }

    private static BlockScriptAst single(ScriptNode node) {
        return BlockScriptAst.of(List.of(node));
    }

    // ------------------------------------------------------------ three subjects

    @Test
    void humanActorAtCellExecutes() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        VmExecutionResult result = vm.execute(
                single(ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "hi")),
                base(Trigger.ON_INTERACT).build());
        assertEquals(VmOutcome.COMPLETED, result.outcome());
        assertEquals(1, result.executedActions());
        assertEquals(List.of(ACTOR + "|hi"), world.messages);
    }

    @Test
    void unmannedPeriodicAllowedActionsOnly() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        ScriptNode sound = ScriptNode.sound(Trigger.ON_PERIODIC, Condition.ALWAYS,
                BlockScriptAst.ALLOWED_SOUNDS.iterator().next()).withPeriodicInterval(10);
        VmExecutionResult ok = vm.execute(single(sound),
                base(Trigger.ON_PERIODIC).subjectKind(VmSubjectKind.UNMANNED).actorUuid(null).build());
        assertEquals(VmOutcome.COMPLETED, ok.outcome());
        assertEquals(1, world.sounds.size());

        // Subject-required MESSAGE on an unmanned trigger: matrix + subject deny.
        ScriptNode message = ScriptNode.message(Trigger.ON_PERIODIC, Condition.ALWAYS, "hi")
                .withPeriodicInterval(10);
        VmExecutionRequest req = base(Trigger.ON_PERIODIC)
                .subjectKind(VmSubjectKind.UNMANNED).actorUuid(null).build();
        AuthorizationResult auth = vm.authorize(single(message), req);
        assertFalse(auth.allowed());
        assertTrue(auth.axis(Axis.TARGET).reasons().stream()
                .anyMatch(r -> r.contains("INVALID_SCRIPT_COMBINATION")), auth.reasons().toString());
        VmExecutionResult denied = vm.execute(single(message), req);
        assertEquals(VmOutcome.DENIED, denied.outcome());
        assertTrue(world.messages.isEmpty());

        // UNMANNED carrying an actor uuid is a subject/trigger inconsistency.
        AuthorizationResult mismatch = vm.authorize(single(sound),
                base(Trigger.ON_PERIODIC).subjectKind(VmSubjectKind.UNMANNED).build());
        assertFalse(mismatch.allowed());
        assertTrue(mismatch.reasons().toString().contains("UNMANNED subject must not carry"));
    }

    @Test
    void inventoryHolderSubjectIsStrict() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.message(Trigger.ON_INVENTORY, Condition.ALWAYS, "held"));
        VmExecutionRequest holder = base(Trigger.ON_INVENTORY).inventoryItemMatches(true).build();
        assertEquals(VmSubjectKind.INVENTORY_HOLDER, holder.subjectKind());
        assertEquals(VmOutcome.COMPLETED, vm.execute(ast, holder).outcome());
        assertEquals(1, world.messages.size());

        AuthorizationResult wrongSubject = vm.authorize(ast,
                base(Trigger.ON_INVENTORY).subjectKind(VmSubjectKind.HUMAN_ACTOR)
                        .inventoryItemMatches(true).build());
        assertFalse(wrongSubject.allowed());

        AuthorizationResult itemMismatch = vm.authorize(ast,
                base(Trigger.ON_INVENTORY).inventoryItemMatches(false).build());
        assertFalse(itemMismatch.axis(Axis.STATE).allowed());
        assertFalse(itemMismatch.allowed());
    }

    @Test
    void breakActorUsesFrozenEvidenceAndUnmannedBreakNeverOpens() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.message(Trigger.ON_BREAK, Condition.ALWAYS, "bye"));
        assertEquals(VmOutcome.COMPLETED, vm.execute(ast, breakRequest()).outcome());
        assertEquals(1, world.messages.size());

        AuthorizationResult noToken = vm.authorize(ast,
                base(Trigger.ON_BREAK).breakTokenValid(false).frozenRecordPresent(true)
                        .placedRowAbsent(true).build());
        assertFalse(noToken.axis(Axis.TARGET).allowed());

        AuthorizationResult rowStillThere = vm.authorize(ast,
                base(Trigger.ON_BREAK).breakTokenValid(true).frozenRecordPresent(true)
                        .placedRowAbsent(false).build());
        assertFalse(rowStillThere.axis(Axis.STATE).allowed());

        AuthorizationResult unmanned = vm.authorize(ast,
                base(Trigger.ON_BREAK).subjectKind(VmSubjectKind.UNMANNED).actorUuid(null)
                        .breakTokenValid(true).frozenRecordPresent(true).placedRowAbsent(true).build());
        assertFalse(unmanned.allowed());
    }

    // --------------------------------------------------------------- four axes

    @Test
    void fourAxesFailIndependently() {
        BlockScriptVm vm = vm(new VmTestFakes.RecordingWorldPort(), new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "hi"));

        AuthorizationResult stateFail = vm.authorize(ast,
                base(Trigger.ON_INTERACT).cellState("QUARANTINED").build());
        assertFalse(stateFail.axis(Axis.STATE).allowed());
        assertTrue(stateFail.axis(Axis.REVISION).allowed());
        assertTrue(stateFail.axis(Axis.TARGET).allowed());
        assertTrue(stateFail.axis(Axis.DISTRIBUTION).allowed());

        AuthorizationResult revisionFail = vm.authorize(ast,
                base(Trigger.ON_INTERACT).revisions(2L, 1L).build());
        assertTrue(revisionFail.axis(Axis.STATE).allowed());
        assertFalse(revisionFail.axis(Axis.REVISION).allowed());
        assertTrue(revisionFail.axis(Axis.TARGET).allowed());
        assertTrue(revisionFail.axis(Axis.DISTRIBUTION).allowed());

        AuthorizationResult targetFail = vm.authorize(ast,
                base(Trigger.ON_INTERACT).chunkLoaded(false).build());
        assertTrue(targetFail.axis(Axis.STATE).allowed());
        assertTrue(targetFail.axis(Axis.REVISION).allowed());
        assertFalse(targetFail.axis(Axis.TARGET).allowed());
        assertTrue(targetFail.axis(Axis.DISTRIBUTION).allowed());

        AuthorizationResult tombstone = vm.authorize(ast,
                base(Trigger.ON_INTERACT).lifecycleState(BlockLifecycleState.DELETED_TOMBSTONE).build());
        assertFalse(tombstone.axis(Axis.DISTRIBUTION).allowed());
        assertFalse(tombstone.axis(Axis.STATE).allowed());
        assertFalse(tombstone.allowed());

        // PRIVATE distribution keeps placed execution working (axis 4 allows PRIVATE).
        assertTrue(vm.authorize(ast, base(Trigger.ON_INTERACT).visibility("PRIVATE").build()).allowed());
    }

    @Test
    void protectionUnknownFailsClosedThroughRealAdapters() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptAst ast = single(ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "hi"));

        BlockScriptVm unknownVm = new BlockScriptVm(world, new VmTestFakes.RecordingPulsePort(), List.of(
                new OptionalProtectionAdapter("SignShop", OptionalPluginPresence.INSTALLED_ENABLED, null)));
        AuthorizationResult auth = unknownVm.authorize(ast, base(Trigger.ON_INTERACT).build());
        assertFalse(auth.axis(Axis.TARGET).allowed());
        assertTrue(auth.reasons().toString().contains("PROTECTION_UNKNOWN_FAIL_CLOSED"));
        assertEquals(VmOutcome.DENIED, unknownVm.execute(ast, base(Trigger.ON_INTERACT).build()).outcome());
        assertTrue(world.messages.isEmpty());

        // Installed-but-invalid plugin whose delegate would ALLOW is still UNKNOWN.
        BlockScriptVm invalidVm = new BlockScriptVm(world, new VmTestFakes.RecordingPulsePort(), List.of(
                new OptionalProtectionAdapter("SignShop", OptionalPluginPresence.INSTALLED_INVALID,
                        q -> ProtectionDecision.ALLOW)));
        assertFalse(invalidVm.authorize(ast, base(Trigger.ON_INTERACT).build()).allowed());

        // Absent plugin cannot object (adapter contract) -> ALLOW.
        BlockScriptVm absentVm = new BlockScriptVm(world, new VmTestFakes.RecordingPulsePort(), List.of(
                new OptionalProtectionAdapter("SignShop", OptionalPluginPresence.NOT_INSTALLED,
                        q -> ProtectionDecision.DENY)));
        assertTrue(absentVm.authorize(ast, base(Trigger.ON_INTERACT).build()).allowed());

        // Explicit DENY blocks.
        BlockScriptVm denyVm = new BlockScriptVm(world, new VmTestFakes.RecordingPulsePort(), List.of(
                new OptionalProtectionAdapter("Guard", OptionalPluginPresence.INSTALLED_ENABLED,
                        q -> ProtectionDecision.DENY)));
        assertFalse(denyVm.authorize(ast, base(Trigger.ON_INTERACT).build()).allowed());
    }

    // ------------------------------------------------------------- causal budget

    @Test
    void causalTokenAllows256AndRejects257WithoutPartialSpend() {
        CausalBudgetToken token = new CausalBudgetToken("origin-1", "p1", 1L);
        assertEquals(256, token.remainingSteps());
        assertTrue(token.trySpendSteps(255));
        assertTrue(token.trySpendSteps(1));
        assertEquals(0, token.remainingSteps());
        assertFalse(token.trySpendSteps(1));

        CausalBudgetToken fresh = new CausalBudgetToken("origin-2", "p1", 1L);
        assertFalse(fresh.trySpendSteps(257));
        assertEquals(256, fresh.remainingSteps(), "failed spend must not partially deduct");
    }

    @Test
    void vmSpendsNodeCostAgainstSharedToken() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "hi"));

        CausalBudgetToken nearlyEmpty = new CausalBudgetToken("o", "p1", 1L);
        assertTrue(nearlyEmpty.trySpendSteps(255)); // 1 left, MESSAGE node costs 2.
        VmExecutionResult denied = vm.execute(ast,
                base(Trigger.ON_INTERACT).causalToken(nearlyEmpty).build());
        assertEquals(VmOutcome.DENIED, denied.outcome());
        assertTrue(world.messages.isEmpty());
        assertTrue(denied.reasons().toString().contains("CAUSAL_BUDGET_EXCEEDED"));

        CausalBudgetToken exact = new CausalBudgetToken("o", "p1", 1L);
        assertTrue(exact.trySpendSteps(254)); // exactly the node cost left.
        VmExecutionResult ok = vm.execute(ast, base(Trigger.ON_INTERACT).causalToken(exact).build());
        assertEquals(VmOutcome.COMPLETED, ok.outcome());
        assertEquals(1, world.messages.size());
    }

    // ---------------------------------------------------------------- cooldowns

    @Test
    void launchCooldown19Denied20AllowedPerActorAndKind() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst launch = single(ScriptNode.launch(Trigger.ON_INTERACT, Condition.ALWAYS, 1.0));

        assertEquals(VmOutcome.COMPLETED, vm.execute(launch,
                base(Trigger.ON_INTERACT).serverTick(100L).build()).outcome());
        VmExecutionResult at119 = vm.execute(launch,
                base(Trigger.ON_INTERACT).serverTick(119L).build());
        assertEquals(1, world.launches.size(), "19t must be denied");
        assertEquals(1, at119.deniedActions());
        assertEquals(VmOutcome.COMPLETED_WITH_DENIALS, at119.outcome());

        // Another actor has an independent cooldown slot.
        assertEquals(VmOutcome.COMPLETED, vm.execute(launch,
                base(Trigger.ON_INTERACT).actorUuid("actor-2").serverTick(119L).build()).outcome());
        assertEquals(2, world.launches.size());

        assertEquals(VmOutcome.COMPLETED, vm.execute(launch,
                base(Trigger.ON_INTERACT).serverTick(120L).build()).outcome());
        assertEquals(3, world.launches.size(), "20t must be allowed");
    }

    @Test
    void teleportAndLaunchCooldownsAreIndependentKinds() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst teleport = single(ScriptNode.teleport(Trigger.ON_INTERACT, Condition.ALWAYS, 4.0));
        BlockScriptAst launch = single(ScriptNode.launch(Trigger.ON_INTERACT, Condition.ALWAYS, 1.0));
        assertEquals(VmOutcome.COMPLETED, vm.execute(teleport,
                base(Trigger.ON_INTERACT).serverTick(100L)
                        .teleportSafety(teleportEvidence(4.0, true, true, true)).build()).outcome());
        // LAUNCH by the same actor 19t later is a different cooldown kind: allowed.
        assertEquals(VmOutcome.COMPLETED, vm.execute(launch,
                base(Trigger.ON_INTERACT).serverTick(119L).build()).outcome());
        assertEquals(1, world.teleports.size());
        assertEquals(1, world.launches.size());
    }

    @Test
    void inventoryCooldownIsPerHolder20Ticks() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.message(Trigger.ON_INVENTORY, Condition.ALWAYS, "held"));
        assertEquals(VmOutcome.COMPLETED, vm.execute(ast,
                base(Trigger.ON_INVENTORY).inventoryItemMatches(true).serverTick(200L).build()).outcome());
        VmExecutionResult at219 = vm.execute(ast,
                base(Trigger.ON_INVENTORY).inventoryItemMatches(true).serverTick(219L).build());
        assertEquals(VmOutcome.DENIED, at219.outcome());
        assertTrue(at219.reasons().toString().contains("INVENTORY_COOLDOWN"));
        assertEquals(1, world.messages.size());
        assertEquals(VmOutcome.COMPLETED, vm.execute(ast,
                base(Trigger.ON_INVENTORY).inventoryItemMatches(true).serverTick(220L).build()).outcome());
        assertEquals(2, world.messages.size());
    }

    // -------------------------------------------------------------- tick budget

    @Test
    void tickBudgetAllows64AndSkips65th() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "hi"));
        for (int i = 0; i < 64; i++) {
            assertEquals(VmOutcome.COMPLETED,
                    vm.execute(ast, base(Trigger.ON_INTERACT).serverTick(500L).build()).outcome(), "trigger " + i);
        }
        VmExecutionResult sixtyFifth = vm.execute(ast,
                base(Trigger.ON_INTERACT).serverTick(500L).build());
        assertEquals(VmOutcome.SKIPPED_TICK_BUDGET, sixtyFifth.outcome());
        assertEquals(64, world.messages.size());
        assertEquals(64, vm.tickBudgetUsed(500L));

        assertEquals(VmOutcome.COMPLETED, vm.execute(ast,
                base(Trigger.ON_INTERACT).serverTick(501L).build()).outcome());
        assertEquals(65, world.messages.size());
    }

    // ----------------------------------------------------------------- teleport

    @Test
    void teleportRequiresSafeLandingEvidence() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.teleport(Trigger.ON_INTERACT, Condition.ALWAYS, 4.0));

        VmExecutionResult ok = vm.execute(ast, base(Trigger.ON_INTERACT)
                .teleportSafety(teleportEvidence(4.0, true, true, true)).build());
        assertEquals(VmOutcome.COMPLETED, ok.outcome());
        assertEquals(1, world.teleports.size());

        // Unsafe footing (suffocation/lava/void class) is denied at authorization.
        AuthorizationResult footing = vm.authorize(ast, base(Trigger.ON_INTERACT)
                .teleportSafety(teleportEvidence(4.0, false, true, true)).build());
        assertFalse(footing.allowed());
        assertTrue(footing.reasons().toString().contains("FOOTING_NOT_SOLID_SAFE"));

        AuthorizationResult headroom = vm.authorize(ast, base(Trigger.ON_INTERACT)
                .teleportSafety(teleportEvidence(4.0, true, false, true)).build());
        assertTrue(headroom.reasons().toString().contains("HEADROOM_TWO_BLOCKS_BLOCKED"));

        AuthorizationResult unloaded = vm.authorize(ast, base(Trigger.ON_INTERACT)
                .teleportSafety(teleportEvidence(4.0, true, true, false)).build());
        assertTrue(unloaded.reasons().toString().contains("DESTINATION_CHUNK_NOT_LOADED"));

        AuthorizationResult tooFar = vm.authorize(ast, base(Trigger.ON_INTERACT)
                .teleportSafety(teleportEvidence(8.0, true, true, true)).build());
        assertTrue(tooFar.reasons().toString().contains("DISTANCE_EXCEEDS_NODE_LIMIT"));

        AuthorizationResult missing = vm.authorize(ast, base(Trigger.ON_INTERACT).build());
        assertTrue(missing.reasons().toString().contains("SAFETY_EVIDENCE_MISSING"));
        assertEquals(1, world.teleports.size(), "no unsafe teleport may reach the port");
    }

    @Test
    void teleportDestinationProtectionIsFailClosed() {
        var world = new VmTestFakes.RecordingWorldPort();
        OptionalProtectionAdapter destGuard = new OptionalProtectionAdapter("Guard",
                OptionalPluginPresence.INSTALLED_ENABLED,
                q -> q.x() == 14 ? ProtectionDecision.DENY : ProtectionDecision.ALLOW);
        BlockScriptVm vm = new BlockScriptVm(world, new VmTestFakes.RecordingPulsePort(), List.of(destGuard));
        BlockScriptAst ast = single(ScriptNode.teleport(Trigger.ON_INTERACT, Condition.ALWAYS, 4.0));
        VmExecutionRequest request = base(Trigger.ON_INTERACT)
                .teleportSafety(teleportEvidence(4.0, true, true, true)).build();
        assertTrue(vm.teleportSafetyViolations(request, ast.nodes().get(0)).stream()
                .anyMatch(v -> v.contains("DESTINATION_PROTECTION_DENY")));
        assertEquals(VmOutcome.DENIED, vm.execute(ast, request).outcome());
        assertTrue(world.teleports.isEmpty());
    }

    // -------------------------------------------------------------------- pulse

    @Test
    void pulseActionStartsWhenAbsentAndExtendsWhenPowered() {
        var world = new VmTestFakes.RecordingWorldPort();
        var pulse = new VmTestFakes.RecordingPulsePort();
        BlockScriptVm vm = vm(world, pulse);
        BlockScriptAst ast = single(ScriptNode.pulseRedstone(Trigger.ON_INTERACT, Condition.ALWAYS, 20));

        assertEquals(VmOutcome.COMPLETED,
                vm.execute(ast, base(Trigger.ON_INTERACT).build()).outcome());
        assertEquals(1, pulse.requests.size());
        assertEquals(PulseRequestKind.START, pulse.requests.get(0).kind());

        pulse.active = Optional.of(new ActivePulse("pulse-1", 1L, "p1", 1L, "POWERED", 999L));
        assertEquals(VmOutcome.COMPLETED,
                vm.execute(ast, base(Trigger.ON_INTERACT).serverTick(101L).build()).outcome());
        assertEquals(PulseRequestKind.EXTEND, pulse.requests.get(1).kind());
        assertEquals("pulse-1", pulse.requests.get(1).existingPulseId());
        assertEquals(Long.valueOf(1L), pulse.requests.get(1).existingPulseGen());

        // EXTENDING rows belong to their own boundary: the VM action is denied, no port call.
        pulse.active = Optional.of(new ActivePulse("pulse-1", 1L, "p1", 1L, "EXTENDING", 999L));
        VmExecutionResult conflict = vm.execute(ast,
                base(Trigger.ON_INTERACT).serverTick(102L).build());
        assertEquals(VmOutcome.COMPLETED_WITH_DENIALS, conflict.outcome());
        assertEquals(2, pulse.requests.size());
    }

    @Test
    void pulseDelegationMethodsGatePhysicsAndRestoreMirrorGen() {
        var pulse = new VmTestFakes.RecordingPulsePort();
        BlockScriptVm vm = vm(new VmTestFakes.RecordingWorldPort(), pulse);
        PulseRequest restore = new PulseRequest(PulseRequestKind.RESTORE, "world-uuid", 10, 64, -5,
                "p1", 1L, "def1", 0, "origin-1", 0, "pulse-1", 1L, 100L, solid());
        PulseResult restored = vm.restorePulse(restore);
        assertEquals(VmPulsePort.PulseOutcome.RESTORED, restored.outcome());
        assertEquals(42L, restored.mirrorGen(), "restore-only fresh mirror_gen comes from the port");
        assertEquals(PulseRequestKind.RESTORE, pulse.requests.get(0).kind());

        PulseRequest badPhysics = new PulseRequest(PulseRequestKind.START, "world-uuid", 10, 64, -5,
                "p1", 1L, "def1", 20, "origin-1", 0, null, null, 100L, nonConductive());
        assertEquals(VmPulsePort.PulseOutcome.REJECTED_PHYSICS, vm.startPulse(badPhysics).outcome());
        assertEquals(1, pulse.requests.size(), "physics-rejected starts never reach the port");

        assertThrows(IllegalArgumentException.class, () -> vm.restorePulse(badPhysics));
    }

    @Test
    void pulsePhysicsMismatchDeniesExecutionBeforePort() {
        var world = new VmTestFakes.RecordingWorldPort();
        var pulse = new VmTestFakes.RecordingPulsePort();
        BlockScriptVm vm = vm(world, pulse);
        BlockScriptAst ast = single(ScriptNode.pulseRedstone(Trigger.ON_INTERACT, Condition.ALWAYS, 20));
        AuthorizationResult auth = vm.authorize(ast,
                base(Trigger.ON_INTERACT).physics(nonConductive()).build());
        assertFalse(auth.axis(Axis.TARGET).allowed());
        assertEquals(VmOutcome.DENIED, vm.execute(ast,
                base(Trigger.ON_INTERACT).physics(nonConductive()).build()).outcome());
        assertTrue(pulse.requests.isEmpty());
    }

    // --------------------------------------------------------------- conditions

    @Test
    void conditionEvaluationGatesActions() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());

        BlockScriptAst chance = single(ScriptNode.message(Trigger.ON_INTERACT,
                Condition.CHANCE_PERCENT, "hi").withChancePercent(50));
        assertEquals(1, vm.execute(chance,
                base(Trigger.ON_INTERACT).chanceRollPercent(50).build()).executedActions());
        VmExecutionResult missed = vm.execute(chance,
                base(Trigger.ON_INTERACT).chanceRollPercent(51).serverTick(101L).build());
        assertEquals(0, missed.executedActions());
        assertEquals(1, missed.skippedByCondition());

        world.playerWithinRadius = false;
        BlockScriptAst radius = single(ScriptNode.message(Trigger.ON_INTERACT,
                Condition.PLAYER_WITHIN_RADIUS, "hi").withPlayerRadius(5));
        assertEquals(1, vm.execute(radius,
                base(Trigger.ON_INTERACT).serverTick(102L).build()).skippedByCondition());

        world.day = false;
        BlockScriptAst night = single(ScriptNode.message(Trigger.ON_INTERACT, Condition.IS_NIGHT, "hi"));
        assertEquals(1, vm.execute(night,
                base(Trigger.ON_INTERACT).serverTick(103L).build()).executedActions());
        BlockScriptAst day = single(ScriptNode.message(Trigger.ON_INTERACT, Condition.IS_DAY, "hi"));
        assertEquals(1, vm.execute(day,
                base(Trigger.ON_INTERACT).serverTick(104L).build()).skippedByCondition());
    }

    @Test
    void portFailureBecomesUnknownPartialAndStops() {
        var world = new VmTestFakes.RecordingWorldPort();
        world.failOnSound = true;
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = BlockScriptAst.of(List.of(
                ScriptNode.sound(Trigger.ON_INTERACT, Condition.ALWAYS,
                        BlockScriptAst.ALLOWED_SOUNDS.iterator().next()),
                ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "after")));
        VmExecutionResult result = vm.execute(ast, base(Trigger.ON_INTERACT).build());
        assertEquals(VmOutcome.UNKNOWN_PARTIAL, result.outcome());
        assertTrue(result.partialEffectApplied());
        assertTrue(world.messages.isEmpty(), "execution stops at the unknown action (no replay)");
    }

    @Test
    void visibilityNullOrUnknownDeniesDistributionAxis() {
        // P-2 #9: visibility is mandatory (PRIVATE/PUBLIC); null is a denial, not a pass.
        BlockScriptVm vm = vm(new VmTestFakes.RecordingWorldPort(), new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "hi"));
        AuthorizationResult missing = vm.authorize(ast,
                base(Trigger.ON_INTERACT).visibility(null).build());
        assertFalse(missing.axis(Axis.DISTRIBUTION).allowed());
        assertTrue(missing.reasons().toString().contains("VISIBILITY_REQUIRED"));
        assertEquals(VmOutcome.DENIED,
                vm.execute(ast, base(Trigger.ON_INTERACT).visibility(null).build()).outcome());
        AuthorizationResult wrong = vm.authorize(ast,
                base(Trigger.ON_INTERACT).visibility("SECRET").build());
        assertFalse(wrong.axis(Axis.DISTRIBUTION).allowed());
        assertTrue(vm.authorize(ast, base(Trigger.ON_INTERACT).visibility("PUBLIC").build()).allowed());
    }

    @Test
    void teleportEvidenceRejectsNonFiniteAndNegativeDistance() {
        // P-2 #10: record-side immediate rejection of NaN / infinite / negative values.
        assertThrows(IllegalArgumentException.class, () ->
                new TeleportSafetyEvidence("world-uuid", "world-uuid", "world",
                        14.0, 64.0, -5.0, Double.NaN, true, true, true, true, true, true));
        assertThrows(IllegalArgumentException.class, () ->
                new TeleportSafetyEvidence("world-uuid", "world-uuid", "world",
                        14.0, 64.0, -5.0, -1.0, true, true, true, true, true, true));
        assertThrows(IllegalArgumentException.class, () ->
                new TeleportSafetyEvidence("world-uuid", "world-uuid", "world",
                        14.0, 64.0, -5.0, Double.POSITIVE_INFINITY,
                        true, true, true, true, true, true));
        assertThrows(IllegalArgumentException.class, () ->
                new TeleportSafetyEvidence("world-uuid", "world-uuid", "world",
                        Double.NaN, 64.0, -5.0, 1.0, true, true, true, true, true, true));
        assertThrows(IllegalArgumentException.class, () ->
                new TeleportDestination("world-uuid", 1.0, Double.NEGATIVE_INFINITY, 2.0));
        assertThrows(IllegalArgumentException.class, () ->
                new TeleportDestination("world-uuid", Double.POSITIVE_INFINITY, 64.0, 2.0));
    }

    @Test
    void perActionReauthorizationReadsLiveChunkState() {
        // P-2 #8: flipping the live chunk fact after the first action denies the second
        // (full 4-axis re-authorization), instead of trusting the initial snapshot.
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = BlockScriptAst.of(List.of(
                ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "one"),
                ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "two")));
        world.afterMessageHook = () -> world.chunkLoadedResult = false;
        VmExecutionResult result = vm.execute(ast, base(Trigger.ON_INTERACT).build());
        assertEquals(VmOutcome.COMPLETED_WITH_DENIALS, result.outcome());
        assertEquals(1, result.executedActions());
        assertEquals(1, result.deniedActions());
        assertEquals(1, world.messages.size());
        assertTrue(result.reasons().toString().contains("REAUTHORIZATION_DENIED"));
        assertTrue(result.reasons().toString().contains("CHUNK_NOT_LOADED"));
    }

    @Test
    void perActionReauthorizationViaRefreshHookCatchesRevisionDrift() {
        // P-2 #8: a refresh hook supplying fresh STATE/REVISION facts is re-authorized
        // before the second action; revision drift denies it without any effect.
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = BlockScriptAst.of(List.of(
                ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "one"),
                ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "two")));
        world.refreshHook = request -> world.messages.isEmpty()
                ? Optional.empty()
                : Optional.of(base(Trigger.ON_INTERACT).revisions(2L, 1L).build());
        VmExecutionResult result = vm.execute(ast, base(Trigger.ON_INTERACT).build());
        assertEquals(VmOutcome.COMPLETED_WITH_DENIALS, result.outcome());
        assertEquals(1, result.executedActions());
        assertEquals(1, world.messages.size());
        assertTrue(result.reasons().toString().contains("REVISION"));
        // A throwing refresh hook also denies (fail-closed), never crashes the VM loop.
        var world2 = new VmTestFakes.RecordingWorldPort();
        world2.refreshHook = request -> {
            throw new IllegalStateException("refresh boom");
        };
        BlockScriptVm vm2 = vm(world2, new VmTestFakes.RecordingPulsePort());
        VmExecutionResult failed = vm2.execute(
                single(ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "hi")),
                base(Trigger.ON_INTERACT).build());
        assertEquals(0, failed.executedActions());
        assertTrue(world2.messages.isEmpty());
        assertTrue(failed.reasons().toString().contains("REAUTHORIZATION_REFRESH_FAILURE"));
    }

    @Test
    void breakSelfGoesThroughSingleEntryPort() {
        var world = new VmTestFakes.RecordingWorldPort();
        BlockScriptVm vm = vm(world, new VmTestFakes.RecordingPulsePort());
        BlockScriptAst ast = single(ScriptNode.breakSelf(Trigger.ON_STEP, Condition.ALWAYS));
        assertEquals(VmOutcome.COMPLETED, vm.execute(ast, base(Trigger.ON_STEP).build()).outcome());
        assertEquals(1, world.breakSelfCalls);

        world.breakSelfResult = false;
        VmExecutionResult refused = vm.execute(ast,
                base(Trigger.ON_STEP).serverTick(101L).build());
        assertEquals(1, refused.deniedActions());
        assertEquals(2, world.breakSelfCalls);
    }
}
