package dev.fugu.companion.client;

import dev.fugu.companion.bridge.HandshakeGate;
import dev.fugu.companion.bridge.HudModel;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/** Minimal Fabric-side Companion session model (headless). */
public final class CompanionClientSession {
    private final HandshakeGate handshakeGate = new HandshakeGate();
    private final AtomicReference<HudModel> hud = new AtomicReference<>();
    private volatile boolean enabled;

    public HandshakeGate.HandshakeResult handshake(
            HandshakeGate.HelloMessage hello, HandshakeGate.ServerContract contract) {
        HandshakeGate.HandshakeResult result = handshakeGate.evaluate(hello, contract);
        enabled = result.accepted();
        if (!enabled) {
            hud.set(null);
        }
        return result;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void applyHud(HudModel model) {
        if (!enabled) {
            throw new IllegalStateException("companion disabled until handshake accepted");
        }
        hud.set(Objects.requireNonNull(model, "model"));
    }

    public Optional<HudModel> currentHud() {
        return Optional.ofNullable(hud.get());
    }
}
