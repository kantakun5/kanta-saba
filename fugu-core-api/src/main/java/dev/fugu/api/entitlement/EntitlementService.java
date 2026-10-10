package dev.fugu.api.entitlement;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.List;
import java.util.Optional;

public interface EntitlementService {
    MailboxResult listMailbox(MailboxRequest request);

    record MailboxRequest(PlayerId playerId, ControlContext controlContext) {}

    record MailboxEntry(
            EntitlementId entitlementId,
            EntitlementStatus status,
            String entitlementType,
            String payloadJson) {}

    record MailboxResult(FuguErrorCode errorCode, List<MailboxEntry> entries) {
        public static MailboxResult ok(List<MailboxEntry> entries) {
            return new MailboxResult(FuguErrorCode.OK, List.copyOf(entries));
        }

        public static MailboxResult error(FuguErrorCode code) {
            return new MailboxResult(code, List.of());
        }
    }

    record EntitlementView(
            EntitlementId entitlementId,
            EntitlementStatus status,
            Optional<String> entitlementType,
            Optional<String> payloadJson) {}
}
