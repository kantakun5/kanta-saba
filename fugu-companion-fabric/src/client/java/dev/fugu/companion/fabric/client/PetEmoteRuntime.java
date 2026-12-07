package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.client.pet.PetEmoteMotionMath;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PetPose;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PlayerPose;
import dev.fugu.companion.client.pet.PetEmoteState;
import dev.fugu.companion.client.pet.PetEmoteState.ActiveEmoteSample;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.entity.Entity;

/** Shared render-state keys and 144 FPS pose samplers for B-201 petting & washi-washi animations. */
public final class PetEmoteRuntime {
    public record PetRenderData(PetPose pose, double ageSec, String phase) {}

    public static final RenderStateDataKey<PlayerPose> PLAYER_POSE_KEY =
            RenderStateDataKey.create(() -> "fugu_pet_emote_player_pose");

    public static final RenderStateDataKey<PetRenderData> PET_DATA_KEY =
            RenderStateDataKey.create(() -> "fugu_pet_emote_pet_data");

    private PetEmoteRuntime() {}

    public static PlayerPose samplePlayerPose(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        ActiveEmoteSample sample = PetEmoteState.get().forPlayer(playerId.toString());
        if (sample == null || !sample.isActive()) {
            return null;
        }
        ensureMotionSettingsLoaded();
        PetEmoteMotionMath.TargetStance stance = resolveTargetStance(sample);
        PlayerPose pose =
                PetEmoteMotionMath.evaluatePlayer3P(sample, FovClientSettings.reduceMotion(), stance);
        return pose.blend() > 0.001f ? pose : null;
    }

    private static PetEmoteMotionMath.TargetStance resolveTargetStance(ActiveEmoteSample sample) {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.level != null && sample.petEntityUuid() != null && !sample.petEntityUuid().isBlank()) {
            UUID targetUuid;
            try {
                targetUuid = UUID.fromString(sample.petEntityUuid().trim());
            } catch (IllegalArgumentException ignored) {
                targetUuid = null;
            }
            if (targetUuid != null) {
                for (Entity entity : client.level.entitiesForRendering()) {
                    if (entity != null && entity.isAlive() && targetUuid.equals(entity.getUUID())) {
                        return PetEmoteMotionMath.stanceForHeight(entity.getBbHeight(), sample.species());
                    }
                }
            }
        }
        return PetEmoteMotionMath.defaultStanceForSpecies(sample.species());
    }

    public static PetRenderData samplePetData(UUID entityId) {
        if (entityId == null) {
            return null;
        }
        ActiveEmoteSample sample = PetEmoteState.get().forPet(entityId.toString());
        if (sample == null || !sample.isActive()) {
            return null;
        }
        ensureMotionSettingsLoaded();
        PetPose pose = PetEmoteMotionMath.evaluatePetPose(sample, FovClientSettings.reduceMotion());
        if (pose.blend() <= 0.001f) {
            return null;
        }
        return new PetRenderData(pose, sample.ageSec(), sample.phase());
    }

    private static int ambientParticleTick;

    /**
     * Spawns lightweight client-side hearts & species celebration particles around every pet with an
     * active emote (local hold, remote multiplayer petting, or admin showcase).
     */
    public static void tickAmbientParticles(Minecraft client) {
        if (client == null || client.level == null || client.isPaused()) {
            return;
        }
        List<ActiveEmoteSample> active = PetEmoteState.get().allActive();
        if (active.isEmpty()) {
            return;
        }
        ambientParticleTick++;
        ensureMotionSettingsLoaded();
        boolean reduced = FovClientSettings.reduceMotion();
        Map<String, ActiveEmoteSample> byPet = new HashMap<>(active.size() * 2);
        for (ActiveEmoteSample sample : active) {
            if (sample != null && sample.isActive() && sample.petEntityUuid() != null) {
                byPet.put(sample.petEntityUuid().toLowerCase(Locale.ROOT), sample);
            }
        }
        if (byPet.isEmpty()) {
            return;
        }
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        for (Entity entity : client.level.entitiesForRendering()) {
            if (entity == null || !entity.isAlive()) {
                continue;
            }
            ActiveEmoteSample sample = byPet.get(entity.getUUID().toString().toLowerCase(Locale.ROOT));
            if (sample == null) {
                continue;
            }
            String phase = sample.phase();
            boolean climax = PetEmoteCodec.PHASE_CLIMAX.equals(phase);
            boolean washi = PetEmoteCodec.PHASE_WASHIWASHI.equals(phase);
            int heartInterval = climax ? (reduced ? 14 : 9) : (washi ? (reduced ? 16 : 11) : (reduced ? 22 : 16));
            int sparkleInterval = climax ? (reduced ? 8 : 4) : (washi ? (reduced ? 12 : 7) : 0);
            boolean spawnHeart = (ambientParticleTick % heartInterval) == 0;
            boolean spawnSparkle = sparkleInterval > 0 && (ambientParticleTick % sparkleInterval) == 0;
            if (!spawnHeart && !spawnSparkle) {
                continue;
            }
            // Compute camera position (works in BOTH 1P and 3P) to keep all particles well clear of near-plane
            var camPos =
                    client.gameRenderer != null && client.gameRenderer.mainCamera() != null
                            ? client.gameRenderer.mainCamera().position()
                            : (client.player != null ? client.player.getEyePosition() : null);
            double baseH = Math.max(0.55d, Math.min(2.60d, entity.getBbHeight() * 0.85d));
            double awayX = 0.0d;
            double awayZ = 1.0d;
            if (camPos != null) {
                double ax = entity.getX() - camPos.x;
                double az = entity.getZ() - camPos.z;
                double alen = Math.hypot(ax, az);
                if (alen > 0.05d) {
                    awayX = ax / alen;
                    awayZ = az / alen;
                }
            }
            double rightX = -awayZ;
            double rightZ = awayX;
            double sideSign = (ambientParticleTick & 1) == 0 ? 1.0d : -1.0d;
            if (spawnHeart) {
                // Place hearts in a wide airy arch on the far left/right flank behind the pet (never clumped or near camera)
                double sideOff = sideSign * (0.65d + rng.nextDouble() * 0.35d);
                double backOff = 0.35d + rng.nextDouble() * 0.35d;
                double px = entity.getX() + awayX * backOff + rightX * sideOff;
                double py = entity.getY() + baseH + (climax ? 0.55d : 0.22d) + rng.nextDouble() * 0.35d;
                double pz = entity.getZ() + awayZ * backOff + rightZ * sideOff;
                if (camPos == null || camPos.distanceToSqr(px, py, pz) >= 1.95d * 1.95d) {
                    client.level.addParticle(ParticleTypes.HEART, px, py, pz, 0.0d, 0.025d, 0.0d);
                }
            }
            if (spawnSparkle) {
                double sSide = -sideSign * (0.55d + rng.nextDouble() * 0.45d);
                double sBack = 0.25d + rng.nextDouble() * 0.40d;
                double gx = entity.getX() + awayX * sBack + rightX * sSide;
                double gy = entity.getY() + baseH + 0.15d + rng.nextDouble() * 0.55d;
                double gz = entity.getZ() + awayZ * sBack + rightZ * sSide;
                if (camPos == null || camPos.distanceToSqr(gx, gy, gz) >= 1.85d * 1.85d) {
                    client.level.addParticle(ParticleTypes.HAPPY_VILLAGER, gx, gy, gz, 0.0d, 0.035d, 0.0d);
                    if (climax && !reduced) {
                        String sp = sample.species() == null ? "" : sample.species().toUpperCase(Locale.ROOT);
                        if ("PARROT".equals(sp)) {
                            client.level.addParticle(ParticleTypes.NOTE, gx, gy + 0.15d, gz, rng.nextDouble(), 0.0d, 0.0d);
                        } else if ("ALLAY".equals(sp)) {
                            client.level.addParticle(ParticleTypes.END_ROD, gx, gy + 0.10d, gz, 0.0d, 0.03d, 0.0d);
                        } else if ("AXOLOTL".equals(sp)
                                || "TROPICAL_FISH".equals(sp)
                                || "DOLPHIN".equals(sp)
                                || "TURTLE".equals(sp)
                                || "FROG".equals(sp)
                                || "NAUTILUS".equals(sp)) {
                            client.level.addParticle(ParticleTypes.SPLASH, gx, gy - 0.10d, gz, 0.0d, 0.04d, 0.0d);
                        } else if ("BEE".equals(sp)) {
                            client.level.addParticle(ParticleTypes.FALLING_NECTAR, gx, gy + 0.05d, gz, 0.0d, 0.01d, 0.0d);
                        } else if ("HAPPY_GHAST".equals(sp)) {
                            client.level.addParticle(ParticleTypes.CLOUD, gx, gy + 0.05d, gz, 0.0d, 0.02d, 0.0d);
                        }
                    }
                }
            }
        }
    }

    private static void ensureMotionSettingsLoaded() {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gameDirectory != null) {
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
    }
}
