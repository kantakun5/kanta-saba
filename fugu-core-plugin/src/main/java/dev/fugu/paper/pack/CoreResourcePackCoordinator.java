package dev.fugu.paper.pack;

import dev.fugu.api.pack.PackEntry;
import dev.fugu.api.pack.PackUrls;
import dev.fugu.api.pack.ResourcePackCoordinator;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * FuguCore side of the resource-pack coordinator (B-134).
 *
 * <p>Every pack provider registers once and then stops calling {@code Player#addResourcePack}; this
 * class decides the URL per player (LAN URLs never leave the LAN), suppresses duplicate sends for
 * an unchanged SHA-1 + URL, and re-sends packs when content, URL, or required status changes.
 */
public final class CoreResourcePackCoordinator implements ResourcePackCoordinator {
    /** Prompt for optional packs: a single, honest Japanese explanation. */
    public static final String PROMPT =
            "Fugu サーバー用パック（ガチャ券・角笛カスタム音・ハントボス見た目）— 任意・拒否しても遊べます";

    /** Prompt for mandatory packs ({@link PackEntry#required()} == true). */
    public static final String REQUIRED_PROMPT =
            "Fugu サーバー用必須パック（ガチャ券・角笛カスタム音・ハントボス見た目）— 適用が必要です";

    /** Test seam: lets the planner run without a Paper {@link Player}. */
    @FunctionalInterface
    public interface PackSender {
        void addResourcePack(UUID id, String url, byte[] sha1, String prompt, boolean required);
    }

    private final Logger logger;
    private final JavaPlugin plugin;
    private final Runnable onRefreshOnline;
    private final Map<String, PackEntry> entries = new LinkedHashMap<>();
    private final Set<String> warned = new HashSet<>();
    private final Map<UUID, Map<String, String>> sent = new ConcurrentHashMap<>();

    public CoreResourcePackCoordinator(JavaPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        this.onRefreshOnline = null;
    }

    /** Headless factory used by unit tests across {@code fugu-core-plugin}. */
    public static CoreResourcePackCoordinator headless(Logger logger) {
        return new CoreResourcePackCoordinator(logger);
    }

    /** Headless constructor used by the unit tests. */
    CoreResourcePackCoordinator(Logger logger) {
        this(logger, null);
    }

    /** Headless constructor with an online-refresh test hook. */
    CoreResourcePackCoordinator(Logger logger, Runnable onRefreshOnline) {
        this.plugin = null;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.onRefreshOnline = onRefreshOnline;
    }

    @Override
    public synchronized void register(PackEntry entry) {
        Objects.requireNonNull(entry, "entry");
        PackEntry previous = entries.put(entry.key(), entry);
        if (previous == null) {
            logger.info(
                    "resource pack registered key="
                            + entry.key()
                            + " url="
                            + displayUrl(entry)
                            + " sha1="
                            + entry.sha1Hex()
                            + " required="
                            + entry.required());
            warnOnceIfNotPublic(entry);
            // A pack registered while players are online must reach them without a rejoin.
            refreshOnline();
            return;
        }
        boolean shaChanged = !previous.sha1Hex().equalsIgnoreCase(entry.sha1Hex());
        boolean urlChanged =
                !previous.publicUrl().equals(entry.publicUrl())
                        || !previous.lanUrl().equals(entry.lanUrl());
        boolean requiredChanged = previous.required() != entry.required();
        if (urlChanged) {
            warned.remove(entry.key());
            warnOnceIfNotPublic(entry);
        }
        if (shaChanged || urlChanged || requiredChanged) {
            logger.info(
                    "resource pack updated key="
                            + entry.key()
                            + " sha1="
                            + previous.sha1Hex()
                            + " -> "
                            + entry.sha1Hex()
                            + " url="
                            + displayUrl(previous)
                            + " -> "
                            + displayUrl(entry)
                            + " required="
                            + previous.required()
                            + " -> "
                            + entry.required());
            refreshOnline();
        }
    }

    @Override
    public synchronized void unregister(String key) {
        if (key == null) {
            return;
        }
        PackEntry removed = entries.remove(key);
        warned.remove(key);
        if (removed != null) {
            logger.info("resource pack unregistered key=" + key);
        }
    }

    @Override
    public synchronized List<PackEntry> registered() {
        return List.copyOf(entries.values());
    }

    /** Forgets what a player already received (call on quit). */
    public void forget(UUID playerId) {
        if (playerId != null) {
            sent.remove(playerId);
        }
    }

    /** Sends every pack the player still needs, using the real Paper player. */
    public void applyTo(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        InetAddress address = addressOf(player);
        List<String> sentKeys =
                apply(
                        playerId,
                        address,
                        (id, url, sha1, prompt, required) ->
                                player.addResourcePack(id, url, sha1, prompt, required));
        if (!sentKeys.isEmpty()) {
            logger.info(
                    "resource pack sent player="
                            + player.getName()
                            + " local="
                            + PackUrls.isLocalPlayerAddress(address)
                            + " packs="
                            + sentKeys);
        }
    }

    /** Re-applies the registered packs to every online player (reload / manual retry). */
    public void applyToAllOnline() {
        for (Player player : org.bukkit.Bukkit.getOnlinePlayers()) {
            try {
                applyTo(player);
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "resource pack apply failed player=" + player.getName(), ex);
            }
        }
    }

    /**
     * Sends the packs that are missing or changed for one player.
     *
     * @return the pack keys that were handed to {@code sender}
     */
    public List<String> apply(UUID playerId, InetAddress address, PackSender sender) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sender, "sender");
        boolean localPlayer = PackUrls.isLocalPlayerAddress(address);
        List<String> delivered = new ArrayList<>();
        for (PackEntry entry : registered()) {
            String url = PackUrls.resolveDeliveryUrl(entry, localPlayer).orElse(null);
            if (url == null) {
                continue;
            }
            String previousToken = sentState(playerId, entry.key());
            if (!shouldSend(entry, localPlayer, previousToken)) {
                continue;
            }
            try {
                sender.addResourcePack(
                        entry.id(), url, entry.sha1(), promptFor(entry), entry.required());
            } catch (RuntimeException ex) {
                logger.log(
                        Level.FINE,
                        "resource pack send failed player=" + playerId + " pack=" + entry.key(),
                        ex);
                continue;
            }
            markSent(playerId, entry.key(), sentToken(entry, url));
            delivered.add(entry.key());
        }
        return delivered;
    }

    /** {@code /fugu packs} body for one viewer. */
    public List<String> describe(Player viewer) {
        List<PackEntry> snapshot = registered();
        List<String> lines = new ArrayList<>();
        if (snapshot.isEmpty()) {
            lines.add("登録されたリソースパックはありません。");
            return lines;
        }
        boolean local = PackUrls.isLocalPlayerAddress(addressOf(viewer));
        UUID playerId = viewer == null ? null : viewer.getUniqueId();
        lines.add("=== リソースパック（" + snapshot.size() + " 件）===");
        int index = 1;
        for (PackEntry entry : snapshot) {
            String url = PackUrls.resolveDeliveryUrl(entry, local).orElse("配信なし");
            boolean already = playerId != null && isCurrent(playerId, entry, local);
            lines.add(
                    index
                            + ". "
                            + entry.describe()
                            + " — "
                            + (already ? "送信済み" : "未送信")
                            + " 配信URL="
                            + url);
            index++;
        }
        lines.add("再適用: /fugu packs apply");
        return lines;
    }

    /** Returns the Japanese prompt matching {@link PackEntry#required()}. */
    public static String promptFor(PackEntry entry) {
        return entry != null && entry.required() ? REQUIRED_PROMPT : PROMPT;
    }

    /**
     * Returns the {@code sha1Hex + "|" + effectiveUrl + "|req=1|0"} token stored for sent-state
     * tracking.
     */
    public static String sentToken(PackEntry entry, String effectiveUrl) {
        return entry.sha1Hex() + "|" + effectiveUrl + "|req=" + (entry.required() ? "1" : "0");
    }

    /** Pure decision used by the tests and by {@link #apply}. */
    public static boolean shouldSend(PackEntry entry, boolean localPlayer, String sentToken) {
        if (entry == null) {
            return false;
        }
        if (!entry.hasSha1()) {
            return false;
        }
        String url = PackUrls.resolveDeliveryUrl(entry, localPlayer).orElse(null);
        if (url == null) {
            return false;
        }
        return !matchesSentToken(sentToken(entry, url), sentToken);
    }

    /** Returns whether {@code playerId} has already been sent the current version of {@code entry}. */
    public boolean isCurrent(UUID playerId, PackEntry entry, boolean localPlayer) {
        String url = PackUrls.resolveDeliveryUrl(entry, localPlayer).orElse(null);
        if (url == null) {
            return false;
        }
        return matchesSentToken(sentToken(entry, url), sentState(playerId, entry.key()));
    }

    private static boolean matchesSentToken(String expectedToken, String actualToken) {
        if (actualToken == null) {
            return false;
        }
        int sep = expectedToken.indexOf('|');
        int actualSep = actualToken.indexOf('|');
        if (sep < 0 || actualSep != sep) {
            return false;
        }
        return expectedToken.substring(0, sep).equalsIgnoreCase(actualToken.substring(0, actualSep))
                && expectedToken.substring(sep).equals(actualToken.substring(actualSep));
    }

    private String sentState(UUID playerId, String key) {
        Map<String, String> perPlayer = sent.get(playerId);
        if (perPlayer == null) {
            return null;
        }
        synchronized (perPlayer) {
            return perPlayer.get(key);
        }
    }

    private void markSent(UUID playerId, String key, String token) {
        Map<String, String> perPlayer =
                sent.computeIfAbsent(playerId, ignored -> new HashMap<>());
        synchronized (perPlayer) {
            perPlayer.put(key, token);
        }
    }

    private void warnOnceIfNotPublic(PackEntry entry) {
        if (!warned.add(entry.key())) {
            return;
        }
        String publicUrl = entry.publicUrl();
        if (publicUrl.isBlank()) {
            logger.warning(
                    "resource pack '"
                            + entry.key()
                            + "' has no public URL (lanUrl="
                            + fallback(entry.lanUrl())
                            + ") — outside players will not receive it");
            return;
        }
        if (PackUrls.isLanOrLoopbackUrl(publicUrl)) {
            logger.warning(
                    "resource pack '"
                            + entry.key()
                            + "' public URL looks LAN/loopback ("
                            + publicUrl
                            + ") — outside players will not receive it");
        }
    }

    private void refreshOnline() {
        if (onRefreshOnline != null) {
            onRefreshOnline.run();
            return;
        }
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, this::applyToAllOnline);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "resource pack online refresh skipped", ex);
        }
    }

    private static InetAddress addressOf(Player player) {
        if (player == null) {
            return null;
        }
        try {
            InetSocketAddress socket = player.getAddress();
            return socket == null ? null : socket.getAddress();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String displayUrl(PackEntry entry) {
        if (!entry.publicUrl().isBlank()) {
            return entry.publicUrl();
        }
        return fallback(entry.lanUrl());
    }

    private static String fallback(String url) {
        return url == null || url.isBlank() ? "-" : url;
    }
}
