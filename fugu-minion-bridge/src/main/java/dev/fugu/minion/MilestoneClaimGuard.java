package dev.fugu.minion;

import dev.fugu.api.entitlement.EntitlementClaimGuard;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Pre-delivery guard for {@code minion_reward} entitlements (B-302 R5-B1/R7-B): both
 * {@code PRE_RESERVE} and {@code PRE_GRANT} require the owner online, {@code fugu.minion.sell},
 * a current compatible Companion session, and the real item's PDC ({@code MINION_TYPE} /
 * {@code LEVEL=1} / {@code STATISTICS=0} / {@code CHARGE=0}) fully matching the stored payload's
 * {@code minion_type} + {@code item_sha256}. Another allowed type is still a denial (rights kept).
 * Any exception or unknown state denies. General mail never reaches this guard.
 */
final class MilestoneClaimGuard implements EntitlementClaimGuard {

    interface Ports {
        boolean featureEnabled();

        boolean playerOnline(UUID owner);

        boolean hasSellPermission(UUID owner);

        boolean companionVerified(UUID owner);

        Optional<MilestoneService.PdcInfo> inspectItem(String itemB64);
    }

    private final Ports ports;

    MilestoneClaimGuard(Ports ports) {
        this.ports = ports;
    }

    static Function<String, Optional<MilestoneService.PdcInfo>> itemInspector(Function<byte[], Optional<MilestoneService.PdcInfo>> byBytes) {
        return itemB64 -> {
            try {
                byte[] bytes = Base64.getDecoder().decode(itemB64);
                return byBytes.apply(bytes);
            } catch (Throwable ex) {
                return Optional.empty();
            }
        };
    }

    @Override
    public GuardDecision check(GuardRequest request) {
        try {
            if (request == null || !EntitlementClaimGuard.isMinionRewardType(request.entitlementType())) {
                return GuardDecision.deny("not a minion_reward entitlement");
            }
            if (!ports.featureEnabled()) {
                return GuardDecision.deny("milestone rewards are disabled");
            }
            UUID owner = UUID.fromString(request.ownerPlayerId().value());
            if (!ports.playerOnline(owner)) {
                return GuardDecision.deny("owner offline");
            }
            if (!ports.hasSellPermission(owner)) {
                return GuardDecision.deny("missing fugu.minion.sell");
            }
            if (!ports.companionVerified(owner)) {
                return GuardDecision.deny("no current companion session");
            }
            String payload = request.payloadJson();
            if (!MilestoneSupport.PAYLOAD_ID.equals(MilestoneSupport.payloadField(payload, "id"))) {
                return GuardDecision.deny("payload id mismatch");
            }
            Long count = JsonMini.extractLong(payload, "count");
            if (count == null || count.longValue() != 1L) {
                return GuardDecision.deny("payload count mismatch");
            }
            String type = MilestoneSupport.payloadField(payload, "minion_type");
            String sha = MilestoneSupport.payloadField(payload, "item_sha256");
            String b64 = MilestoneSupport.payloadField(payload, "item_b64");
            if (!MilestoneSupport.isAllowedId(type) || sha == null || !sha.matches("[0-9a-f]{64}") || b64 == null || b64.isBlank()) {
                return GuardDecision.deny("payload fields invalid");
            }
            byte[] bytes;
            try {
                bytes = Base64.getDecoder().decode(b64);
            } catch (RuntimeException ex) {
                return GuardDecision.deny("item_b64 invalid");
            }
            if (!Hashes.sha256Hex(bytes).equals(sha)) {
                return GuardDecision.deny("item_sha256 mismatch");
            }
            Optional<MilestoneService.PdcInfo> inspected = ports.inspectItem(b64);
            if (inspected.isEmpty()) {
                return GuardDecision.deny("item payload unverifiable");
            }
            MilestoneService.PdcInfo pdc = inspected.get();
            if (!type.equals(pdc.type())
                    || !Integer.valueOf(1).equals(pdc.level())
                    || !Long.valueOf(0L).equals(pdc.statistics())
                    || !Long.valueOf(0L).equals(pdc.charge())) {
                return GuardDecision.deny("item PDC mismatch");
            }
            return GuardDecision.allow();
        } catch (Throwable ex) {
            return GuardDecision.deny("guard check failed");
        }
    }
}
