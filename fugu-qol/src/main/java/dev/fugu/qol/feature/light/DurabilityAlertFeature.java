package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Q-01 DurabilityAlert (B-243a §3.1): at {@code <= 10%} remaining durability, warn via ActionBar
 * plus a light SE only (never chat), with a per-item 5s cooldown keyed by
 * {@code (playerUuid, invSlot, itemImmutableFingerprint)}.
 *
 * <p>Identity contract (P2-3): items are identified by an immutable fingerprint that excludes the
 * four Bridge-managed PDC keys and Bridge lore, never by reference equality. A damage observation
 * binds {@code sessionId} + {@code inventoryEpoch} and the expected post-damage value; on the next
 * tick the alert fires only when exactly one candidate slot still matches fingerprint, expected
 * raw damage, and non-broken state.
 */
public final class DurabilityAlertFeature implements Listener {

    public static final double ALERT_RATIO = 0.10;
    public static final long COOLDOWN_MS = 5_000L;

    static final Set<String> BRIDGE_PDC_KEYS =
            Set.of(
                    "fuguenchantbridge:unbreaking_base_max",
                    "fuguenchantbridge:binding_deaths_left",
                    "fuguenchantbridge:infinity_uses_used",
                    "fuguenchantbridge:stat_lore_sig");

    /** Candidate inventory slots: held slot is added dynamically; 40 = offhand, 36..39 = armor. */
    static final List<Integer> FIXED_CANDIDATE_SLOTS = List.of(40, 36, 37, 38, 39);

    private static final String BRIDGE_LORE_HEADER_FULL = "✦ 実効";
    private static final String BRIDGE_LORE_HEADER_COMPACT = "✦ エンチャント";
    private static final String BRIDGE_LORE_FOOTER = "※ 攻撃・ツールはメイン+オフ合算 / 防御は防具+手合算";

    /** Immutable individual fingerprint (Bridge-managed state excluded by construction). */
    public record Fingerprint(
            String material,
            Map<String, Integer> enchants,
            String customName,
            Map<String, String> pdc,
            List<String> lore) {

        public Fingerprint {
            Objects.requireNonNull(material, "material");
            Map<String, Integer> sortedEnchants = new TreeMap<>();
            if (enchants != null) {
                enchants.forEach((k, v) -> sortedEnchants.put(k == null ? "" : k, v == null ? 0 : v));
            }
            enchants = Collections.unmodifiableMap(sortedEnchants);
            customName = customName == null ? "" : customName;
            Map<String, String> sortedPdc = new TreeMap<>();
            if (pdc != null) {
                pdc.forEach(
                        (k, v) -> {
                            if (k != null && !isBridgePdcKey(k)) {
                                sortedPdc.put(k, v == null ? "" : v);
                            }
                        });
            }
            pdc = Collections.unmodifiableMap(sortedPdc);
            lore = lore == null ? List.of() : List.copyOf(withoutBridgeLore(lore));
        }

        /** Deterministic canonical form used in cooldown keys and equality diagnostics. */
        public String canonical() {
            StringBuilder sb = new StringBuilder();
            sb.append(material).append('|').append(customName).append('|');
            enchants.forEach((k, v) -> sb.append(k).append('=').append(v).append(','));
            sb.append('|');
            pdc.forEach((k, v) -> sb.append(k).append('=').append(v).append(','));
            sb.append('|');
            for (String line : lore) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    static boolean isBridgePdcKey(String namespacedKey) {
        return namespacedKey != null && BRIDGE_PDC_KEYS.contains(namespacedKey);
    }

    /**
     * Removes the Bridge lore block (header line through footer line, inclusive) and any stray
     * line carrying the Bridge header/footer markers. Other plugins' lore is preserved verbatim.
     */
    static List<String> withoutBridgeLore(List<String> lore) {
        if (lore == null || lore.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        boolean inBridgeBlock = false;
        for (String line : lore) {
            String text = line == null ? "" : line;
            boolean header = text.contains(BRIDGE_LORE_HEADER_FULL) || text.contains(BRIDGE_LORE_HEADER_COMPACT);
            boolean footer = text.contains(BRIDGE_LORE_FOOTER);
            if (header) {
                inBridgeBlock = true;
                continue;
            }
            if (inBridgeBlock) {
                if (footer) {
                    inBridgeBlock = false;
                }
                continue;
            }
            if (footer) {
                continue;
            }
            out.add(text);
        }
        return out;
    }

    /** One candidate slot as seen at re-check time. */
    public record SlotView(Optional<Fingerprint> fingerprint, int rawDamage, boolean present) {}

    /** Damage-event gate: positive damage that does not reach (break) the item this hit. */
    public static boolean shouldRecord(int eventDamage, int rawDamage, int rawMaxDamage) {
        return eventDamage > 0 && rawMaxDamage > 0 && rawDamage + eventDamage < rawMaxDamage;
    }

    public static double remainingRatio(int rawDamage, int rawMaxDamage) {
        if (rawMaxDamage <= 0) {
            return Double.NaN;
        }
        double ratio = 1.0 - ((double) rawDamage / (double) rawMaxDamage);
        return Math.max(0.0, Math.min(1.0, ratio));
    }

    public static boolean isAlertDue(double remainingRatio) {
        return Double.isFinite(remainingRatio) && remainingRatio >= 0.0 && remainingRatio <= ALERT_RATIO;
    }

    /**
     * Strictly-unique next-tick match: exactly one candidate slot must be present, fingerprint
     * equal, and carrying exactly the expected post-damage raw value. Zero or ambiguous = no alert.
     */
    public static OptionalInt findUniqueMatch(
            Fingerprint expectedFingerprint, Map<Integer, Integer> expectedAfterDamageBySlot, Map<Integer, SlotView> current) {
        if (expectedFingerprint == null || expectedAfterDamageBySlot == null || current == null) {
            return OptionalInt.empty();
        }
        OptionalInt found = OptionalInt.empty();
        int matches = 0;
        for (Map.Entry<Integer, Integer> entry : expectedAfterDamageBySlot.entrySet()) {
            SlotView view = current.get(entry.getKey());
            if (view == null || !view.present() || view.fingerprint().isEmpty()) {
                continue;
            }
            if (!view.fingerprint().get().equals(expectedFingerprint)) {
                continue;
            }
            if (view.rawDamage() != entry.getValue()) {
                continue;
            }
            matches++;
            found = OptionalInt.of(entry.getKey());
        }
        return matches == 1 ? found : OptionalInt.empty();
    }

    /** Per-player 5s cooldown keyed by {@code (playerUuid, invSlot, fingerprint)}. */
    static final class CooldownTracker {
        private final ConcurrentHashMap<String, Long> lastByKey = new ConcurrentHashMap<>();

        boolean tryAcquire(UUID playerId, int invSlot, Fingerprint fingerprint, long nowMs) {
            String key = playerId + "|" + invSlot + "|" + fingerprint.canonical();
            Long last = lastByKey.get(key);
            if (last != null && nowMs - last < COOLDOWN_MS) {
                return false;
            }
            lastByKey.put(key, nowMs);
            if (lastByKey.size() > 4096) {
                lastByKey.entrySet().removeIf(e -> nowMs - e.getValue() >= COOLDOWN_MS);
            }
            return true;
        }
    }

    record Pending(
            UUID sessionId, long inventoryEpoch, Fingerprint fingerprint, Map<Integer, Integer> expectedBySlot) {}

    private final Plugin plugin;
    private final Supplier<QolConfig> configSupplier;
    private final PlayerPrefsStore prefs;
    private final LightQolPorts.DurabilityPort durability;
    private final BooleanSupplier intakeOpenSupplier;
    private final CooldownTracker cooldowns = new CooldownTracker();
    private final ConcurrentHashMap<UUID, UUID> sessionByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, AtomicLong> epochByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Pending> pendingByPlayer = new ConcurrentHashMap<>();

    public DurabilityAlertFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            LightQolPorts.DurabilityPort durability) {
        this(plugin, configSupplier, prefs, durability, () -> true);
    }

    /** Intake-supplying variant: recording and next-tick alert both require an open intake. */
    public DurabilityAlertFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            LightQolPorts.DurabilityPort durability,
            BooleanSupplier intakeOpenSupplier) {
        this.plugin = plugin;
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.prefs = prefs;
        this.durability = durability == null ? LightQolPorts.DurabilityPort.FAIL_CLOSED : durability;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    public UUID sessionIdOf(UUID playerId) {
        return playerId == null ? null : sessionByPlayer.get(playerId);
    }

    public long inventoryEpochOf(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        AtomicLong epoch = epochByPlayer.get(playerId);
        return epoch == null ? 0L : epoch.get();
    }

    public void bumpInventoryEpoch(UUID playerId) {
        if (playerId != null) {
            epochByPlayer.computeIfAbsent(playerId, ignored -> new AtomicLong(0L)).incrementAndGet();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sessionByPlayer.put(id, UUID.randomUUID());
        epochByPlayer.put(id, new AtomicLong(0L));
        pendingByPlayer.remove(id);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        bumpInventoryEpoch(id);
        sessionByPlayer.remove(id);
        pendingByPlayer.remove(id);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            bumpInventoryEpoch(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            bumpInventoryEpoch(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwapHand(PlayerSwapHandItemsEvent event) {
        bumpInventoryEpoch(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        bumpInventoryEpoch(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        bumpInventoryEpoch(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onArmorChange(PlayerArmorChangeEvent event) {
        bumpInventoryEpoch(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemBreak(PlayerItemBreakEvent event) {
        bumpInventoryEpoch(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemMend(PlayerItemMendEvent event) {
        bumpInventoryEpoch(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        bumpInventoryEpoch(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        Player player = event.getPlayer();
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q01_DURABILITY_ALERT, player.getUniqueId(), player.getWorld().getName(), intakeOpenSupplier)) {
            return;
        }
        int damage = event.getDamage();
        if (damage <= 0) {
            return;
        }
        ItemStack damaged = event.getItem();
        Optional<Fingerprint> fingerprint = fingerprintOf(damaged);
        if (fingerprint.isEmpty()) {
            return;
        }
        Map<Integer, Integer> expectedBySlot = new LinkedHashMap<>();
        for (int slot : candidateSlots(player)) {
            ItemStack stack = slotItem(player, slot);
            if (stack == null || stack.getType() == Material.AIR) {
                continue;
            }
            Optional<Fingerprint> slotFp = fingerprintOf(stack);
            if (slotFp.isEmpty() || !slotFp.get().equals(fingerprint.get())) {
                continue;
            }
            int rawDamage = rawDamageOf(stack);
            int rawMax = rawMaxOf(stack);
            if (!shouldRecord(damage, rawDamage, rawMax)) {
                continue;
            }
            // Same-tick repeated damage to one slot overwrites with the newest expected value.
            expectedBySlot.put(slot, rawDamage + damage);
        }
        if (expectedBySlot.isEmpty()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        UUID sessionId = sessionByPlayer.computeIfAbsent(playerId, ignored -> UUID.randomUUID());
        Pending pending =
                new Pending(
                        sessionId, inventoryEpochOf(playerId), fingerprint.get(), Map.copyOf(expectedBySlot));
        pendingByPlayer.put(playerId, pending);
        LightFeatureSupport.runNextTick(plugin, () -> evaluate(playerId));
    }

    /** Next-tick re-check; also directly unit-testable through the pure helpers above. */
    void evaluate(UUID playerId) {
        Pending pending = pendingByPlayer.remove(playerId);
        if (pending == null) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!pending.sessionId().equals(sessionByPlayer.get(playerId))) {
            return;
        }
        if (pending.inventoryEpoch() != inventoryEpochOf(playerId)) {
            return;
        }
        // Next-tick gate re-check: feature/world/pref/intake may have changed since recording.
        String worldName;
        try {
            worldName = player.getWorld() == null ? null : player.getWorld().getName();
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q01_DURABILITY_ALERT, playerId, worldName, intakeOpenSupplier)) {
            return;
        }
        Map<Integer, SlotView> current = new LinkedHashMap<>();
        for (int slot : pending.expectedBySlot().keySet()) {
            ItemStack stack = slotItem(player, slot);
            if (stack == null || stack.getType() == Material.AIR) {
                current.put(slot, new SlotView(Optional.empty(), -1, false));
            } else {
                current.put(slot, new SlotView(fingerprintOf(stack), rawDamageOf(stack), true));
            }
        }
        OptionalInt unique = findUniqueMatch(pending.fingerprint(), pending.expectedBySlot(), current);
        if (unique.isEmpty()) {
            return;
        }
        int slot = unique.getAsInt();
        // UNKNOWN inspections are skipped (no alert): the raw vanilla damage ratio must never
        // be substituted here, because Bridge-adjusted max durability makes it wrong. Profile S
        // supplies the vanilla ratio through the port itself (OK), so no fallback is needed.
        LightQolPorts.DurabilityPort.Inspection inspection;
        try {
            inspection = durability.inspectPlayerSlot(playerId, slot);
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        if (inspection == null || !inspection.isOk()) {
            return;
        }
        double ratio = inspection.remainingRatio();
        if (!isAlertDue(ratio)) {
            return;
        }
        if (!cooldowns.tryAcquire(playerId, slot, pending.fingerprint(), System.currentTimeMillis())) {
            return;
        }
        int percent = (int) Math.round(ratio * 100.0);
        player.sendActionBar("§e耐久が残りわずかです (" + percent + "%)");
        try {
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.4f, 1.2f);
        } catch (RuntimeException ignored) {
            // Sound failure must never break gameplay.
        }
    }

    static List<Integer> candidateSlots(Player player) {
        List<Integer> slots = new ArrayList<>(FIXED_CANDIDATE_SLOTS.size() + 1);
        slots.add(player.getInventory().getHeldItemSlot());
        slots.addAll(FIXED_CANDIDATE_SLOTS);
        return slots;
    }

    static ItemStack slotItem(Player player, int slot) {
        try {
            return player.getInventory().getItem(slot);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Builds the immutable fingerprint from a live stack (empty for AIR / unreadable meta). */
    static Optional<Fingerprint> fingerprintOf(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR) {
            return Optional.empty();
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return Optional.of(new Fingerprint(stack.getType().name(), Map.of(), "", Map.of(), List.of()));
            }
            Map<String, Integer> enchants = new TreeMap<>();
            meta.getEnchants().forEach((ench, level) -> enchants.put(ench.getKey().toString(), level));
            String customName = "";
            try {
                if (meta.hasDisplayName() && meta.getDisplayName() != null) {
                    customName = meta.getDisplayName();
                }
            } catch (RuntimeException ignored) {
                customName = "";
            }
            List<String> lore;
            try {
                lore = meta.getLore() == null ? List.of() : meta.getLore();
            } catch (RuntimeException ignored) {
                lore = List.of();
            }
            return Optional.of(
                    new Fingerprint(stack.getType().name(), enchants, customName, pdcStrings(meta), lore));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    static Map<String, String> pdcStrings(ItemMeta meta) {
        Map<String, String> out = new TreeMap<>();
        PersistentDataContainer pdc;
        try {
            pdc = meta.getPersistentDataContainer();
        } catch (RuntimeException ex) {
            return out;
        }
        if (pdc == null) {
            return out;
        }
        for (NamespacedKey key : pdc.getKeys()) {
            String namespaced = key.toString();
            if (isBridgePdcKey(namespaced)) {
                continue;
            }
            String value = readPdcValue(pdc, key);
            if (value != null) {
                out.put(namespaced, value);
            }
        }
        return out;
    }

    private static String readPdcValue(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            String s = pdc.get(key, PersistentDataType.STRING);
            if (s != null) {
                return "s:" + s;
            }
            Integer i = pdc.get(key, PersistentDataType.INTEGER);
            if (i != null) {
                return "i:" + i;
            }
            Long l = pdc.get(key, PersistentDataType.LONG);
            if (l != null) {
                return "l:" + l;
            }
            Short sh = pdc.get(key, PersistentDataType.SHORT);
            if (sh != null) {
                return "h:" + sh;
            }
            Byte b = pdc.get(key, PersistentDataType.BYTE);
            if (b != null) {
                return "b:" + b;
            }
            Float f = pdc.get(key, PersistentDataType.FLOAT);
            if (f != null) {
                return "f:" + f;
            }
            Double d = pdc.get(key, PersistentDataType.DOUBLE);
            if (d != null) {
                return "d:" + d;
            }
            byte[] bytes = pdc.get(key, PersistentDataType.BYTE_ARRAY);
            if (bytes != null) {
                return "ba:" + Base64.getEncoder().encodeToString(bytes);
            }
            int[] ints = pdc.get(key, PersistentDataType.INTEGER_ARRAY);
            if (ints != null) {
                return "ia:" + java.util.Arrays.toString(ints);
            }
            long[] longs = pdc.get(key, PersistentDataType.LONG_ARRAY);
            if (longs != null) {
                return "la:" + java.util.Arrays.toString(longs);
            }
        } catch (RuntimeException ignored) {
            // Unreadable typed value: fall through to the presence marker below.
        }
        return "present";
    }

    static int rawDamageOf(ItemStack stack) {
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof Damageable damageable) {
                return damageable.getDamage();
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return 0;
    }

    static int rawMaxOf(ItemStack stack) {
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof Damageable damageable && damageable.hasMaxDamage()) {
                int max = damageable.getMaxDamage();
                if (max > 0) {
                    return max;
                }
            }
        } catch (RuntimeException ignored) {
            // fall through to the material durability
        }
        try {
            return stack.getType().getMaxDurability();
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    /** HumanEntity helper kept for symmetry with future inventory-entry handlers. */
    static Optional<UUID> playerIdOf(HumanEntity entity) {
        return entity instanceof Player player ? Optional.of(player.getUniqueId()) : Optional.empty();
    }
}
