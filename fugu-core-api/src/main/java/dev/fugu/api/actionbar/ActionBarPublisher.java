package dev.fugu.api.actionbar;

import net.kyori.adventure.text.Component;

/**
 * Sends one non-blank action-bar text to the player behind a {@link SessionRef} (B-272).
 *
 * <p>Contract: this is never invoked with {@code null} or definitely-blank text. Implementations
 * must return {@link ActionBarPublishResult#NOT_SENT} when the text was not sent, {@link
 * ActionBarPublishResult#UNKNOWN} when the send outcome is uncertain, and must not throw for
 * expected failures. {@link ActionBarArbiter} additionally treats a thrown {@link
 * RuntimeException} or a {@code null} result as {@link ActionBarPublishResult#UNKNOWN} so a
 * broken publisher fails closed instead of corrupting lease state.
 */
@FunctionalInterface
public interface ActionBarPublisher {
    ActionBarPublishResult publish(SessionRef session, Component text);
}
