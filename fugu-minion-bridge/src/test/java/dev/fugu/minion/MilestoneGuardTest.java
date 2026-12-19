package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.entitlement.EntitlementClaimGuard;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MilestoneGuardTest {

    private static final UUID OWNER = UUID.fromString("44444444-4444-4444-4444-444444444444");

    static final class FakePorts implements MilestoneClaimGuard.Ports {
        boolean enabled = true;
        boolean online = true;
        boolean permission = true;
        boolean companion = true;
        MilestoneService.PdcInfo pdc =
                new MilestoneService.PdcInfo("miner", 1, 0L, 0L);
        boolean throwOnInspect;

        @Override
        public boolean featureEnabled() {
            return enabled;
        }

        @Override
        public boolean playerOnline(UUID owner) {
            return online;
        }

        @Override
        public boolean hasSellPermission(UUID owner) {
            return permission;
        }

        @Override
        public boolean companionVerified(UUID owner) {
            return companion;
        }

        @Override
        public Optional<MilestoneService.PdcInfo> inspectItem(String itemB64) {
            if (throwOnInspect) {
                throw new IllegalStateException("boom");
            }
            return Optional.ofNullable(pdc);
        }
    }

    private static EntitlementClaimGuard.GuardRequest request(String payload) {
        return new EntitlementClaimGuard.GuardRequest(
                new EntitlementId("ent-1"),
                "minion_reward",
                payload,
                new PlayerId(OWNER.toString()),
                new ClaimAttemptId("claim-1"),
                "op-1",
                EntitlementClaimGuard.GuardStage.PRE_GRANT);
    }

    private static String payload(String typeId, byte[] itemBytes) {
        return MilestoneSupport.buildPayload(
                typeId, Base64.getEncoder().encodeToString(itemBytes), Hashes.sha256Hex(itemBytes));
    }

    @Test
    void allowWhenEverythingMatches() {
        FakePorts ports = new FakePorts();
        MilestoneClaimGuard guard = new MilestoneClaimGuard(ports);
        byte[] item = "item".getBytes(StandardCharsets.UTF_8);
        assertTrue(guard.check(request(payload("miner", item))).allowed());
        var entry = new EntitlementClaimGuard.GuardRequest(
                new EntitlementId("ent-1"),
                "minion_reward",
                payload("miner", item),
                new PlayerId(OWNER.toString()),
                null,
                "op-1",
                EntitlementClaimGuard.GuardStage.PRE_RESERVE);
        assertTrue(guard.check(entry).allowed());
    }

    @Test
    void denyConditions() {
        byte[] item = "item".getBytes(StandardCharsets.UTF_8);
        String good = payload("miner", item);

        FakePorts offline = new FakePorts();
        offline.online = false;
        assertFalse(new MilestoneClaimGuard(offline).check(request(good)).allowed());

        FakePorts noPerm = new FakePorts();
        noPerm.permission = false;
        assertFalse(new MilestoneClaimGuard(noPerm).check(request(good)).allowed());

        FakePorts noCompanion = new FakePorts();
        noCompanion.companion = false;
        assertFalse(new MilestoneClaimGuard(noCompanion).check(request(good)).allowed());

        FakePorts disabled = new FakePorts();
        disabled.enabled = false;
        assertFalse(new MilestoneClaimGuard(disabled).check(request(good)).allowed());

        // Another allowed type's item against a miner payload: still denied.
        FakePorts otherType = new FakePorts();
        otherType.pdc = new MilestoneService.PdcInfo("farmer", 1, 0L, 0L);
        assertFalse(new MilestoneClaimGuard(otherType).check(request(good)).allowed());

        // Wrong level.
        FakePorts wrongLevel = new FakePorts();
        wrongLevel.pdc = new MilestoneService.PdcInfo("miner", 2, 0L, 0L);
        assertFalse(new MilestoneClaimGuard(wrongLevel).check(request(good)).allowed());

        // Tampered item bytes: sha mismatch.
        MilestoneClaimGuard guard = new MilestoneClaimGuard(new FakePorts());
        String tampered = payload("miner", "other".getBytes(StandardCharsets.UTF_8)).replace(
                Hashes.sha256Hex(item), Hashes.sha256Hex(item));
        // Build tampered manually: correct sha for "item" but b64 of "other".
        String manual =
                MilestoneSupport.buildPayload(
                        "miner",
                        Base64.getEncoder().encodeToString("other".getBytes(StandardCharsets.UTF_8)),
                        Hashes.sha256Hex(item));
        assertFalse(guard.check(request(manual)).allowed());
        assertFalse(guard.check(request(tampered.replace("miner", "seller"))).allowed(), "seller payload");

        // Inspector throws: fail-closed deny.
        FakePorts throwing = new FakePorts();
        throwing.throwOnInspect = true;
        assertFalse(new MilestoneClaimGuard(throwing).check(request(good)).allowed());
    }
}
