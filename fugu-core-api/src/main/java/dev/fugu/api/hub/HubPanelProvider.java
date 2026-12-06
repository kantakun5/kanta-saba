package dev.fugu.api.hub;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Server-side provider SPI for structured inline panels shown in the Companion {@code /menu} UI.
 */
public interface HubPanelProvider {
    Set<String> supportedEntryIds();

    CompletableFuture<HubPanelView> inspect(HubPanelRequest request);

    default CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        return inspect(request);
    }
}
