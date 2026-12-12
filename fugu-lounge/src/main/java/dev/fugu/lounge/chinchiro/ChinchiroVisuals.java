package dev.fugu.lounge.chinchiro;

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
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 3D world-space Chinchirorin bowl + 3 bouncing dice + overhead TextDisplay renderer.
 */
public final class ChinchiroVisuals {
    public static final NamespacedKey MODEL_BOWL = new NamespacedKey("fugu_lounge", "chinchiro_bowl");
    public static final NamespacedKey MODEL_DIE = new NamespacedKey("fugu_lounge", "chinchiro_die");
    public static final NamespacedKey TAG_FX = new NamespacedKey("fugu_lounge", "chinchiro_fx");

    public static final int ROLL_TICKS = 26;
    private static final float BOWL_SCALE = 1.35f;
    private static final float DIE_SCALE = 0.27f;

    // Rest offsets for the 3 dice inside the bowl floor (triangular cluster)
    private static final float[][] REST_OFFSETS = new float[][] {
        {-0.14f, -0.09f},
        {0.15f, -0.06f},
        {0.00f, 0.14f},
    };
    private static final float[] REST_YAWS = new float[] {0.22f, -0.35f, 0.48f};

    private final Location anchor;
    private final float baseYawRad;
    private ItemDisplay bowlDisplay;
    private final ItemDisplay[] dieDisplays = new ItemDisplay[3];
    private TextDisplay labelDisplay;
    private boolean spawned;

    public ChinchiroVisuals(Location anchor, float baseYawDeg) {
        this.anchor = Objects.requireNonNull(anchor, "anchor").clone();
        this.baseYawRad = (float) Math.toRadians(baseYawDeg);
    }

    public static ItemStack buildModelItem(NamespacedKey modelKey) {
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
        Location baseLoc = anchor.clone();
        baseLoc.setYaw(0f);
        baseLoc.setPitch(0f);

        bowlDisplay = world.spawn(baseLoc, ItemDisplay.class, entity -> {
            entity.setPersistent(false);
            entity.setInvulnerable(true);
            entity.setGravity(false);
            entity.setItemStack(buildModelItem(MODEL_BOWL));
            entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            entity.setBrightness(new Display.Brightness(15, 15));
            entity.setInterpolationDuration(1);
            entity.setInterpolationDelay(0);
            entity.getPersistentDataContainer().set(TAG_FX, PersistentDataType.BYTE, (byte) 1);
            Quaternionf yawQ = new Quaternionf().rotateY(baseYawRad);
            entity.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    yawQ,
                    new Vector3f(BOWL_SCALE, BOWL_SCALE, BOWL_SCALE),
                    new Quaternionf()));
        });

        for (int i = 0; i < 3; i++) {
            final int idx = i;
            dieDisplays[i] = world.spawn(baseLoc, ItemDisplay.class, entity -> {
                entity.setPersistent(false);
                entity.setInvulnerable(true);
                entity.setGravity(false);
                entity.setItemStack(buildModelItem(MODEL_DIE));
                entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                entity.setBrightness(new Display.Brightness(15, 15));
                entity.setInterpolationDuration(1);
                entity.setInterpolationDelay(0);
                entity.getPersistentDataContainer().set(TAG_FX, PersistentDataType.BYTE, (byte) 1);
                entity.setTransformation(buildDieTransform(
                        REST_OFFSETS[idx][0], -0.34f, REST_OFFSETS[idx][1],
                        faceUpQuaternion(idx + 1, baseYawRad + REST_YAWS[idx])));
            });
        }

        Location textLoc = anchor.clone().add(0.0, 0.92, 0.0);
        labelDisplay = world.spawn(textLoc, TextDisplay.class, entity -> {
            entity.setPersistent(false);
            entity.setInvulnerable(true);
            entity.setGravity(false);
            entity.setBillboard(Display.Billboard.CENTER);
            entity.setSeeThrough(false);
            entity.setShadowed(true);
            entity.setBackgroundColor(Color.fromARGB(175, 18, 16, 24));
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
     * Animates the 3 dice tumbling inside the bowl at {@code elapsedTick} in {@code [0..ROLL_TICKS]}.
     */
    public void renderRollTick(int elapsedTick, ChinchiroHand hand) {
        if (!spawned || hand == null) {
            return;
        }
        float t = Math.max(0f, Math.min(1f, (float) elapsedTick / (float) ROLL_TICKS));
        float eased = 1.0f - (float) Math.pow(1.0f - t, 2.6);
        int[] vals = new int[] {hand.d1(), hand.d2(), hand.d3()};

        // Inner bowl floor sits at ~-0.36 relative to bowl center (model floor y=1.9/16 with scale 1.35)
        float floorY = -0.35f;

        for (int i = 0; i < 3; i++) {
            ItemDisplay die = dieDisplays[i];
            if (die == null || !die.isValid()) {
                continue;
            }
            boolean isShonbenDie = hand.shonben() && i == 2;
            float restX = isShonbenDie ? 0.78f : REST_OFFSETS[i][0];
            float restZ = isShonbenDie ? 0.24f : REST_OFFSETS[i][1];

            // Rotate rest offsets by baseYawRad so cluster aligns with players
            float cosY = (float) Math.cos(baseYawRad);
            float sinY = (float) Math.sin(baseYawRad);
            float worldRestX = restX * cosY - restZ * sinY;
            float worldRestZ = restX * sinY + restZ * cosY;

            // Spiral/bounce entry from above the bowl
            float swirlAngle = baseYawRad + i * 2.094f + (1.0f - eased) * 7.5f;
            float swirlRadius = (1.0f - eased) * 0.28f;
            float curX = worldRestX * eased + (float) Math.cos(swirlAngle) * swirlRadius;
            float curZ = worldRestZ * eased + (float) Math.sin(swirlAngle) * swirlRadius;

            float curY;
            if (isShonbenDie) {
                // Arc over the bowl rim and drop outside
                float arc = (float) Math.sin(t * Math.PI) * 0.65f;
                curY = floorY + (1.0f - t) * 0.55f + arc - t * 0.28f;
            } else {
                // Damped double bounce inside the bowl
                float drop = (1.0f - eased) * 0.62f;
                float bounce = (float) Math.abs(Math.sin(t * Math.PI * 2.5)) * (float) Math.pow(1.0f - t, 1.5) * 0.32f;
                curY = floorY + drop + bounce;
            }

            Quaternionf targetRot = faceUpQuaternion(vals[i], baseYawRad + REST_YAWS[i]);
            Quaternionf curRot;
            if (t >= 0.96f) {
                curRot = targetRot;
            } else {
                float spinFactor = (1.0f - eased) * (float) (Math.PI * 5.0);
                Quaternionf tumble = new Quaternionf()
                        .rotateX(spinFactor * (1.1f + i * 0.25f))
                        .rotateY(spinFactor * (0.9f - i * 0.15f))
                        .rotateZ(spinFactor * (0.7f + i * 0.2f));
                curRot = new Quaternionf(tumble).slerp(targetRot, eased);
            }

            die.setInterpolationDuration(1);
            die.setInterpolationDelay(0);
            die.setTransformation(buildDieTransform(curX, curY, curZ, curRot));
        }

        World world = anchor.getWorld();
        if (world != null) {
            if (elapsedTick == 0) {
                world.playSound(anchor, Sound.ENTITY_ITEM_FRAME_ROTATE_ITEM, 0.9f, 1.35f);
            } else if (elapsedTick == 7 || elapsedTick == 14) {
                world.playSound(anchor, Sound.BLOCK_WOOD_STEP, 0.85f, 1.35f + (elapsedTick == 14 ? 0.15f : 0f));
                world.spawnParticle(Particle.CRIT, anchor.clone().add(0.0, -0.15, 0.0), 4, 0.18, 0.08, 0.18, 0.02);
            } else if (elapsedTick == 21) {
                world.playSound(anchor, Sound.BLOCK_BAMBOO_WOOD_BUTTON_CLICK_ON, 0.9f, 1.25f);
            }
        }
    }

    public void playHandEffect(ChinchiroHand hand) {
        World world = anchor.getWorld();
        if (world == null || hand == null) {
            return;
        }
        Location fxLoc = anchor.clone().add(0.0, 0.15, 0.0);
        if (hand.rank() == ChinchiroRank.PINZORO) {
            world.playSound(anchor, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.15f);
            world.spawnParticle(Particle.TOTEM_OF_UNDYING, fxLoc, 35, 0.45, 0.45, 0.45, 0.12);
            world.spawnParticle(Particle.FIREWORK, fxLoc, 20, 0.35, 0.35, 0.35, 0.08);
        } else if (hand.isHighRank()) {
            world.playSound(anchor, Sound.ENTITY_PLAYER_LEVELUP, 0.95f, 1.25f);
            world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 22, 0.35, 0.3, 0.35, 0.05);
            world.spawnParticle(Particle.END_ROD, fxLoc, 10, 0.25, 0.25, 0.25, 0.04);
        } else if (hand.isBustRank()) {
            world.playSound(anchor, Sound.ENTITY_VILLAGER_NO, 0.95f, 0.8f);
            world.spawnParticle(Particle.SMOKE, fxLoc, 18, 0.3, 0.2, 0.3, 0.03);
        } else if (hand.rank() == ChinchiroRank.NORMAL) {
            world.playSound(anchor, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.15f);
            world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 10, 0.25, 0.2, 0.25, 0.03);
        } else {
            world.playSound(anchor, Sound.BLOCK_NOTE_BLOCK_BASS, 0.75f, 0.9f);
        }
    }

    public void despawn() {
        if (bowlDisplay != null && bowlDisplay.isValid()) {
            bowlDisplay.remove();
        }
        for (int i = 0; i < dieDisplays.length; i++) {
            if (dieDisplays[i] != null && dieDisplays[i].isValid()) {
                dieDisplays[i].remove();
            }
            dieDisplays[i] = null;
        }
        if (labelDisplay != null && labelDisplay.isValid()) {
            labelDisplay.remove();
        }
        bowlDisplay = null;
        labelDisplay = null;
        spawned = false;
    }

    /**
     * Returns the exact quaternion that rotates the standard die model
     * (up=1, down=6, north=2, south=5, east=3, west=4) so {@code faceValue} faces UP (+Y),
     * rotated by {@code yawRad} around Y.
     */
    static Quaternionf faceUpQuaternion(int faceValue, float yawRad) {
        Quaternionf q = new Quaternionf().rotateY(yawRad);
        float halfPi = (float) (Math.PI / 2.0);
        return switch (faceValue) {
            case 1 -> q;
            case 6 -> q.rotateX((float) Math.PI);
            case 2 -> q.rotateX(halfPi);
            case 5 -> q.rotateX(-halfPi);
            case 3 -> q.rotateZ(halfPi);
            case 4 -> q.rotateZ(-halfPi);
            default -> q;
        };
    }

    private static Transformation buildDieTransform(float tx, float ty, float tz, Quaternionf rot) {
        return new Transformation(
                new Vector3f(tx, ty, tz),
                rot,
                new Vector3f(DIE_SCALE, DIE_SCALE, DIE_SCALE),
                new Quaternionf());
    }
}
