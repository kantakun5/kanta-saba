package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.client.pet.PetCarryMotionMath;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.particles.ParticleTypes;

/**
 * Spawns subtle client-side ambient bubbles behind Aquarium wearers and sparkles behind Fairy
 * Lantern wearers while respecting {@link FovClientSettings#reduceMotion()}.
 */
public final class PetBackAccessoryAmbientParticles {
    private PetBackAccessoryAmbientParticles() {}

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(PetBackAccessoryAmbientParticles::onEndTick);
    }

    private static void onEndTick(Minecraft client) {
        if (client == null || client.level == null || client.player == null || client.isPaused()) {
            return;
        }
        if (FovClientSettings.reduceMotion()) {
            return;
        }
        PetBackAccessoryState state = PetBackAccessoryState.get();
        if (state.entries().isEmpty()) {
            return;
        }
        for (AbstractClientPlayer player : client.level.players()) {
            if (player == null
                    || player.isRemoved()
                    || player.isSpectator()
                    || player.isInvisible()
                    || player.isSleeping()
                    || player.isFallFlying()
                    || player.isInvisibleTo(client.player)) {
                continue;
            }
            Optional<BackEntry> opt = state.entryForPlayer(player.getUUID());
            if (opt.isEmpty()) {
                continue;
            }
            String style = opt.get().carrierStyle();
            int phase = player.tickCount + Math.abs(player.getId());
            if (PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK.equals(style)) {
                if (phase % 7 == 0) {
                    spawnBehindBack(client, player, true);
                }
            } else if (PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN.equals(style)) {
                if (phase % 11 == 0) {
                    spawnBehindBack(client, player, false);
                }
            } else if (PetBackAccessorySnapshot.isFrontCradle(style)) {
                if (player == client.player && client.options.getCameraType().isFirstPerson()) {
                    continue;
                }
                String species = opt.get().species();
                if (PetCarryMotionMath.isAquaticSpecies(species)) {
                    if (phase % 14 == 0) {
                        spawnInFrontOfChest(client, player, ParticleTypes.BUBBLE_POP);
                    }
                } else if (PetBackAccessorySnapshot.SPECIES_ALLAY.equals(species)) {
                    if (phase % 16 == 0) {
                        spawnInFrontOfChest(client, player, ParticleTypes.END_ROD);
                    }
                } else if (phase % 36 == 0) {
                    spawnInFrontOfChest(client, player, ParticleTypes.HEART);
                }
            }
        }
    }

    private static void spawnBehindBack(
            Minecraft client, AbstractClientPlayer player, boolean bubble) {
        double yawRad = Math.toRadians(player.yBodyRot);
        double backX = Math.sin(yawRad);
        double backZ = -Math.cos(yawRad);
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        double jitterX = (rng.nextDouble() - 0.5) * 0.30;
        double jitterZ = (rng.nextDouble() - 0.5) * 0.30;
        double px = player.getX() + backX * 0.46 + jitterX;
        double pz = player.getZ() + backZ * 0.46 + jitterZ;
        double py = player.getY() + (player.isCrouching() ? 1.05 : 1.32) + rng.nextDouble() * 0.24;
        if (bubble) {
            client.level.addParticle(ParticleTypes.BUBBLE_POP, px, py, pz, 0.0, 0.032, 0.0);
        } else {
            client.level.addParticle(ParticleTypes.END_ROD, px, py, pz, 0.0, 0.015, 0.0);
        }
    }

    private static void spawnInFrontOfChest(
            Minecraft client,
            AbstractClientPlayer player,
            net.minecraft.core.particles.SimpleParticleType type) {
        double yawRad = Math.toRadians(player.yBodyRot);
        double frontX = -Math.sin(yawRad);
        double frontZ = Math.cos(yawRad);
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        double jitterX = (rng.nextDouble() - 0.5) * 0.24;
        double jitterZ = (rng.nextDouble() - 0.5) * 0.24;
        // Offset hearts cleanly onto an outer upper halo so they never cover the player's or pet's face
        double sideX = Math.cos(yawRad);
        double sideZ = Math.sin(yawRad);
        double sideSign = rng.nextBoolean() ? 1.0 : -1.0;
        boolean isHeart = type == ParticleTypes.HEART;
        double sideOffset = isHeart ? sideSign * (0.36 + rng.nextDouble() * 0.16) : jitterX;
        double px = player.getX() + frontX * (isHeart ? -0.05 : 0.48) + sideX * sideOffset;
        double pz = player.getZ() + frontZ * (isHeart ? -0.05 : 0.48) + sideZ * sideOffset;
        double baseY = isHeart ? (player.isCrouching() ? 1.88 : 2.18) : (player.isCrouching() ? 0.98 : 1.22);
        double py = player.getY() + baseY + rng.nextDouble() * 0.22;
        client.level.addParticle(type, px, py, pz, 0.0, 0.022, 0.0);
    }
}
