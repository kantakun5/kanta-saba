package dev.fugu.companion.fabric.client.tab;

import dev.fugu.companion.client.tab.TabRowRect;
import java.util.List;

/**
 * Narrow bridge from the {@code PlayerTabOverlay} mixin to the screen. The mixin implements this and
 * the screen casts the overlay instance to it, so no global mutable state is needed.
 */
public interface TabRowSnapshotSource {
    /** Rows of the most recent {@code extractRenderState} call, in draw order. */
    List<TabRowRect> rows();
}
