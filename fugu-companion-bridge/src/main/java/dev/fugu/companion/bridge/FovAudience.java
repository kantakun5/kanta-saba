package dev.fugu.companion.bridge;

import dev.fugu.companion.protocol.FovS2C;
import dev.fugu.companion.protocol.HelloC2S;
import dev.fugu.companion.protocol.ProtocolCodecs;
import java.util.Optional;

/**
 * Who may receive {@link FovS2C}. Protocol stays at {@link ProtocolCodecs#PROTOCOL_VERSION};
 * clients that do not advertise {@link FovS2C#FEATURE} are not sent the new channel.
 */
public final class FovAudience {
    public enum Support {
        NONE,
        OLD,
        READY
    }

    private FovAudience() {}

    public static boolean clientAccepts(HelloC2S hello) {
        if (hello == null) {
            return false;
        }
        if (hello.protocolMin() > ProtocolCodecs.PROTOCOL_VERSION
                || hello.protocolMax() < ProtocolCodecs.PROTOCOL_VERSION) {
            return false;
        }
        return hello.features().contains(FovS2C.FEATURE);
    }

    public static Support support(HelloC2S helloOrNull, boolean listeningFovChannel) {
        if (helloOrNull != null) {
            return clientAccepts(helloOrNull) ? Support.READY : Support.OLD;
        }
        return listeningFovChannel ? Support.READY : Support.NONE;
    }

    public static boolean shouldSend(Support support) {
        return support == Support.READY;
    }

    public static Optional<byte[]> encodeIfReady(
            Support support, double multiplier, int fadeInTicks, int holdTicks, int fadeOutTicks) {
        if (!shouldSend(support)) {
            return Optional.empty();
        }
        return Optional.of(new FovS2C(multiplier, fadeInTicks, holdTicks, fadeOutTicks).encode());
    }
}
