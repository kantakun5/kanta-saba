package dev.fugu.api.life;

import java.util.Objects;
import dev.fugu.contracts.error.FuguErrorCode;

/**
 * Read-only logical-generation inquiry for the Life store (B-302 patrol D P1-2). The provider
 * ({@code fugu-life}) answers from its durable clock watermark and activity parents without
 * writing anything, so restore/generation reconciliation across Core, Life and Ax can compare
 * the Life side's generation tuple instead of treating an unknown Life generation as matching.
 *
 * <p>Fail-closed: when no provider is registered ({@link #NOOP}), the store is unreadable or the
 * inquiry fails, {@link LookupResult#ok()} is {@code false} and callers must refuse new
 * generation-dependent processing (keeping existing rights), never treat the values as a
 * verified generation. An empty store is a successful inquiry with all-zero values ({@code
 * clockWatermarkMaxDayKey == null}).
 */
public interface LifeStoreGenerationQuery {

    /**
     * Generation snapshot of the Life store. {@code clockWatermarkMaxAcceptedAtMs} /
     * {@code clockWatermarkMaxDayKey} are the persisted clock watermark (the latest accepted
     * business time/day); {@code maxActivitySeq}, {@code maxAcceptedAtMs} and {@code
     * activityParentCount} summarise {@code life_activity_parents}. All numeric values are
     * {@code >= 0} and are {@code 0} whenever {@code ok == false}.
     */
    record LookupResult(
            FuguErrorCode errorCode,
            boolean ok,
            long clockWatermarkMaxAcceptedAtMs,
            String clockWatermarkMaxDayKey,
            long maxActivitySeq,
            long maxAcceptedAtMs,
            long activityParentCount,
            String detail) {

        public LookupResult {
            Objects.requireNonNull(errorCode, "errorCode");
            if (ok) {
                errorCode = FuguErrorCode.OK;
            } else if (errorCode == FuguErrorCode.OK) {
                errorCode = FuguErrorCode.INTERNAL;
            }
            if (clockWatermarkMaxAcceptedAtMs < 0 || maxActivitySeq < 0 || maxAcceptedAtMs < 0
                    || activityParentCount < 0) {
                throw new IllegalArgumentException("generation values must be >= 0");
            }
        }

        /** Successful inquiry carrying the store's current generation tuple. */
        public static LookupResult ok(
                long clockWatermarkMaxAcceptedAtMs,
                String clockWatermarkMaxDayKey,
                long maxActivitySeq,
                long maxAcceptedAtMs,
                long activityParentCount) {
            return new LookupResult(FuguErrorCode.OK, true, clockWatermarkMaxAcceptedAtMs,
                    clockWatermarkMaxDayKey, maxActivitySeq, maxAcceptedAtMs, activityParentCount,
                    null);
        }

        /** Failed inquiry (fail-closed): no generation values are trustworthy. */
        public static LookupResult error(FuguErrorCode code) {
            return error(code, null);
        }

        /** Failed inquiry (fail-closed) with an optional human-readable detail. */
        public static LookupResult error(FuguErrorCode code, String detail) {
            Objects.requireNonNull(code, "code");
            return new LookupResult(code == FuguErrorCode.OK ? FuguErrorCode.INTERNAL : code,
                    false, 0L, null, 0L, 0L, 0L, detail);
        }
    }

    /** No-provider fallback: every inquiry fails closed ({@code ok == false}). */
    LifeStoreGenerationQuery NOOP = () -> LookupResult.error(FuguErrorCode.INTERNAL,
            "unavailable: no LifeStoreGenerationQuery provider registered");

    /**
     * Returns the Life store's current logical generation. Read-only: implementations must never
     * write. {@code ok == false} means the generation could not be verified and must be treated
     * as unknown (fail-closed), not as an empty/zero generation.
     */
    LookupResult query();
}
