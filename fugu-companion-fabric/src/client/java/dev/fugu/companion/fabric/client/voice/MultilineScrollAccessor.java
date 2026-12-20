package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.fabric.client.mixin.EditBoxMixin;

/**
 * Duck interface for the B-296 voice-screen entry snapshot: exposes the
 * multiline vertical scroll line that {@link EditBoxMixin} owns as
 * {@code fugu$multilineScrollLine}. Implemented by {@link EditBoxMixin}
 * (duck-interface pattern, same as {@code TabRowSnapshotSource}), so no new
 * entry in {@code mixins.json} is needed; callers cast the chat
 * {@code EditBox} to this interface.
 *
 * <p>Kept outside the {@code mixin} package on purpose: an unregistered class
 * in a defined mixin package cannot be referenced directly (Mixin
 * transformation failure), so this plain interface lives in the voice
 * package and is not listed in {@code mixins.json}.</p>
 */
public interface MultilineScrollAccessor {
    int fugu$getMultilineScrollLine();

    void fugu$setMultilineScrollLine(int line);
}
