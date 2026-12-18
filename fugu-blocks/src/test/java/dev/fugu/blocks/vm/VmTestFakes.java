package dev.fugu.blocks.vm;

import dev.fugu.blocks.vm.VmPulsePort.ActivePulse;
import dev.fugu.blocks.vm.VmPulsePort.PulseRequest;
import dev.fugu.blocks.vm.VmPulsePort.PulseResult;
import dev.fugu.blocks.vm.VmWorldPort.TeleportDestination;
import dev.fugu.blocks.vm.VmWorldPort.TeleportSafetyEvidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Recording fakes shared by the vm unit tests (no Paper types involved). */
final class VmTestFakes {
    private VmTestFakes() {}

    static final class RecordingWorldPort implements VmWorldPort {
        boolean day = true;
        boolean redstonePowered = false;
        boolean playerWithinRadius = true;
        boolean failOnMessage = false;
        boolean failOnSound = false;
        boolean breakSelfResult = true;
        boolean chunkLoadedResult = true;
        boolean withinBorderResult = true;
        boolean actorAliveResult = true;
        /** Runs after each recorded message (lets a test flip live facts mid-execution). */
        Runnable afterMessageHook;
        /** Optional per-action fresh re-read hook (P-2 #8); null = VM live-query default. */
        java.util.function.Function<BlockScriptVm.VmExecutionRequest,
                java.util.Optional<BlockScriptVm.VmExecutionRequest>> refreshHook;
        TeleportSafetyEvidence teleportEvidence;

        final List<String> messages = new ArrayList<>();
        final List<String> sounds = new ArrayList<>();
        final List<String> particles = new ArrayList<>();
        final List<String> effects = new ArrayList<>();
        final List<Double> launches = new ArrayList<>();
        final List<TeleportDestination> teleports = new ArrayList<>();
        final List<String> glows = new ArrayList<>();
        int breakSelfCalls = 0;

        @Override public boolean isChunkLoaded(String worldUuid, int blockX, int blockZ) {
            return chunkLoadedResult;
        }
        @Override public boolean isWithinWorldBorder(String worldUuid, double x, double z) {
            return withinBorderResult;
        }
        @Override public boolean isActorAliveOnline(String actorUuid) { return actorAliveResult; }

        @Override
        public java.util.Optional<BlockScriptVm.VmExecutionRequest> refreshExecutionRequest(
                BlockScriptVm.VmExecutionRequest request) {
            return refreshHook == null ? java.util.Optional.empty() : refreshHook.apply(request);
        }
        @Override public boolean isDay(String worldUuid) { return day; }
        @Override public boolean isRedstonePowered(String worldUuid, int x, int y, int z) { return redstonePowered; }
        @Override public boolean hasPlayerWithinRadius(String worldUuid, double x, double y, double z, int radius) {
            return playerWithinRadius;
        }

        @Override
        public TeleportSafetyEvidence probeTeleport(
                String actorUuid, String actorWorldUuid, TeleportDestination destination, double distance) {
            if (teleportEvidence != null) {
                return teleportEvidence;
            }
            return new TeleportSafetyEvidence(actorWorldUuid, destination.worldUuid(), "world",
                    destination.x(), destination.y(), destination.z(), distance,
                    true, true, true, true, true, true);
        }

        @Override public void sendMessage(String actorUuid, String message) {
            if (failOnMessage) {
                throw new IllegalStateException("message port failure");
            }
            messages.add(actorUuid + "|" + message);
            if (afterMessageHook != null) {
                afterMessageHook.run();
            }
        }

        @Override public void playSound(String worldUuid, double x, double y, double z, String soundId) {
            if (failOnSound) {
                throw new IllegalStateException("sound port failure");
            }
            sounds.add(soundId);
        }

        @Override public void spawnParticle(String worldUuid, double x, double y, double z, String particleId) {
            particles.add(particleId);
        }

        @Override public void applyEffect(String actorUuid, String effectId, int amplifier, int durationSeconds) {
            effects.add(effectId);
        }

        @Override public void launchActor(String actorUuid, double speed) {
            launches.add(speed);
        }

        @Override public void teleportActor(String actorUuid, TeleportDestination destination) {
            teleports.add(destination);
        }

        @Override public void glowCell(String worldUuid, int x, int y, int z, int durationTicks) {
            glows.add(worldUuid + "@" + x + "," + y + "," + z + ":" + durationTicks);
        }

        @Override public boolean requestBreakSelf(String worldUuid, int x, int y, int z, String actorUuid) {
            breakSelfCalls++;
            return breakSelfResult;
        }
    }

    static final class RecordingPulsePort implements VmPulsePort {
        Optional<ActivePulse> active = Optional.empty();
        PulseResult startResult = PulseResult.started("pulse-1", 1L);
        PulseResult extendResult = PulseResult.extended("pulse-1", 2L);
        PulseResult restoreResult = PulseResult.restored("pulse-1", 1L, 42L);
        final List<PulseRequest> requests = new ArrayList<>();

        @Override
        public Optional<ActivePulse> findActivePulse(
                String worldUuid, int x, int y, int z, String placementId, long placementGen) {
            return active;
        }

        @Override public PulseResult requestStart(PulseRequest request) {
            requests.add(request);
            return startResult;
        }

        @Override public PulseResult requestExtend(PulseRequest request) {
            requests.add(request);
            return extendResult;
        }

        @Override public PulseResult requestRestore(PulseRequest request) {
            requests.add(request);
            return restoreResult;
        }
    }
}
