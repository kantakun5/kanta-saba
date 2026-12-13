package dev.fugu.lounge.cointoss;

import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * 3D world-space animated coin flip visual using {@link ItemDisplay} + {@link TextDisplay}.
 * Spawns at the midpoint between two duelists (or in front of a solo player), flips along a
 * parabolic arc with rapid pitch rotation, and settles tilted toward viewers on the winning face.
 */
public final class CoinTossVisuals {
    public static final NamespacedKey MODEL_COIN = new NamespacedKey("fugu_lounge", "cointoss_coin");
    public static final NamespacedKey MODEL_HEADS = new NamespacedKey("fugu_lounge", "cointoss_coin_heads");
    public static final NamespacedKey MODEL_TAILS = new NamespacedKey("fugu_lounge", "cointoss_coin_tails");
    public static final NamespacedKey TAG_FX = new NamespacedKey("fugu_lounge", "cointoss_fx");

    public static final int FLIGHT_TICKS = 32;
    public static final float MAX_ARC_HEIGHT = 2.15f;
    private static final float COIN_SCALE = 0.72f;

    private final Location anchor;
    private final float baseYawRad;
    private ItemDisplay coinDisplay;
    private TextDisplay labelDisplay;
    private boolean spawned;

    public CoinTossVisuals(Location anchor, float baseYawDeg) {
        this.anchor = Objects.requireNonNull(anchor, "anchor").clone();
        this.baseYawRad = (float) Math.toRadians(baseYawDeg);
    }

    public static ItemStack buildCoinItem(NamespacedKey modelKey) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setItemModel(modelKey);
            item.setItemMeta(meta);
        }
        return item;
    }

    public void spawn(Component initialLabel) {
        if (spawned) {
            updateLabel(initialLabel);
            return;
        }
        World world = anchor.getWorld();
        if (world == null) {
            return;
        }
        Location coinLoc = anchor.clone();
        coinLoc.setYaw(0f);
        coinLoc.setPitch(0f);
        coinDisplay = world.spawn(coinLoc, ItemDisplay.class, entity -> {
            entity.setPersistent(false);
            entity.setInvulnerable(true);
            entity.setGravity(false);
            entity.setItemStack(buildCoinItem(MODEL_COIN));
            entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            entity.setBrightness(new Display.Brightness(15, 15));
            entity.setInterpolationDuration(1);
            entity.setInterpolationDelay(0);
            entity.getPersistentDataContainer().set(TAG_FX, PersistentDataType.BYTE, (byte) 1);
            entity.setTransformation(buildTransform(0f, 0f, baseYawRad));
        });

        Location textLoc = anchor.clone().add(0.0, 1.05, 0.0);
        labelDisplay = world.spawn(textLoc, TextDisplay.class, entity -> {
            entity.setPersistent(false);
            entity.setInvulnerable(true);
            entity.setGravity(false);
            entity.setBillboard(Display.Billboard.CENTER);
            entity.setSeeThrough(false);
            entity.setShadowed(true);
            entity.setBackgroundColor(Color.fromARGB(170, 16, 20, 28));
            entity.setBrightness(new Display.Brightness(15, 15));
            entity.getPersistentDataContainer().set(TAG_FX, PersistentDataType.BYTE, (byte) 1);
            if (initialLabel != null) {
                entity.text(initialLabel);
            }
        });
        spawned = true;
    }

    public void updateLabel(Component text) {
        if (labelDisplay != null && labelDisplay.isValid() && text != null) {
            labelDisplay.text(text);
        }
    }

    /**
     * Animates the coin at tick {@code elapsedTick} in {@code [0..FLIGHT_TICKS]} toward {@code landedSide}.
     */
    public void renderFlightTick(int elapsedTick, CoinSide landedSide) {
        if (coinDisplay == null || !coinDisplay.isValid()) {
            return;
        }
        float t = Math.max(0f, Math.min(1f, (float) elapsedTick / (float) FLIGHT_TICKS));
        float arcY = MAX_ARC_HEIGHT * 4.0f * t * (1.0f - t);
        // Smooth ease-out spin: 4 full flips + target tilt (62 deg shows UP=HEADS clearly; 242 deg shows DOWN=TAILS clearly)
        float eased = 1.0f - (float) Math.pow(1.0f - t, 3.0);
        float settlePitch = (landedSide == CoinSide.HEADS)
                ? (float) Math.toRadians(62.0)
                : (float) Math.toRadians(242.0);
        float totalPitch = (float) (4.0 * 2.0 * Math.PI) + settlePitch;
        float pitch = totalPitch * eased;
        float yaw = baseYawRad + (float) (Math.PI * 0.5) * eased;

        coinDisplay.setInterpolationDuration(1);
        coinDisplay.setInterpolationDelay(0);
        coinDisplay.setTransformation(buildTransform(arcY, pitch, yaw));

        World world = anchor.getWorld();
        if (world != null) {
            Location fxLoc = anchor.clone().add(0.0, arcY, 0.0);
            if (elapsedTick == 0) {
                world.playSound(fxLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.45f);
                world.playSound(fxLoc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.9f, 1.3f);
                world.spawnParticle(Particle.END_ROD, fxLoc, 10, 0.15, 0.15, 0.15, 0.05);
            } else if (elapsedTick % 5 == 0 && elapsedTick < FLIGHT_TICKS) {
                float p = 1.0f + 0.8f * t;
                world.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.35f, p);
                world.spawnParticle(Particle.ELECTRIC_SPARK, fxLoc, 4, 0.12, 0.12, 0.12, 0.02);
            }
        }
    }

    /**
     * Gentle post-landing showcase hover so both players and spectators clearly see the winning emblem.
     */
    public void renderRevealTick(int revealTick, CoinSide landedSide) {
        if (coinDisplay == null || !coinDisplay.isValid()) {
            return;
        }
        float bob = 0.08f * (float) Math.sin(revealTick * 0.25);
        float settlePitch = (landedSide == CoinSide.HEADS)
                ? (float) Math.toRadians(62.0)
                : (float) Math.toRadians(242.0);
        float slowYaw = baseYawRad + (float) (Math.PI * 0.5) + (revealTick * 0.09f);
        coinDisplay.setInterpolationDuration(2);
        coinDisplay.setInterpolationDelay(0);
        coinDisplay.setTransformation(buildTransform(0.25f + bob, settlePitch, slowYaw));
    }

    public void playLandEffects(CoinSide landedSide, boolean matchWon) {
        World world = anchor.getWorld();
        if (world == null) {
            return;
        }
        Location fxLoc = anchor.clone().add(0.0, 0.35, 0.0);
        world.playSound(fxLoc, Sound.BLOCK_AMETHYST_CLUSTER_BREAK, 0.8f, landedSide == CoinSide.HEADS ? 1.6f : 1.15f);
        if (matchWon) {
            world.playSound(fxLoc, Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.25f);
            world.spawnParticle(Particle.TOTEM_OF_UNDYING, fxLoc, 28, 0.35, 0.35, 0.35, 0.18);
        } else {
            world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 14, 0.25, 0.25, 0.25, 0.08);
        }
    }

    public void despawn() {
        if (coinDisplay != null) {
            if (coinDisplay.isValid()) {
                coinDisplay.remove();
            }
            coinDisplay = null;
        }
        if (labelDisplay != null) {
            if (labelDisplay.isValid()) {
                labelDisplay.remove();
            }
            labelDisplay = null;
        }
        spawned = false;
    }

    private Transformation buildTransform(float yOffset, float pitchRad, float yawRad) {
        return new Transformation(
                new Vector3f(0f, yOffset, 0f),
                new AxisAngle4f(yawRad, 0f, 1f, 0f),
                new Vector3f(COIN_SCALE, COIN_SCALE, COIN_SCALE),
                new AxisAngle4f(pitchRad, 1f, 0f, 0f));
    }
}
