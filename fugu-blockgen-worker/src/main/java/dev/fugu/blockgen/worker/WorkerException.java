package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.CustomBlockErrorCode;

/** Fail-closed worker error carrying only a stable error code (never secret/prompt detail). */
public final class WorkerException extends RuntimeException {
    private final CustomBlockErrorCode code;

    public WorkerException(CustomBlockErrorCode code) {
        super(messageFor(code));
        this.code = code;
    }

    public WorkerException(CustomBlockErrorCode code, Throwable cause) {
        super(messageFor(code), cause);
        this.code = code;
    }

    public CustomBlockErrorCode code() {
        return code;
    }

    static String messageFor(CustomBlockErrorCode code) {
        return switch (code) {
            case PNG_SIZE_LIMIT_EXCEEDED -> "png size limit exceeded";
            case PNG_DIMENSION_INVALID -> "png dimension invalid";
            case PNG_CORRUPT -> "png corrupt";
            case PNG_HASH_MISMATCH -> "png hash mismatch";
            case MODEL_AST_INVALID -> "model ast invalid";
            case MODEL_HASH_MISMATCH -> "model hash mismatch";
            case SCRIPT_INVALID -> "script invalid";
            case BODY_TOO_LARGE -> "request body too large";
            case TIMEOUT -> "timeout";
            case WORKER_BUSY -> "worker busy";
            case PLAYER_IN_FLIGHT -> "player in flight";
            case WORKER_UNAVAILABLE -> "worker unavailable";
            case IDEMPOTENCY_CONFLICT -> "idempotency conflict";
            default -> "invalid request";
        };
    }
}
