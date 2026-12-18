package dev.fugu.api.entitlement;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Core item-payload verification boundary (B-238 design §3.3).
 *
 * <p>Implemented in {@code fugu-core-plugin} ({@code PaperMailboxItemPayloadVerifier}) and
 * registered before the MAINTENANCE early return. {@link #verifyItem} checks the unit item byte
 * bounds, JSON/total-count limits, non-AIR amount-1 stack against the §2.1 canonical table
 * (material, item model, every mandatory PDC key/type/value — board size <em>and</em>
 * {@code fugumarket:board_item_instrument == expectedOptionArg}, dummy {@code dummy_origin_id},
 * {@code fugu:trader_equipment}, current {@code DataVersion}), and the {@code
 * EntitlementItemPayload} parse/{@code toItemStacks} round trip, returning a sealed {@link
 * VerifiedItemPayload} only on a full match.
 */
public interface MailboxItemPayloadVerifier {

    /**
     * Verifies one unit item stack against the expected equipment identity.
     *
     * @return the sealed verified payload; never {@code null}
     * @throws IllegalArgumentException when any bound, identity, type, version, or round-trip check fails
     */
    default VerifiedItemPayload verifyItem(ItemVerifyRequest request) {
        throw new UnsupportedOperationException("verifyItem");
    }

    /**
     * Counts training-dummy {@code originKey}s among the player's still-{@code AVAILABLE} Core mail
     * (design §2.1 source 3). Any single payload that fails to parse or fully decode yields {@code
     * decodeFailed == true} with an empty origin set — callers must fail closed instead of treating
     * the item as a non-dummy.
     */
    default CompletableFuture<AvailableDummyOriginsResult> inspectAvailableDummyOriginsAsync(
            PlayerId playerId, ControlContext controlContext) {
        throw new UnsupportedOperationException("inspectAvailableDummyOriginsAsync");
    }

    /**
     * One unit-item verification request. {@code unitItemBytes} length must be within {@code [1,
     * 24_576]} (enforced by the implementation); the record defensively copies the array.
     */
    record ItemVerifyRequest(
            String expectedEquipmentKey,
            String expectedOptionArg,
            String expectedOriginIdOrEmpty,
            byte[] unitItemBytes) {

        public ItemVerifyRequest {
            if (expectedEquipmentKey == null || expectedEquipmentKey.isBlank()) {
                throw new IllegalArgumentException("expectedEquipmentKey must not be blank");
            }
            expectedOptionArg = Objects.requireNonNull(expectedOptionArg, "expectedOptionArg");
            expectedOriginIdOrEmpty =
                    Objects.requireNonNull(expectedOriginIdOrEmpty, "expectedOriginIdOrEmpty");
            unitItemBytes = Objects.requireNonNull(unitItemBytes, "unitItemBytes").clone();
        }

        public ItemVerifyRequest(String expectedEquipmentKey, String expectedOptionArg, byte[] unitItemBytes) {
            this(expectedEquipmentKey, expectedOptionArg, "", unitItemBytes);
        }

        /** Defensive copy so callers cannot mutate the verified bytes after construction. */
        @Override
        public byte[] unitItemBytes() {
            return unitItemBytes.clone();
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ItemVerifyRequest that)) {
                return false;
            }
            return expectedEquipmentKey.equals(that.expectedEquipmentKey)
                    && expectedOptionArg.equals(that.expectedOptionArg)
                    && expectedOriginIdOrEmpty.equals(that.expectedOriginIdOrEmpty)
                    && Arrays.equals(unitItemBytes, that.unitItemBytes);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(expectedEquipmentKey, expectedOptionArg, expectedOriginIdOrEmpty);
            result = 31 * result + Arrays.hashCode(unitItemBytes);
            return result;
        }

        @Override
        public String toString() {
            return "ItemVerifyRequest[expectedEquipmentKey="
                    + expectedEquipmentKey
                    + ", expectedOptionArg="
                    + expectedOptionArg
                    + ", expectedOriginIdOrEmpty="
                    + expectedOriginIdOrEmpty
                    + ", unitItemBytes="
                    + unitItemBytes.length
                    + " bytes]";
        }
    }

    /**
     * Dummy-origin audit result over AVAILABLE mail. When {@code decodeFailed} is true the origin
     * set is normalized to empty (fail-closed): the caller must not treat any available mail as a
     * known non-dummy.
     */
    record AvailableDummyOriginsResult(
            boolean decodeFailed, Set<String> activeOriginKeys, String failureReasonOrNull) {

        public AvailableDummyOriginsResult {
            activeOriginKeys = activeOriginKeys == null ? Set.of() : Set.copyOf(activeOriginKeys);
            if (decodeFailed) {
                activeOriginKeys = Set.of();
            }
        }

        public static AvailableDummyOriginsResult ok(Set<String> activeOriginKeys) {
            return new AvailableDummyOriginsResult(false, activeOriginKeys, null);
        }

        public static AvailableDummyOriginsResult decodeFailed(String failureReasonOrNull) {
            return new AvailableDummyOriginsResult(true, Set.of(), failureReasonOrNull);
        }
    }
}
