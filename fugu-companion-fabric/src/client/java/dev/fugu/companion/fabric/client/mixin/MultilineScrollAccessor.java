package dev.fugu.companion.fabric.client.mixin;

/**
 * Duck interface for the B-296 voice-screen entry snapshot: exposes the
 * multiline vertical scroll line that {@link EditBoxMixin} owns as
 * {@code fugu$multilineScrollLine}. Implemented by {@link EditBoxMixin}
 * (duck-interface pattern, same as {@code TabRowSnapshotSource}), so no new
 * entry in {@code mixins.json} is needed; callers cast the chat
 * {@code EditBox} to this interface.
 */
public interface MultilineScrollAccessor {
    int fugu$getMultilineScrollLine();

    void fugu$setMultilineScrollLine(int line);
}
