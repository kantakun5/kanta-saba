package dev.fugu.contracts.blocks;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Shared immutable DTO records for the blockgen Worker HTTP API (loopback-only internal API;
 * never carried on the Minecraft wire, where Base64/binary payloads are forbidden).
 */
public final class BlockGenDtos {
    private BlockGenDtos() {}

    /** Max prompt length accepted by the Worker DTOs (the Minecraft wire caps at 240 chars). */
    public static final int MAX_WORKER_PROMPT_CHARS = 1000;
    /** Base64 of a max-size PNG (65,536 B) plus headroom. */
    public static final int MAX_BASE_PNG_BASE64_CHARS = 90_000;

    /**
     * Opaque per-player slot key format: {@code [a-z0-9_-]{8,64}}. It is NOT a personal
     * identifier or player name; the Worker uses it only for the
     * {@code WORKER_MAX_IN_FLIGHT_PER_PLAYER=1} limit and must never forward it downstream
     * to the AI bridge.
     */
    public static boolean isValidPlayerKey(String value) {
        if (value == null || value.length() < 8 || value.length() > 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static void requirePlayerKey(String value) {
        if (!isValidPlayerKey(value)) {
            throw new IllegalArgumentException("playerKey must match [a-z0-9_-]{8,64}");
        }
    }

    /**
     * Normalises an item catalog: {@code null} becomes empty, at most
     * {@link CustomBlockContract#MAX_MODEL_CATALOG_ITEMS} entries, no null elements and no
     * duplicate ids. Error messages never echo catalog contents.
     */
    private static List<ModelItemHint> validateItemCatalog(List<ModelItemHint> itemCatalog) {
        if (itemCatalog == null) {
            return List.of();
        }
        if (itemCatalog.size() > CustomBlockContract.MAX_MODEL_CATALOG_ITEMS) {
            throw new IllegalArgumentException(
                    "itemCatalog must contain at most " + CustomBlockContract.MAX_MODEL_CATALOG_ITEMS
                            + " entries");
        }
        Set<String> ids = new HashSet<>();
        for (ModelItemHint hint : itemCatalog) {
            if (hint == null) {
                throw new IllegalArgumentException("itemCatalog element must not be null");
            }
            if (!ids.add(hint.id())) {
                throw new IllegalArgumentException("itemCatalog has a duplicate id");
            }
        }
        return List.copyOf(itemCatalog);
    }

    public enum BlockGenStatus {
        QUEUED,
        RUNNING,
        SUCCEEDED,
        FAILED,
        CANCELLED,
        TIMEOUT,
        REJECTED
    }

    /**
     * POST /v1/blockgen/generate.
     *
     * @param playerKey opaque slot key ({@code [a-z0-9_-]{8,64}}) used only for the Worker's
     *                  in-flight-per-player limit; never forwarded to the AI downstream
     * @param effort optional effort profile; {@code null} means the Worker's CLI default applies
     * @param itemCatalog optional server-limited item hints (B-268); {@code null} means empty
     */
    public record GenerateRequest(
            String requestId,
            String draftId,
            String playerKey,
            long draftRev,
            String prompt,
            BlockResolution resolution,
            BlockPhysicsSpec physics,
            long deadlineEpochMs,
            BlockGenEffort effort,
            List<ModelItemHint> itemCatalog) {
        /** Pre-B-268 9-arg constructor (with effort): itemCatalog is empty. */
        public GenerateRequest(
                String requestId,
                String draftId,
                String playerKey,
                long draftRev,
                String prompt,
                BlockResolution resolution,
                BlockPhysicsSpec physics,
                long deadlineEpochMs,
                BlockGenEffort effort) {
            this(requestId, draftId, playerKey, draftRev, prompt, resolution, physics,
                    deadlineEpochMs, effort, List.of());
        }

        /** Legacy 8-arg constructor: effort is {@code null} and itemCatalog is empty. */
        public GenerateRequest(
                String requestId,
                String draftId,
                String playerKey,
                long draftRev,
                String prompt,
                BlockResolution resolution,
                BlockPhysicsSpec physics,
                long deadlineEpochMs) {
            this(requestId, draftId, playerKey, draftRev, prompt, resolution, physics,
                    deadlineEpochMs, null, List.of());
        }

        public GenerateRequest {
            requireId(requestId, "requestId");
            requirePlayerKey(playerKey);
            if (draftId != null) {
                requireId(draftId, "draftId");
            }
            if (draftRev < 0) {
                throw new IllegalArgumentException("draftRev must be >= 0");
            }
            requirePrompt(prompt);
            Objects.requireNonNull(resolution, "resolution");
            Objects.requireNonNull(physics, "physics");
            if (deadlineEpochMs <= 0) {
                throw new IllegalArgumentException("deadlineEpochMs must be > 0");
            }
            itemCatalog = validateItemCatalog(itemCatalog);
        }
    }

    /**
     * POST /v1/blockgen/edit. baseModelJson is Worker-internal only (never on MC wire);
     * its SHA-256 (UTF-8) must match {@code baseModelSha256} (checked by the Worker).
     *
     * @param playerKey opaque slot key ({@code [a-z0-9_-]{8,64}}) used only for the Worker's
     *                  in-flight-per-player limit; never forwarded to the AI downstream
     * @param effort optional effort profile; {@code null} means the Worker's CLI default applies
     * @param itemCatalog optional server-limited item hints (B-268); {@code null} means empty
     */
    public record EditRequest(
            String requestId,
            String draftId,
            String playerKey,
            long draftRev,
            String baseModelSha256,
            String baseModelJson,
            String prompt,
            BlockResolution resolution,
            long deadlineEpochMs,
            BlockGenEffort effort,
            List<ModelItemHint> itemCatalog) {
        /** Pre-B-268 10-arg constructor (with effort): itemCatalog is empty. */
        public EditRequest(
                String requestId,
                String draftId,
                String playerKey,
                long draftRev,
                String baseModelSha256,
                String baseModelJson,
                String prompt,
                BlockResolution resolution,
                long deadlineEpochMs,
                BlockGenEffort effort) {
            this(requestId, draftId, playerKey, draftRev, baseModelSha256, baseModelJson,
                    prompt, resolution, deadlineEpochMs, effort, List.of());
        }

        /** Legacy 9-arg constructor: effort is {@code null} and itemCatalog is empty. */
        public EditRequest(
                String requestId,
                String draftId,
                String playerKey,
                long draftRev,
                String baseModelSha256,
                String baseModelJson,
                String prompt,
                BlockResolution resolution,
                long deadlineEpochMs) {
            this(requestId, draftId, playerKey, draftRev, baseModelSha256, baseModelJson,
                    prompt, resolution, deadlineEpochMs, null, List.of());
        }

        public EditRequest {
            requireId(requestId, "requestId");
            requireId(draftId, "draftId");
            requirePlayerKey(playerKey);
            if (draftRev < 0) {
                throw new IllegalArgumentException("draftRev must be >= 0");
            }
            if (!CustomBlockContract.isValidSha256(baseModelSha256)) {
                throw new IllegalArgumentException("baseModelSha256 must be 64 lowercase hex chars");
            }
            if (baseModelJson == null || baseModelJson.isBlank()) {
                throw new IllegalArgumentException("baseModelJson must be non-blank");
            }
            if (baseModelJson.length() > CustomBlockContract.MAX_MODEL_JSON_CHARS) {
                throw new IllegalArgumentException("baseModelJson length out of bounds");
            }
            requirePrompt(prompt);
            Objects.requireNonNull(resolution, "resolution");
            if (deadlineEpochMs <= 0) {
                throw new IllegalArgumentException("deadlineEpochMs must be > 0");
            }
            itemCatalog = validateItemCatalog(itemCatalog);
        }
    }

    /** POST /v1/blockgen/cancel */
    public record CancelRequest(String requestId, String reason) {
        public CancelRequest {
            requireId(requestId, "requestId");
            if (reason != null && reason.length() > 120) {
                throw new IllegalArgumentException("reason must be <=120 chars");
            }
        }
    }

    /**
     * POST /v1/blockgen/validate-script. Deliberately does NOT call {@code script.validate()}:
     * invalid scripts must be passable to this endpoint so the Worker can answer with
     * {@link ScriptValidationResult#invalid(String, String)}. Only non-nullness is enforced here;
     * validity is the endpoint's job (callers may still invoke {@code script.validate()}).
     */
    public record ValidateScriptRequest(String requestId, BlockScriptAst script) {
        public ValidateScriptRequest {
            requireId(requestId, "requestId");
            Objects.requireNonNull(script, "script");
        }
    }

    /** Result of POST /v1/blockgen/validate-script. */
    public record ScriptValidationResult(
            String requestId,
            boolean valid,
            List<String> errors,
            int estimatedSteps,
            int maxChainDepth) {
        public ScriptValidationResult {
            requireId(requestId, "requestId");
            errors = errors == null ? List.of() : List.copyOf(errors);
            if (valid && !errors.isEmpty()) {
                throw new IllegalArgumentException("valid result must not carry errors");
            }
            if (!valid && errors.isEmpty()) {
                throw new IllegalArgumentException("invalid result must carry at least one error");
            }
            if (estimatedSteps < 0 || maxChainDepth < 0) {
                throw new IllegalArgumentException("cost figures must be >= 0");
            }
        }

        public static ScriptValidationResult ok(String requestId, BlockScriptAst script) {
            return new ScriptValidationResult(requestId, true, List.of(), script.estimatedSteps(), script.maxChainDepth());
        }

        public static ScriptValidationResult invalid(String requestId, String error) {
            return new ScriptValidationResult(requestId, false, List.of(error == null ? "invalid" : error), 0, 0);
        }
    }

    /** Worker generation/edit result. pngBase64 is Worker-internal only (never on MC wire). */
    public record BlockGenResult(
            String requestId,
            BlockGenStatus status,
            String previewSha256,
            BlockResolution resolution,
            CustomModelAst modelAst,
            String pngBase64,
            CustomBlockErrorCode errorCode,
            String errorMessage) {
        public BlockGenResult {
            requireId(requestId, "requestId");
            Objects.requireNonNull(status, "status");
            if (status == BlockGenStatus.SUCCEEDED) {
                if (!CustomBlockContract.isValidSha256(previewSha256)) {
                    throw new IllegalArgumentException("SUCCEEDED requires a valid previewSha256");
                }
                if (resolution == null) {
                    throw new IllegalArgumentException("SUCCEEDED requires a resolution");
                }
                if (modelAst == null) {
                    throw new IllegalArgumentException("SUCCEEDED requires a modelAst");
                }
                if (errorCode != null) {
                    throw new IllegalArgumentException("SUCCEEDED must not carry an errorCode");
                }
            }
            if (previewSha256 != null && !CustomBlockContract.isValidSha256(previewSha256)) {
                throw new IllegalArgumentException("previewSha256 must be 64 lowercase hex chars");
            }
            if (pngBase64 != null && pngBase64.length() > MAX_BASE_PNG_BASE64_CHARS) {
                throw new IllegalArgumentException("pngBase64 exceeds the PNG size budget");
            }
            if (errorMessage != null && errorMessage.length() > 240) {
                throw new IllegalArgumentException("errorMessage must be <=240 chars");
            }
        }

        public static BlockGenResult succeeded(
                String requestId, String previewSha256, BlockResolution resolution,
                CustomModelAst modelAst, String pngBase64) {
            return new BlockGenResult(requestId, BlockGenStatus.SUCCEEDED, previewSha256, resolution,
                    modelAst, pngBase64, null, null);
        }

        public static BlockGenResult failed(
                String requestId, CustomBlockErrorCode errorCode, String errorMessage) {
            Objects.requireNonNull(errorCode, "errorCode");
            return new BlockGenResult(requestId, BlockGenStatus.FAILED, null, null, null, null,
                    errorCode, errorMessage);
        }

        public boolean isSuccess() {
            return status == BlockGenStatus.SUCCEEDED;
        }
    }

    private static void requireId(String value, String name) {
        if (value == null || value.isBlank() || value.length() > 64) {
            throw new IllegalArgumentException(name + " must be non-blank and <=64 chars");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c == 0x7F) {
                throw new IllegalArgumentException(name + " must not contain whitespace/control chars");
            }
        }
    }

    private static void requirePrompt(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("prompt must be non-blank");
        }
        if (prompt.codePointCount(0, prompt.length()) > MAX_WORKER_PROMPT_CHARS) {
            throw new IllegalArgumentException("prompt exceeds " + MAX_WORKER_PROMPT_CHARS + " chars");
        }
    }
}
