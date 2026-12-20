package dev.fugu.qol.feature.dragon;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Minimal port towards FuguCore for Q-16 (§4.4 (2)).
 *
 * <p>The production adapter (wired by the plugin entry point in a later wave) delegates to the
 * registered {@code ControlPlaneService.status()} and {@code CurrencyService.postSourceRewardAsync}.
 * This port deliberately mirrors only the fields the dragon payout flow needs, so the feature
 * package stays testable without a running core plugin. {@link #failClosed()} is the default used
 * when no core is available: status is never {@code ACTIVE}, therefore {@code UNPAID_CORE_INACTIVE}
 * is recorded and no dispatch is attempted.
 */
public interface DragonCorePort {

    /** The exact {@code ControlContext} instance values bound to one dispatch attempt. */
    record CoreControlContext(String deploymentId, long controlEpoch) {}

    /** JVM instance identity used for the {@code CONFIRMED_UNPAID_VOID} future-commit proof. */
    record JvmIdentity(long pid, long startMs) {}

    /** Mirrors {@code ControlPlaneService.StatusResult}: only {@code OK + ACTIVE + context} may dispatch. */
    record ControlStatus(String errorCode, boolean active, Optional<CoreControlContext> context) {

        public ControlStatus {
            context = context == null ? Optional.empty() : context;
        }

        public static ControlStatus active(CoreControlContext context) {
            return new ControlStatus("OK", true, Optional.ofNullable(context));
        }

        public static ControlStatus inactive(String errorCode) {
            return new ControlStatus(errorCode == null ? "CORE_INACTIVE" : errorCode, false, Optional.empty());
        }

        public boolean dispatchable() {
            return "OK".equals(errorCode) && active && context.isPresent();
        }
    }

    /** Mirrors the {@code CurrencyService.PostingRequest} fields bound by §4.4. */
    record PostingRequest(
            String idempotencyKey,
            UUID playerUuid,
            String sinkAccountId,
            long amountMinor,
            CoreControlContext context,
            String reason,
            String dispatchAttemptId) {}

    /** Mirrors {@code CurrencyService.PostingResult}. */
    record PostingResponse(
            String errorCode, Optional<String> operationId, Optional<String> status, boolean replay) {

        public PostingResponse {
            operationId = operationId == null ? Optional.empty() : operationId;
            status = status == null ? Optional.empty() : status;
        }

        public static PostingResponse committed(String operationId) {
            return new PostingResponse("OK", Optional.ofNullable(operationId), Optional.of("COMMITTED"), false);
        }

        public static PostingResponse error(String errorCode) {
            return new PostingResponse(errorCode, Optional.empty(), Optional.empty(), false);
        }
    }

    ControlStatus status();

    CompletableFuture<PostingResponse> postSourceRewardAsync(PostingRequest request);

    /** Fail-closed default: never ACTIVE, and a (buggy) dispatch attempt completes exceptionally. */
    static DragonCorePort failClosed() {
        return new DragonCorePort() {
            @Override
            public ControlStatus status() {
                return ControlStatus.inactive("CORE_UNAVAILABLE");
            }

            @Override
            public CompletableFuture<PostingResponse> postSourceRewardAsync(PostingRequest request) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("FuguCore DragonCorePort is not available (fail-closed)"));
            }
        };
    }
}
