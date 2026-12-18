package dev.fugu.tv.hub;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Companion {@code /menu} panel provider for Fugu TV (design section 6.2).
 * Wave 2A seals public menu exposure: the provider exists (entry id
 * {@code fugu_tv}) but every inspect/act returns the same sealed notice view
 * carrying no TV data and no actions. General sale and menu publication are
 * Wave 2B.
 */
public final class TvHubPanelProvider implements HubPanelProvider {

    public static final String ENTRY_ID = "fugu_tv";

    @Override
    public Set<String> supportedEntryIds() {
        return Set.of(ENTRY_ID);
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        return CompletableFuture.completedFuture(sealedView(request));
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        return CompletableFuture.completedFuture(sealedView(request));
    }

    private static HubPanelView sealedView(HubPanelRequest request) {
        String entryId = request == null || request.entryId() == null || request.entryId().isBlank()
                ? ENTRY_ID : request.entryId();
        return new HubPanelView(
                entryId,
                "Fugu TV",
                "Wave 2A",
                "SEALED",
                HubPanelView.TONE_WARN,
                java.util.List.of(),
                java.util.List.of(new HubPanelView.Section("Fugu TV",
                        java.util.List.of(new HubPanelView.Row("menu-publication", "sealed",
                                "Wave 2A では /menu 公開は封止されています", HubPanelView.TONE_WARN)))),
                java.util.List.of(),
                "Wave 2A では /menu 公開は封止されています",
                HubPanelView.TONE_WARN,
                false,
                null);
    }
}
