package dev.fugu.life.plugin;

import java.util.Optional;
import dev.fugu.life.core.LifeWireCodec;

/**
 * Pure channel routing for Life wire frames (Wave 3 Lane 4b): maps a frame to
 * its Bukkit plugin channel by decoding it when possible, falling back to the
 * 4-byte magic (FLK1/FLF1/FLH1/FLV1) so a malformed payload still routes by
 * magic or is dropped, never thrown.
 */
public final class LifeChannels {

    public static final String C2S = "fugu:life_c2s";
    public static final String S2C = "fugu:life_s2c";
    public static final String HUD = "fugu:life_hud_s2c";
    public static final String VFX = "fugu:life_vfx_s2c";

    private LifeChannels() {
    }

    /** Outgoing (server-to-client) channel for a frame, if routable. */
    public static Optional<String> channelForFrame(byte[] frame) {
        if (frame == null || frame.length < 4) {
            return Optional.empty();
        }
        try {
            LifeWireCodec.WireMessage decoded = LifeWireCodec.decode(frame);
            return Optional.of(decoded.channel().channelId());
        } catch (RuntimeException ignored) {
            // Fall through to magic routing below.
        }
        if (frame[0] == 'F' && frame[1] == 'L' && frame[3] == '1') {
            return switch (frame[2]) {
                case 'K' -> Optional.of(C2S);
                case 'F' -> Optional.of(S2C);
                case 'H' -> Optional.of(HUD);
                case 'V' -> Optional.of(VFX);
                default -> Optional.empty();
            };
        }
        return Optional.empty();
    }

    public static boolean isOutgoingChannel(String channel) {
        return S2C.equals(channel) || HUD.equals(channel) || VFX.equals(channel);
    }
}
