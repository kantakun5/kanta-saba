package dev.fugu.api.tab;

/**
 * Public state of one TAB field after server-side masking.
 *
 * <p>{@link #HIDDEN} is the only state a viewer may never see a value for. It is different from
 * {@link #NONE} (the provider knows there is no value, for example Jobs not joined) and from
 * {@link #UNKNOWN} (the provider has not produced a value yet).
 */
public enum TabState {
    /** A value is present. Only this state may carry text or a number. */
    VISIBLE,
    /** The viewer is not allowed to see this field. Must not carry a value. */
    HIDDEN,
    /** The provider exists but has no value yet, or the value is stale. */
    UNKNOWN,
    /** The provider is missing, stopped, or failed. Not the same as UNKNOWN. */
    UNAVAILABLE,
    /** This server does not provide the field at all. */
    UNSUPPORTED,
    /** The provider knows there is no value (Jobs not joined, no combat class). */
    NONE
}
