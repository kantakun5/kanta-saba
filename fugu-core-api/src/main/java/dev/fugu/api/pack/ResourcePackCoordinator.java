package dev.fugu.api.pack;

import java.util.List;

/**
 * Single owner of player-facing resource packs (B-134).
 *
 * <p>Providers (gacha tickets, soundboard sounds, hunt boss models, ...) register their pack once at
 * start / reload and then stop calling {@code Player#addResourcePack} themselves. FuguCore decides
 * per player which URL is allowed ({@link PackUrls}), remembers the SHA-1 that was already sent and
 * only re-sends when the content actually changed.
 *
 * <p>Registration rules:
 *
 * <ul>
 *   <li>{@code key} is stable per pack ({@code gacha_tickets}, {@code soundboard}, {@code
 *       hunt_models}); re-registering the same key replaces the previous entry.
 *   <li>Re-registering with the same SHA-1 must not push the pack to anyone again.
 *   <li>Re-registering with a new SHA-1 re-sends only that pack to players that are online.
 *   <li>A pack whose {@code publicUrl} is blank or points at a LAN / loopback host is reported to
 *       the server log once, and outside players never receive it.
 * </ul>
 */
public interface ResourcePackCoordinator {

    /** Adds or replaces (same {@code key}) a pack. */
    void register(PackEntry entry);

    /** Removes a pack; players keep whatever they already downloaded. */
    void unregister(String key);

    /** Snapshot of the registered packs in registration order. */
    List<PackEntry> registered();
}
