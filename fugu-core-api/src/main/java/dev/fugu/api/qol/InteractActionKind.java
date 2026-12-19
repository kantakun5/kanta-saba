package dev.fugu.api.qol;

/** Kind of a player interact action tracked by {@link InteractInputClaimService}. */
public enum InteractActionKind {
    RIGHT_CLICK_AIR,
    RIGHT_CLICK_BLOCK,
    LEFT_CLICK_AIR,
    LEFT_CLICK_BLOCK,
    PHYSICAL,
    INTERACT_ENTITY
}
