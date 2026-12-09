package dev.fugu.companion.fabric.jukebox;

import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistSummary;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SubscriptionProvider;
import dev.fugu.jukebox.core.protocol.StrictJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Per-user strictly local persistence for Jukebox music subscriptions & public playlist bookmarks
 * ({@code <gameDir>/config/fugu-companion/jukebox-subscriptions.json}).
 *
 * <p>SECURITY: Secrets/tokens stored here are NEVER transmitted to the Minecraft server, NEVER
 * shared with other players, and NEVER printed by {@code toString()} or logs.
 */
public final class JukeboxSubscriptionStore {
    public static final String FILE_NAME = "jukebox-subscriptions.json";
    public static final int MAX_BOOKMARKS = 40;

    public record ProviderAccount(
            SubscriptionProvider provider,
            String clientId,
            String accessToken,
            String refreshToken,
            long expiresAtEpochSec,
            String displayName,
            String developerToken,
            String musicUserToken) {
        public ProviderAccount {
            provider = provider == null ? SubscriptionProvider.APPLE_MUSIC : provider;
            clientId = clean(clientId);
            accessToken = clean(accessToken);
            refreshToken = clean(refreshToken);
            expiresAtEpochSec = Math.max(0L, expiresAtEpochSec);
            displayName = clean(displayName);
            developerToken = clean(developerToken);
            musicUserToken = clean(musicUserToken);
        }

        public static ProviderAccount empty(SubscriptionProvider provider) {
            return new ProviderAccount(provider, "", "", "", 0L, "", "", "");
        }

        public boolean isConnected() {
            if (provider == SubscriptionProvider.APPLE_MUSIC) {
                return !developerToken.isEmpty() && !musicUserToken.isEmpty();
            }
            return !accessToken.isEmpty();
        }

        public boolean hasClientConfig() {
            if (provider == SubscriptionProvider.APPLE_MUSIC) {
                return !developerToken.isEmpty();
            }
            return !clientId.isEmpty();
        }

        public boolean isTokenExpiringSoon(long nowEpochSec) {
            return expiresAtEpochSec > 0L && nowEpochSec >= (expiresAtEpochSec - 60L);
        }

        public ProviderAccount withClientId(String nextClientId) {
            return new ProviderAccount(
                    provider, nextClientId, accessToken, refreshToken, expiresAtEpochSec, displayName, developerToken, musicUserToken);
        }

        public ProviderAccount withDeveloperToken(String nextDevToken) {
            return new ProviderAccount(
                    provider, clientId, accessToken, refreshToken, expiresAtEpochSec, displayName, nextDevToken, musicUserToken);
        }

        public ProviderAccount withOAuthTokens(
                String nextAccess, String nextRefresh, long nextExpiresAtEpochSec, String nextDisplayName) {
            String keepRefresh = (nextRefresh == null || nextRefresh.isBlank()) ? refreshToken : nextRefresh;
            String keepName = (nextDisplayName == null || nextDisplayName.isBlank()) ? displayName : nextDisplayName;
            return new ProviderAccount(
                    provider, clientId, nextAccess, keepRefresh, nextExpiresAtEpochSec, keepName, developerToken, musicUserToken);
        }

        public ProviderAccount withAppleMusicUserToken(String nextUserToken) {
            return new ProviderAccount(
                    provider, clientId, accessToken, refreshToken, expiresAtEpochSec,
                    displayName.isEmpty() ? "Apple Music" : displayName,
                    developerToken,
                    nextUserToken);
        }

        public ProviderAccount disconnectedKeepingConfig() {
            return new ProviderAccount(provider, clientId, "", "", 0L, "", developerToken, "");
        }

        @Override
        public String toString() {
            return "ProviderAccount{provider=" + provider
                    + ", connected=" + isConnected()
                    + ", hasConfig=" + hasClientConfig()
                    + ", displayName='" + displayName + "'}";
        }
    }

    public record SavedBookmark(
            String id,
            SubscriptionProvider provider,
            String title,
            String url,
            String coverUrl,
            int trackCount,
            long savedAtEpochSec) {
        public SavedBookmark {
            id = (id == null || id.isBlank()) ? "bm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) : id.trim();
            provider = provider == null ? SubscriptionProvider.APPLE_MUSIC : provider;
            title = clean(title);
            url = clean(url);
            coverUrl = CatalogSearchModels.isAllowedThumbUrl(coverUrl) ? coverUrl.trim() : "";
            trackCount = Math.max(0, trackCount);
            savedAtEpochSec = Math.max(0L, savedAtEpochSec);
        }

        public PlaylistSummary toSummary() {
            return new PlaylistSummary(
                    id,
                    provider,
                    title.isEmpty() ? "保存済みプレイリスト" : title,
                    coverUrl,
                    trackCount,
                    url,
                    true);
        }
    }

    private final Path filePath;
    private SubscriptionProvider preferredProvider = SubscriptionProvider.APPLE_MUSIC;
    private final EnumMap<SubscriptionProvider, ProviderAccount> accounts = new EnumMap<>(SubscriptionProvider.class);
    private final List<SavedBookmark> bookmarks = new ArrayList<>();

    public JukeboxSubscriptionStore(Path filePath) {
        this.filePath = Objects.requireNonNull(filePath, "filePath").toAbsolutePath().normalize();
        for (SubscriptionProvider p : SubscriptionProvider.values()) {
            accounts.put(p, ProviderAccount.empty(p));
        }
    }

    public static JukeboxSubscriptionStore forGameDir(Path gameDir) {
        Path base = gameDir == null ? Path.of(".") : gameDir;
        Path path = base.resolve("config").resolve("fugu-companion").resolve(FILE_NAME);
        JukeboxSubscriptionStore store = new JukeboxSubscriptionStore(path);
        store.loadQuietly();
        return store;
    }

    public Path filePath() {
        return filePath;
    }

    public synchronized void loadQuietly() {
        if (!Files.isRegularFile(filePath)) {
            return;
        }
        try {
            byte[] bytes = Files.readAllBytes(filePath);
            if (bytes.length == 0 || bytes.length > CatalogSearchModels.MAX_JSON_INPUT_CHARS) {
                return;
            }
            Map<String, Object> root = CatalogSearchModels.parseJsonObjectSafe(new String(bytes, StandardCharsets.UTF_8));
            if (root == null) {
                return;
            }
            this.preferredProvider = SubscriptionProvider.parse(str(root.get("preferredProvider")));
            Object rawAccounts = root.get("accounts");
            if (rawAccounts instanceof Map<?, ?> accMap) {
                for (SubscriptionProvider p : SubscriptionProvider.values()) {
                    Object entryObj = accMap.get(p.name());
                    if (entryObj instanceof Map<?, ?> m) {
                        accounts.put(p, new ProviderAccount(
                                p,
                                str(m.get("clientId")),
                                str(m.get("accessToken")),
                                str(m.get("refreshToken")),
                                lng(m.get("expiresAtEpochSec")),
                                str(m.get("displayName")),
                                str(m.get("developerToken")),
                                str(m.get("musicUserToken"))));
                    }
                }
            }
            bookmarks.clear();
            Object rawBookmarks = root.get("bookmarks");
            if (rawBookmarks instanceof List<?> list) {
                for (Object item : list) {
                    if (bookmarks.size() >= MAX_BOOKMARKS) {
                        break;
                    }
                    if (item instanceof Map<?, ?> m) {
                        String url = str(m.get("url"));
                        if (url.isEmpty()) {
                            continue;
                        }
                        bookmarks.add(new SavedBookmark(
                                str(m.get("id")),
                                SubscriptionProvider.parse(str(m.get("provider"))),
                                str(m.get("title")),
                                url,
                                str(m.get("coverUrl")),
                                (int) lng(m.get("trackCount")),
                                lng(m.get("savedAtEpochSec"))));
                    }
                }
            }
        } catch (IOException ignored) {
            // Keep safe defaults on read failure; never crash client startup.
        }
    }

    public synchronized void save() throws IOException {
        Path parent = filePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1);
        root.put("preferredProvider", preferredProvider.name());

        Map<String, Object> accOut = new LinkedHashMap<>();
        for (SubscriptionProvider p : SubscriptionProvider.values()) {
            ProviderAccount a = accounts.getOrDefault(p, ProviderAccount.empty(p));
            Map<String, Object> am = new LinkedHashMap<>();
            am.put("clientId", a.clientId());
            am.put("accessToken", a.accessToken());
            am.put("refreshToken", a.refreshToken());
            am.put("expiresAtEpochSec", a.expiresAtEpochSec());
            am.put("displayName", a.displayName());
            am.put("developerToken", a.developerToken());
            am.put("musicUserToken", a.musicUserToken());
            accOut.put(p.name(), am);
        }
        root.put("accounts", accOut);

        List<Map<String, Object>> bmOut = new ArrayList<>(bookmarks.size());
        for (SavedBookmark bm : bookmarks) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", bm.id());
            m.put("provider", bm.provider().name());
            m.put("title", bm.title());
            m.put("url", bm.url());
            m.put("coverUrl", bm.coverUrl());
            m.put("trackCount", bm.trackCount());
            m.put("savedAtEpochSec", bm.savedAtEpochSec());
            bmOut.add(m);
        }
        root.put("bookmarks", bmOut);

        byte[] payload = StrictJson.stringifyUtf8(root);
        Path parentDir = filePath.getParent() != null ? filePath.getParent() : Path.of(".");
        Path tmp = createOwnerOnlyTempFile(parentDir, filePath.getFileName().toString());
        boolean moved = false;
        try {
            Files.write(tmp, payload);
            restrictOwnerOnlyQuietly(tmp);
            try {
                Files.move(tmp, filePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
            restrictOwnerOnlyQuietly(filePath);
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    public synchronized void saveQuietly() {
        try {
            save();
        } catch (IOException ignored) {
        }
    }

    public synchronized SubscriptionProvider preferredProvider() {
        return preferredProvider;
    }

    public synchronized void setPreferredProvider(SubscriptionProvider provider) {
        if (provider != null && provider != preferredProvider) {
            preferredProvider = provider;
            saveQuietly();
        }
    }

    public synchronized ProviderAccount account(SubscriptionProvider provider) {
        SubscriptionProvider key = provider == null ? SubscriptionProvider.APPLE_MUSIC : provider;
        return accounts.getOrDefault(key, ProviderAccount.empty(key));
    }

    public synchronized void updateAccount(ProviderAccount account) {
        if (account == null) return;
        accounts.put(account.provider(), account);
        saveQuietly();
    }

    public synchronized void disconnect(SubscriptionProvider provider) {
        ProviderAccount cur = account(provider);
        accounts.put(cur.provider(), cur.disconnectedKeepingConfig());
        saveQuietly();
    }

    public synchronized List<SavedBookmark> bookmarksFor(SubscriptionProvider provider) {
        List<SavedBookmark> out = new ArrayList<>();
        for (SavedBookmark bm : bookmarks) {
            if (provider == null || bm.provider() == provider) {
                out.add(bm);
            }
        }
        return List.copyOf(out);
    }

    public synchronized SavedBookmark upsertBookmark(SavedBookmark bookmark) {
        Objects.requireNonNull(bookmark, "bookmark");
        for (int i = 0; i < bookmarks.size(); i++) {
            SavedBookmark existing = bookmarks.get(i);
            if (existing.url().equalsIgnoreCase(bookmark.url()) || existing.id().equals(bookmark.id())) {
                SavedBookmark merged = new SavedBookmark(
                        existing.id(),
                        bookmark.provider(),
                        bookmark.title().isEmpty() ? existing.title() : bookmark.title(),
                        bookmark.url(),
                        bookmark.coverUrl().isEmpty() ? existing.coverUrl() : bookmark.coverUrl(),
                        bookmark.trackCount() > 0 ? bookmark.trackCount() : existing.trackCount(),
                        bookmark.savedAtEpochSec() > 0L ? bookmark.savedAtEpochSec() : existing.savedAtEpochSec());
                bookmarks.set(i, merged);
                saveQuietly();
                return merged;
            }
        }
        if (bookmarks.size() >= MAX_BOOKMARKS) {
            bookmarks.remove(bookmarks.size() - 1);
        }
        bookmarks.add(0, bookmark);
        saveQuietly();
        return bookmark;
    }

    public synchronized boolean removeBookmark(String bookmarkId) {
        if (bookmarkId == null || bookmarkId.isBlank()) {
            return false;
        }
        boolean removed = bookmarks.removeIf(b -> b.id().equals(bookmarkId));
        if (removed) {
            saveQuietly();
        }
        return removed;
    }

    private static Path createOwnerOnlyTempFile(Path dir, String prefixBase) throws IOException {
        String prefix = prefixBase + ".";
        try {
            return Files.createTempFile(
                    dir,
                    prefix,
                    ".tmp",
                    PosixFilePermissions.asFileAttribute(
                            Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)));
        } catch (UnsupportedOperationException ex) {
            Path p = Files.createTempFile(dir, prefix, ".tmp");
            restrictOwnerOnlyQuietly(p);
            return p;
        }
    }

    private static void restrictOwnerOnlyQuietly(Path path) {
        try {
            Files.setPosixFilePermissions(
                    path, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            return;
        } catch (UnsupportedOperationException | IOException ignored) {
        }
        try {
            AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (acl != null) {
                UserPrincipal owner = acl.getOwner();
                if (owner != null) {
                    AclEntry entry = AclEntry.newBuilder()
                            .setType(AclEntryType.ALLOW)
                            .setPrincipal(owner)
                            .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                            .build();
                    acl.setAcl(List.of(entry));
                }
            }
        } catch (UnsupportedOperationException | IOException | SecurityException ignored) {
        }
    }

    private static String clean(String s) {
        return s == null ? "" : s.trim();
    }

    private static String str(Object o) {
        return o instanceof String s ? s.trim() : "";
    }

    private static long lng(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
