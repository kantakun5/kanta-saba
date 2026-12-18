package dev.fugu.contracts.blocks;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Fixed allow-list for the optional {@code detail} field of {@code FBS1 studio_error}
 * (B-233b design 5.2 error table). The {@code error} field itself stays strictly an
 * existing {@link CustomBlockErrorCode}; a detail is only valid together with its paired
 * error code(s). Omitting {@code detail} entirely is always allowed.
 */
public enum StudioErrorDetail {
    INVALID_SCRIPT_COMBINATION(Set.of(CustomBlockErrorCode.SCRIPT_INVALID)),
    INCOMPATIBLE_SCRIPT_PHYSICS(Set.of(CustomBlockErrorCode.UNSUPPORTED_PHYSICS)),
    CAPABILITY_REQUIRED(Set.of(CustomBlockErrorCode.WIRE_RESYNC_REQUIRED)),
    SYNC_SUSPENDED_UNRECOVERABLE(Set.of(CustomBlockErrorCode.WIRE_RESYNC_REQUIRED)),
    PAID_CATALOG_HOLD_DISABLED_UNPROVED(Set.of(CustomBlockErrorCode.FORBIDDEN)),
    SELF_PURCHASE_USE_MASS_PRODUCE(Set.of(CustomBlockErrorCode.FORBIDDEN)),
    REQUOTE_REQUIRED(Set.of(
            CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT,
            CustomBlockErrorCode.DRAFT_REVISION_CONFLICT)),
    WORLD_ASSET_UNPROVED(Set.of(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE)),
    OPERATION_CLOSED_FAIL_CLOSED(Set.of(CustomBlockErrorCode.FORBIDDEN));

    private final Set<CustomBlockErrorCode> allowedErrors;

    StudioErrorDetail(Set<CustomBlockErrorCode> allowedErrors) {
        this.allowedErrors = allowedErrors;
    }

    public Set<CustomBlockErrorCode> allowedErrors() {
        return allowedErrors;
    }

    /** True when {@code detail} (or its absence) may accompany {@code error}. */
    public static boolean isAllowedPair(CustomBlockErrorCode error, String detail) {
        if (error == null) {
            return false;
        }
        if (detail == null) {
            return true;
        }
        StudioErrorDetail parsed;
        try {
            parsed = StudioErrorDetail.valueOf(detail);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return parsed.allowedErrors.contains(error);
    }

    public static StudioErrorDetail requireAllowedPair(CustomBlockErrorCode error, String detail) {
        if (error == null) {
            throw new IllegalArgumentException("studio_error error must not be null");
        }
        if (detail == null) {
            return null;
        }
        StudioErrorDetail parsed;
        try {
            parsed = StudioErrorDetail.valueOf(detail);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("studio_error detail is not allow-listed: " + detail);
        }
        if (!parsed.allowedErrors.contains(error)) {
            throw new IllegalArgumentException(
                    "studio_error detail " + detail + " is not allowed with error " + error);
        }
        return parsed;
    }

    /** All allow-listed detail wire names (enum names), for tests and downstream routers. */
    public static List<String> wireNames() {
        return List.of(EnumSet.allOf(StudioErrorDetail.class).stream().map(Enum::name).toArray(String[]::new));
    }
}
