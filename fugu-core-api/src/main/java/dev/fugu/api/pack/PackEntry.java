package dev.fugu.api.pack;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One resource pack that FuguCore may push to clients.
 *
 * <p>{@code publicUrl} is the URL that is reachable from the internet (for example a Cloudflare or
 * playit endpoint). {@code lanUrl} is the URL that only works inside the server's LAN (for example
 * {@code http://192.168.11.10:8165/...}). Never hand a LAN URL to an outside player; use {@link
 * PackUrls#resolveDeliveryUrl(PackEntry, boolean)} instead of reading the fields directly.
 */
public record PackEntry(
        UUID id,
        String key,
        String label,
        String purpose,
        String publicUrl,
        String lanUrl,
        byte[] sha1,
        boolean required) {

    public PackEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(key, "key");
        key = key.trim();
        if (key.isEmpty()) {
            throw new IllegalArgumentException("pack key must not be blank");
        }
        label = label == null ? "" : label.trim();
        purpose = purpose == null ? "" : purpose.trim();
        publicUrl = publicUrl == null ? "" : publicUrl.trim();
        lanUrl = lanUrl == null ? "" : lanUrl.trim();
        sha1 = sha1 == null ? new byte[0] : sha1.clone();
    }

    /** Defensive copy: the record must not leak its mutable hash array. */
    @Override
    public byte[] sha1() {
        return sha1.clone();
    }

    public boolean hasSha1() {
        return sha1.length > 0;
    }

    public String sha1Hex() {
        StringBuilder sb = new StringBuilder(sha1.length * 2);
        for (byte b : sha1) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    /** A URL that is safe for outside players (non-blank and not LAN / loopback). */
    public Optional<String> externalUrl() {
        if (publicUrl.isBlank() || PackUrls.isLanOrLoopbackUrl(publicUrl)) {
            return Optional.empty();
        }
        return Optional.of(publicUrl);
    }

    /** The URL to hand to a specific player, or empty when no usable URL exists. */
    public Optional<String> deliveryUrlFor(boolean localPlayer) {
        return PackUrls.resolveDeliveryUrl(this, localPlayer);
    }

    /** Human readable one-liner for {@code /fugu packs}. */
    public String describe() {
        String name = label.isBlank() ? key : label;
        String note = purpose.isBlank() ? "" : " — " + purpose;
        return name + "（" + key + "）" + note;
    }
}
