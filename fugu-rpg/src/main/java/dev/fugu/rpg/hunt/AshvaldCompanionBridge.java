package dev.fugu.rpg.hunt;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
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
    public static final String ZONE_CHANNEL = "fugu:ashvald_zones";
    public static final byte[] MAGIC = {'F', 'B', 'R', '1'};
    public static final byte VERSION = 1;
    public static final byte VERSION_V2 = 2;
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
    public static final byte MOTION_STAGGER_KNEEL = 10;
    public static final byte MOTION_ASH_VERTICAL_CLEAVE = 11;
    public static final byte MOTION_STOMP_THRUST = 12;
    public static final byte MOTION_INFERNO_WHIRLWIND = 13;
    public static final byte MOTION_CROSS_REND = 14;

    public static final int FLAG_MOLTEN_IGNITED = 1 << 0;
    public static final int FLAG_WEAPON_DRAGGING = 1 << 1;
    public static final int FLAG_STAGGER_WINDOW = 1 << 2;
    public static final int FLAG_SLASH_BURST = 1 << 3;
    public static final int FLAG_PARRY_FLASH = 1 << 4;
    public static final int FLAG_STANCE_BROKEN = 1 << 5;
    public static final int FLAG_AIRBORNE = 1 << 6;
    public static final int FLAG_HIT_FLINCH = 1 << 7;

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
    private boolean zonesVisible;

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

    /**
     * Encodes a {@code FBR1} v2 STATE packet: identical field layout to v1
     * (version byte {@code 2}), with {@code stance} and {@code maxStance}
     * floats appended after {@code eventSeq}.
     */
    public static byte[] encodeStateV2(StatePayload state, float stance, float maxStance) {
        if (state == null || state.entityUuid() == null) {
            throw new IllegalArgumentException("state and entityUuid must be non-null");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(200);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(MAGIC);
            out.writeByte(VERSION_V2);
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
            out.writeFloat(Math.max(0.0f, finiteFloat(stance)));
            out.writeFloat(Math.max(0.0f, finiteFloat(maxStance)));
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode FBR1 STATE v2", ex);
        }
    }

    public void broadcastState(Location bossLocation, Collection<UUID> participants, StatePayload payload) {
        if (plugin == null || payload == null) {
            return;
        }
        broadcastStateBytes(bossLocation, participants, encodeState(payload));
    }

    /**
     * Sends the v2 packet (with stance values) when {@code maxStance > 0};
     * otherwise falls back to the legacy v1 packet for compatibility.
     */
    public void broadcastState(
            Location bossLocation,
            Collection<UUID> participants,
            StatePayload payload,
            float stance,
            float maxStance) {
        if (plugin == null || payload == null) {
            return;
        }
        byte[] stateBytes = maxStance > 0.0f ? encodeStateV2(payload, stance, maxStance) : encodeState(payload);
        broadcastStateBytes(bossLocation, participants, stateBytes);
    }

    private void broadcastStateBytes(Location bossLocation, Collection<UUID> participants, byte[] stateBytes) {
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

    /** FAZ1 is a full replacement, including an empty list on impact or interruption. */
    void broadcastZones(UUID bossId, List<HuntTelegraph.Ring> rings) {
        if (plugin == null) {
            return;
        }
        List<HuntTelegraph.Ring> visible =
                rings.stream().filter(HuntTelegraph.Ring::companionDrawn).toList();
        if (visible.isEmpty() && !zonesVisible) {
            return;
        }
        List<Player> viewers = new ArrayList<>();
        boolean fallback = visible.size() > 32;
        for (UUID id : trackedViewers) {
            Player viewer = Bukkit.getPlayer(id);
            if (viewer == null || !viewer.isOnline()) {
                continue;
            }
            if (viewer.getListeningPluginChannels().contains(ZONE_CHANNEL)) {
                viewers.add(viewer);
            } else {
                fallback = true;
            }
        }
        // Older Companions must still get the warning. Use a single display path per ring.
        if (fallback || viewers.isEmpty()) {
            visible.forEach(HuntTelegraph.Ring::useWorldDisplay);
            visible = List.of();
        }
        zonesVisible = !visible.isEmpty();
        byte[] bytes = encodeZones(bossId, visible, Bukkit.getCurrentTick());
        for (Player viewer : viewers) {
            viewer.sendPluginMessage(plugin, ZONE_CHANNEL, bytes);
        }
    }

    static byte[] encodeZones(UUID bossId, List<HuntTelegraph.Ring> visible, int tick) {
        ByteBuffer out = ByteBuffer.allocate(21 + visible.size() * 61);
        out.putInt(0x46415A31).putLong(bossId.getMostSignificantBits()).putLong(bossId.getLeastSignificantBits());
        out.put((byte) visible.size());
        for (HuntTelegraph.Ring ring : visible) {
            var spec = ring.spec();
            byte shape = switch (spec.shape()) {
                case CIRCLE -> 0;
                case CONE -> 1;
                case LINE -> 2;
                case DONUT -> 3;
            };
            out.put(shape).putDouble(spec.anchor().getX()).putDouble(ring.groundY()).putDouble(spec.anchor().getZ());
            out.putDouble(spec.dirX()).putDouble(spec.dirZ());
            out.putDouble(spec.primarySize()).putDouble(spec.secondarySize());
            out.putShort((short) ring.elapsedTicks(tick)).putShort((short) ring.durationTicks());
        }
        return out.array();
    }

    public void sendClear(Collection<UUID> participants) {
        zonesVisible = false;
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
                if (p != null && p.isOnline() && bossLocation != null && p.getWorld() == bossLocation.getWorld()) {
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
