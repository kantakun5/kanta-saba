package dev.fugu.companion.fabric.hub;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Pure-Java UI and session state for the Companion {@code /menu} screen.
 * Handles search (AND tokens, case-insensitive, katakana-to-hiragana), home curation,
 * pin toggling, live dashboard updates, and disconnect resets.
 */
public final class HubMenuState {
    public static final String HOME_TAB = "home";
    public static final String MAILBOX_CLAIM_ID = "fugu_claim";
    public static final List<String> HOME_RECOMMENDED =
            List.of("shop", "loginreward", "daily", "bag", "gacha", "hunt", "raid_start", "jukebox_ui");

    private boolean serverSupported;
    private HubMenuModel.MenuSnapshot snapshot;
    private String activeTab = HOME_TAB;
    private String selectedEntryId;
    private String searchQuery = "";
    private final List<String> pinnedIds = new ArrayList<>();
    private boolean pinsCustomized;
    private HubMenuModel.PanelView activePanelView;
    private String loadingEntryId;
    private boolean narrowInspectorOpen;

    public boolean isServerSupported() {
        return serverSupported;
    }

    public void markServerSupported() {
        this.serverSupported = true;
    }

    public HubMenuModel.MenuSnapshot snapshot() {
        return snapshot;
    }

    public String activeTab() {
        return activeTab;
    }

    public String selectedEntryId() {
        return selectedEntryId;
    }

    public String searchQuery() {
        return searchQuery;
    }

    public boolean isPinsCustomized() {
        return pinsCustomized;
    }

    public List<String> pinnedIds() {
        return List.copyOf(pinnedIds);
    }

    public void loadPinConfig(HubPinStore.PinConfig config) {
        pinnedIds.clear();
        if (config == null) {
            pinsCustomized = false;
            return;
        }
        pinnedIds.addAll(config.pinnedIds());
        pinsCustomized = config.customized();
    }

    public HubMenuModel.PanelView activePanelView() {
        return activePanelView;
    }

    public String loadingEntryId() {
        return loadingEntryId;
    }

    public boolean isLoadingPanel(String entryId) {
        return entryId != null && entryId.equals(loadingEntryId);
    }

    public boolean isNarrowInspectorOpen() {
        return narrowInspectorOpen;
    }

    public void setNarrowInspectorOpen(boolean open) {
        this.narrowInspectorOpen = open;
    }

    public void markPanelLoading(String entryId) {
        if (entryId == null || entryId.isBlank()) {
            this.loadingEntryId = null;
            this.activePanelView = null;
            return;
        }
        this.loadingEntryId = entryId;
        if (this.activePanelView != null && !this.activePanelView.entryId().equals(entryId)) {
            this.activePanelView = null;
        }
    }

    public boolean applyPanelView(HubMenuModel.PanelView view) {
        if (view == null || !view.entryId().equals(selectedEntryId)) {
            return false;
        }
        this.activePanelView = view;
        this.loadingEntryId = null;
        return true;
    }

    public void applyOpenMenu(HubMenuModel.MenuSnapshot nextSnapshot) {
        this.serverSupported = true;
        resetPanelState();
        if (nextSnapshot == null) {
            return;
        }
        this.snapshot = nextSnapshot;
        String initial = nextSnapshot.initialTab();
        this.activeTab = isValidTab(initial, nextSnapshot) ? initial : HOME_TAB;
        this.searchQuery = "";
        realignSelectionToVisible();
    }

    public void applyStateUpdate(HubMenuModel.Dashboard dashboard) {
        this.serverSupported = true;
        if (dashboard != null && this.snapshot != null) {
            this.snapshot = this.snapshot.withDashboard(dashboard);
        }
    }

    public void resetOnDisconnect() {
        this.serverSupported = false;
        this.snapshot = null;
        this.activeTab = HOME_TAB;
        this.selectedEntryId = null;
        this.searchQuery = "";
        resetPanelState();
    }

    public void setActiveTab(String tabId) {
        if (snapshot == null) {
            this.activeTab = HOME_TAB;
            this.selectedEntryId = null;
            resetPanelState();
            return;
        }
        this.activeTab = isValidTab(tabId, snapshot) ? tabId : HOME_TAB;
        this.narrowInspectorOpen = false;
        realignSelectionToVisible();
    }

    public void setSelectedEntryId(String entryId) {
        this.selectedEntryId = entryId;
        clearMismatchedPanelState();
    }

    /**
     * Selects {@code entryId} directly, switching to its category tab only if it is not already
     * visible in the current tab (for example, when unpinned from Home).
     */
    public boolean focusEntry(String entryId) {
        if (snapshot == null || entryId == null || entryId.isBlank()) {
            return false;
        }
        Optional<HubMenuModel.Entry> found = findEntry(entryId);
        if (found.isEmpty()) {
            return false;
        }
        boolean visibleOnCurrent = false;
        for (HubMenuModel.Entry entry : tabEntries()) {
            if (entry.id().equals(entryId)) {
                visibleOnCurrent = true;
                break;
            }
        }
        String targetTab = this.activeTab;
        if (!visibleOnCurrent) {
            String cat = found.get().category();
            if (!isValidTab(cat, snapshot)) {
                return false;
            }
            targetTab = cat;
        }
        this.searchQuery = "";
        this.activeTab = targetTab;
        this.selectedEntryId = entryId;
        clearMismatchedPanelState();
        return true;
    }

    public void setSearchQuery(String query) {
        this.searchQuery = query == null ? "" : query;
        this.narrowInspectorOpen = false;
        realignSelectionToVisible();
    }

    public boolean isSearching() {
        return !tokenizeQuery(searchQuery).isEmpty();
    }

    public Optional<HubMenuModel.Category> activeCategory() {
        if (snapshot == null || HOME_TAB.equals(activeTab)) {
            return Optional.empty();
        }
        for (HubMenuModel.Category cat : snapshot.categories()) {
            if (cat.id().equals(activeTab)) {
                return Optional.of(cat);
            }
        }
        return Optional.empty();
    }

    public String activeBackgroundKey() {
        return activeCategory()
                .map(HubMenuModel.Category::background)
                .filter(bg -> !bg.isBlank())
                .orElse("adventure");
    }

    public Optional<HubMenuModel.Entry> findEntry(String entryId) {
        if (snapshot == null || entryId == null || entryId.isBlank()) {
            return Optional.empty();
        }
        for (HubMenuModel.Entry entry : snapshot.entries()) {
            if (entry.id().equals(entryId)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    public Optional<HubMenuModel.Entry> selectedEntry() {
        if (snapshot == null || selectedEntryId == null || selectedEntryId.isBlank()) {
            return Optional.empty();
        }
        for (HubMenuModel.Entry entry : visibleEntries()) {
            if (entry.id().equals(selectedEntryId)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    private void realignSelectionToVisible() {
        List<HubMenuModel.Entry> visible = visibleEntries();
        if (visible.isEmpty()) {
            this.selectedEntryId = null;
            clearMismatchedPanelState();
            return;
        }
        if (this.selectedEntryId != null) {
            for (HubMenuModel.Entry entry : visible) {
                if (entry.id().equals(this.selectedEntryId)) {
                    clearMismatchedPanelState();
                    return;
                }
            }
        }
        this.selectedEntryId = visible.get(0).id();
        clearMismatchedPanelState();
    }

    private void clearMismatchedPanelState() {
        if (this.activePanelView != null && !this.activePanelView.entryId().equals(this.selectedEntryId)) {
            this.activePanelView = null;
        }
        if (this.loadingEntryId != null && !this.loadingEntryId.equals(this.selectedEntryId)) {
            this.loadingEntryId = null;
        }
    }

    private void resetPanelState() {
        this.activePanelView = null;
        this.loadingEntryId = null;
        this.narrowInspectorOpen = false;
    }

    public boolean hasPendingMailbox() {
        return snapshot != null && snapshot.dashboard().mailboxPending() > 0;
    }

    public boolean isPromotedMailboxEntry(HubMenuModel.Entry entry) {
        return hasPendingMailbox() && entry != null && MAILBOX_CLAIM_ID.equals(entry.id());
    }

    public List<String> effectivePinnedIds() {
        if (pinsCustomized) {
            if (snapshot == null) {
                return List.copyOf(pinnedIds);
            }
            Set<String> existing = new LinkedHashSet<>();
            for (HubMenuModel.Entry entry : snapshot.entries()) {
                existing.add(entry.id());
            }
            List<String> out = new ArrayList<>();
            for (String id : pinnedIds) {
                if (existing.contains(id)) {
                    out.add(id);
                }
            }
            return List.copyOf(out);
        }
        if (snapshot == null) {
            return List.of();
        }
        List<String> defaults = new ArrayList<>();
        for (HubMenuModel.Entry entry : snapshot.entries()) {
            if (entry.defaultPinned()) {
                defaults.add(entry.id());
            }
        }
        return List.copyOf(defaults);
    }

    public boolean isPinned(String entryId) {
        if (entryId == null || entryId.isBlank()) {
            return false;
        }
        return effectivePinnedIds().contains(entryId);
    }

    public boolean togglePin(String entryId) {
        if (!HubProtocolClient.isValidEntryId(entryId)) {
            return false;
        }
        if (!pinsCustomized) {
            pinnedIds.clear();
            List<String> seed = effectivePinnedIds();
            for (int i = 0; i < seed.size() && pinnedIds.size() < HubPinStore.MAX_PINS; i++) {
                pinnedIds.add(seed.get(i));
            }
            pinsCustomized = true;
        }
        if (pinnedIds.contains(entryId)) {
            pinnedIds.remove(entryId);
            return false;
        }
        if (pinnedIds.size() >= HubPinStore.MAX_PINS) {
            return false;
        }
        pinnedIds.add(entryId);
        return true;
    }

    public List<HubMenuModel.Entry> homeEntries() {
        if (snapshot == null) {
            return List.of();
        }
        Map<String, HubMenuModel.Entry> byId = new LinkedHashMap<>();
        for (HubMenuModel.Entry entry : snapshot.entries()) {
            byId.put(entry.id(), entry);
        }
        Set<String> seen = new LinkedHashSet<>();
        List<HubMenuModel.Entry> out = new ArrayList<>();

        if (hasPendingMailbox() && byId.containsKey(MAILBOX_CLAIM_ID)) {
            seen.add(MAILBOX_CLAIM_ID);
            out.add(byId.get(MAILBOX_CLAIM_ID));
        }
        for (String id : effectivePinnedIds()) {
            HubMenuModel.Entry entry = byId.get(id);
            if (entry != null && seen.add(id)) {
                out.add(entry);
            }
        }
        for (String id : HOME_RECOMMENDED) {
            HubMenuModel.Entry entry = byId.get(id);
            if (entry != null && seen.add(id)) {
                out.add(entry);
            }
        }
        return List.copyOf(out);
    }

    public List<HubMenuModel.Entry> tabEntries() {
        if (snapshot == null) {
            return List.of();
        }
        if (HOME_TAB.equals(activeTab)) {
            return homeEntries();
        }
        List<HubMenuModel.Entry> filtered = new ArrayList<>();
        for (HubMenuModel.Entry entry : snapshot.entries()) {
            if (activeTab.equals(entry.category())) {
                filtered.add(entry);
            }
        }
        return List.copyOf(filtered);
    }

    public List<HubMenuModel.Entry> visibleEntries() {
        if (snapshot == null) {
            return List.of();
        }
        List<String> tokens = tokenizeQuery(searchQuery);
        return tokens.isEmpty() ? tabEntries() : searchEntriesByTokens(tokens);
    }

    public List<HubMenuModel.Entry> searchEntries(String query) {
        if (snapshot == null) {
            return List.of();
        }
        List<String> tokens = tokenizeQuery(query);
        return tokens.isEmpty() ? tabEntries() : searchEntriesByTokens(tokens);
    }

    private List<HubMenuModel.Entry> searchEntriesByTokens(List<String> tokens) {
        Map<String, String> catTitles = new LinkedHashMap<>();
        for (HubMenuModel.Category cat : snapshot.categories()) {
            catTitles.put(cat.id(), cat.title());
        }
        List<HubMenuModel.Entry> matches = new ArrayList<>();
        for (HubMenuModel.Entry entry : snapshot.entries()) {
            String catTitle = catTitles.getOrDefault(entry.category(), "");
            String opToken = entry.opOnly() ? " op op専用 管理 " : "";
            String haystack =
                    normalizeSearchText(
                            entry.title()
                                    + " "
                                    + entry.summary()
                                    + " "
                                    + entry.detail()
                                    + " "
                                    + entry.keywords()
                                    + " "
                                    + entry.commandHint()
                                    + " "
                                    + catTitle
                                    + opToken);
            boolean allMatch = true;
            for (String token : tokens) {
                if (!haystack.contains(token)) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) {
                matches.add(entry);
            }
        }
        return List.copyOf(matches);
    }

    public static List<String> tokenizeQuery(String raw) {
        String normalized = normalizeSearchText(raw).trim();
        if (normalized.isEmpty()) {
            return List.of();
        }
        String[] parts = normalized.split("\\s+");
        List<String> tokens = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (!part.isEmpty()) {
                tokens.add(part);
            }
        }
        return List.copyOf(tokens);
    }

    public static String normalizeSearchText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String lower = raw.replace('\u3000', ' ').toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if (ch >= '\u30A1' && ch <= '\u30F6') {
                sb.append((char) (ch - 0x0060));
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static boolean isValidTab(String tabId, HubMenuModel.MenuSnapshot snapshot) {
        if (tabId == null || tabId.isBlank()) {
            return false;
        }
        if (HOME_TAB.equals(tabId)) {
            return true;
        }
        for (HubMenuModel.Category cat : snapshot.categories()) {
            if (cat.id().equals(tabId)) {
                return true;
            }
        }
        return false;
    }
}
