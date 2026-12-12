package dev.fugu.rpg.hunt;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Outgoing plugin-message bridge ({@code fugu:boss_render_s2c}) implementing binary contract
 * {@code FBR1} v1 for 144fps client-side Ashvald rendering and HUD synchronization.
 */
public final class AshvaldCompanionBridge {
    public static final String CHANNEL = "fugu:boss_render_s2c";
    public static final byte[] MAGIC = {'F', 'B', 'R', '1'};
    public static final byte VERSION = 1;
    public static final byte KIND_CLEAR = 0;
    public static final byte KIND_STATE = 1;
    public static final double VIEW_RADIUS = 64.0d;

    public static final byte MOTION_IDLE = 0;
    public static final byte MOTION_WALK_DRAG = 1;
    public static final byte MOTION_DELAYED_CLEAVE = 2;
    public static final byte MOTION_DRAG_LUNGE = 3;
    public static final byte MOTION_FEINT_COUNTER = 4;
    public static final byte MOTION_DELAYED_ASH_PILLARS = 5;
    public static final byte MOTION_PHASE2_IGNITE = 6;
    public static final byte MOTION_SKY_METEOR_SLAM = 7;
    public static final byte MOTION_MOLTEN_JUDGMENT = 8;
    public static final byte MOTION_DEFEAT = 9;

    public static final int FLAG_MOLTEN_IGNITED = 1 << 0;
    public static final int FLAG_WEAPON_DRAGGING = 1 << 1;
    public static final int FLAG_STAGGER_WINDOW = 1 << 2;
    public static final int FLAG_SLASH_BURST = 1 << 3;

    public record StatePayload(
            UUID entityUuid,
            String bossId,
            String displayName,
            String subtitle,
            double x,
            double y,
            double z,
            float yawDeg,
            float speed,
            double currentHp,
            double maxHp,
            byte phase,
            byte motionId,
            int motionElapsedMs,
            int motionDurationMs,
            double targetX,
            double targetY,
            double targetZ,
            float cameraShake,
            byte flags,
            int eventSeq) {}

    private final JavaPlugin plugin;
    private final Set<UUID> trackedViewers = ConcurrentHashMap.newKeySet();
    private final AtomicInteger seq = new AtomicInteger(0);

    public AshvaldCompanionBridge(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public int nextEventSeq() {
        return seq.incrementAndGet();
    }

    public int currentEventSeq() {
        return seq.get();
    }

    /** Encodes a {@code FBR1} v1 CLEAR packet ({@code kind = 0}). */
    public static byte[] encodeClear() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(6);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(MAGIC);
            out.writeByte(VERSION);
            out.writeByte(KIND_CLEAR);
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode FBR1 CLEAR", ex);
        }
    }

    /** Encodes a {@code FBR1} v1 STATE packet ({@code kind = 1}) in big-endian order. */
    public static byte[] encodeState(StatePayload state) {
        if (state == null || state.entityUuid() == null) {
            throw new IllegalArgumentException("state and entityUuid must be non-null");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(192);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(MAGIC);
            out.writeByte(VERSION);
            out.writeByte(KIND_STATE);
            out.writeLong(state.entityUuid().getMostSignificantBits());
            out.writeLong(state.entityUuid().getLeastSignificantBits());
            out.writeUTF(nonNull(state.bossId()));
            out.writeUTF(nonNull(state.displayName()));
            out.writeUTF(nonNull(state.subtitle()));
            out.writeDouble(finite(state.x()));
            out.writeDouble(finite(state.y()));
            out.writeDouble(finite(state.z()));
            out.writeFloat(finiteFloat(state.yawDeg()));
            out.writeFloat(Math.max(0.0f, finiteFloat(state.speed())));
            out.writeDouble(Math.max(0.0d, finite(state.currentHp())));
            out.writeDouble(Math.max(1.0d, finite(state.maxHp())));
            out.writeByte(state.phase());
            out.writeByte(state.motionId());
            out.writeInt(Math.max(0, state.motionElapsedMs()));
            out.writeInt(Math.max(0, state.motionDurationMs()));
            out.writeDouble(finite(state.targetX()));
            out.writeDouble(finite(state.targetY()));
            out.writeDouble(finite(state.targetZ()));
            out.writeFloat(clamp01(state.cameraShake()));
            out.writeByte(state.flags());
            out.writeInt(state.eventSeq());
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode FBR1 STATE", ex);
        }
    }

    public void broadcastState(Location bossLocation, Collection<UUID> participants, StatePayload payload) {
        if (plugin == null || payload == null) {
            return;
        }
        byte[] stateBytes = encodeState(payload);
        Set<UUID> recipients = resolveRecipients(bossLocation, participants);
        for (UUID id : recipients) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                player.sendPluginMessage(plugin, CHANNEL, stateBytes);
            }
        }
        byte[] clearBytes = null;
        for (UUID prev : new HashSet<>(trackedViewers)) {
            if (!recipients.contains(prev)) {
                trackedViewers.remove(prev);
                Player player = Bukkit.getPlayer(prev);
                if (player != null && player.isOnline()) {
                    if (clearBytes == null) {
                        clearBytes = encodeClear();
                    }
                    player.sendPluginMessage(plugin, CHANNEL, clearBytes);
                }
            }
        }
        trackedViewers.addAll(recipients);
    }

    public void sendClear(Collection<UUID> participants) {
        if (plugin == null) {
            trackedViewers.clear();
            return;
        }
        byte[] clearBytes = encodeClear();
        Set<UUID> targets = new HashSet<>(trackedViewers);
        if (participants != null) {
            targets.addAll(participants);
        }
        trackedViewers.clear();
        for (UUID id : targets) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                player.sendPluginMessage(plugin, CHANNEL, clearBytes);
            }
        }
    }

    public void sendClearTo(Player player) {
        if (player == null) {
            return;
        }
        trackedViewers.remove(player.getUniqueId());
        if (plugin != null && player.isOnline()) {
            player.sendPluginMessage(plugin, CHANNEL, encodeClear());
        }
    }

    private static Set<UUID> resolveRecipients(Location bossLocation, Collection<UUID> participants) {
        Set<UUID> out = new HashSet<>();
        if (participants != null) {
            for (UUID id : participants) {
                Player p = Bukkit.getPlayer(id);
                if (p != null && p.isOnline()) {
                    out.add(id);
                }
            }
        }
        if (bossLocation != null && bossLocation.getWorld() != null) {
            double r2 = VIEW_RADIUS * VIEW_RADIUS;
            for (Player p : bossLocation.getWorld().getPlayers()) {
                if (p.isOnline() && p.getLocation().distanceSquared(bossLocation) <= r2) {
                    out.add(p.getUniqueId());
                }
            }
        }
        return out;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static double finite(double v) {
        return Double.isFinite(v) ? v : 0.0d;
    }

    private static float finiteFloat(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, v));
    }
}
