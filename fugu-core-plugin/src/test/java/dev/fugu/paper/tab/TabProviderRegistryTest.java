package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabQuery;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The async placeholder must read a cached, immutable provider list, never Bukkit Services. */
class TabProviderRegistryTest {
    private static final TabDataSource FIRST = source("first");
    private static final TabDataSource SECOND = source("second");

    private static TabDataSource source(String id) {
        return new TabDataSource() {
            @Override
            public String providerId() {
                return id;
            }

            @Override
            public Set<TabFieldKind> supportedKinds() {
                return Set.of();
            }

            @Override
            public TabDataSlice read(TabQuery query) {
                return new TabDataSlice(query, id, List.of(), 0L);
            }
        };
    }

    @Test
    void refreshPublishesAnImmutableCopy() {
        List<TabDataSource> mutable = new ArrayList<>(List.of(FIRST));
        TabProviderRegistry registry = new TabProviderRegistry(() -> mutable);
        registry.refresh();
        mutable.add(SECOND);
        assertEquals(1, registry.size(), "the published list is a snapshot");
        assertEquals("first", registry.current().get(0).providerId());
    }

    @Test
    void failingLoaderKeepsThePreviousList() {
        AtomicInteger calls = new AtomicInteger();
        TabProviderRegistry registry =
                new TabProviderRegistry(
                        () -> {
                            if (calls.incrementAndGet() == 1) {
                                return List.of(FIRST);
                            }
                            throw new IllegalStateException("services unavailable");
                        });
        registry.refresh();
        assertEquals(1, registry.size());
        registry.refresh();
        assertEquals(1, registry.size());
        assertEquals("first", registry.current().get(0).providerId());
    }

    @Test
    void nullEntriesAreDroppedAndNullLoaderIsEmpty() {
        TabProviderRegistry withNulls =
                new TabProviderRegistry(() -> java.util.Arrays.asList(FIRST, null, SECOND));
        withNulls.refresh();
        assertEquals(2, withNulls.size());

        TabProviderRegistry nullLoader = new TabProviderRegistry(() -> null);
        nullLoader.refresh();
        assertTrue(nullLoader.current().isEmpty());
    }
}
