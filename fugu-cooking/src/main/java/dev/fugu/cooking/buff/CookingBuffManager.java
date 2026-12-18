package dev.fugu.cooking.buff;

import dev.fugu.cooking.buff.BuffProtectionLogic.ActiveEffect;
import dev.fugu.cooking.buff.BuffProtectionLogic.RemovalPlan;
import dev.fugu.cooking.buff.BuffProtectionLogic.SatietyTickResult;
import dev.fugu.cooking.buff.BuffProtectionLogic.TrackedEffect;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingKeys;
import dev.fugu.cooking.items.CookingItems;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Enforces the 1-slot cooking buff system with higher potion/beacon protection,
 * safe {@code HEALTH_BOOST} cleanup, feast gathering duration extensions, and satiety tracking.
 */
public final class CookingBuffManager {
    private static final int EXPIRY_TASK_PERIOD_TICKS = 40;

    public static final class ActiveCookingBuff {
        private final String dishId;
        private final String displayName;
        private final int stars;
        private int remainingTicks;
        private long lastSyncTick;
        private final boolean satiety;
        private final boolean bizarre;
        private int satietyCounter;
        private final Map<String, TrackedEffect> trackedEffects;

        ActiveCookingBuff(
                String dishId,
                String displayName,
                int stars,
                int remainingTicks,
                long lastSyncTick,
                boolean satiety,
                boolean bizarre,
                Map<String, TrackedEffect> trackedEffects) {
            this.dishId = dishId;
            this.displayName = displayName;
            this.stars = stars;
            this.remainingTicks = Math.max(0, remainingTicks);
            this.lastSyncTick = lastSyncTick;
            this.satiety = satiety;
            this.bizarre = bizarre;
            this.trackedEffects = new LinkedHashMap<>(trackedEffects);
        }

        public String dishId() { return dishId; }
        public String displayName() { return displayName; }
        public int stars() { return stars; }
        public int remainingTicks() { return remainingTicks; }
        public boolean satiety() { return satiety; }
        public boolean bizarre() { return bizarre; }
        public Map<String, TrackedEffect> trackedEffects() { return Map.copyOf(trackedEffects); }
        public Map<String, ActiveEffect> appliedEffects() { return toActiveEffectMap(trackedEffects); }
    }

    public record ApplyResult(
            List<BuffSpec> applied,
            List<String> protectedEffects,
            boolean replacedPrevious,
            boolean satietyEnabled) {}

    private static final Map<String, PotionEffectType> NAME_TO_TYPE = buildEffectMap();
    private static final Map<PotionEffectType, String> TYPE_TO_NAME = invertEffectMap(NAME_TO_TYPE);

    private final Plugin plugin;
    private final java.util.function.BooleanSupplier bossDishesEnabled;
    private final Map<UUID, ActiveCookingBuff> activeByPlayer = new HashMap<>();
    private BukkitTask expiryTask;

    public CookingBuffManager(Plugin plugin) {
        this(plugin, () -> false);
    }

    /**
     * @param bossDishesEnabled {@code boss-dishes.enabled} の供給元（null の場合は常時OFF）。
     *        ゲートOFF時はボス料理のアイテムがあっても対ボス効果を適用しない（P2-2）。
     */
    public CookingBuffManager(Plugin plugin, java.util.function.BooleanSupplier bossDishesEnabled) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.bossDishesEnabled = bossDishesEnabled != null ? bossDishesEnabled : () -> false;
    }

    /** 現在のボス料理ゲート状態（例外時は安全側でOFF）。 */
    public boolean bossDishesEnabled() {
        try {
            return bossDishesEnabled.getAsBoolean();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public void start() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            restorePlayer(player);
        }
        if (expiryTask == null) {
            expiryTask = plugin.getServer().getScheduler().runTaskTimer(
                    plugin, this::tickExpiration, EXPIRY_TASK_PERIOD_TICKS, EXPIRY_TASK_PERIOD_TICKS);
        }
    }

    public void stop() {
        if (expiryTask != null) {
            expiryTask.cancel();
            expiryTask = null;
        }
        long nowTick = currentServerTick();
        for (Map.Entry<UUID, ActiveCookingBuff> entry : activeByPlayer.entrySet()) {
            Player online = plugin.getServer().getPlayer(entry.getKey());
            if (online != null && online.isOnline()) {
                ActiveCookingBuff active = entry.getValue();
                syncOnlineBuff(active, nowTick);
                if (active.remainingTicks > 0) {
                    writePlayerPdc(online, active);
                } else {
                    clearPlayerPdc(online);
                }
            }
        }
        // Preserve player PDC across restarts so relogging never bypasses 1-slot replacement or loses satiety.
        activeByPlayer.clear();
    }

    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        ActiveCookingBuff active = activeByPlayer.remove(player.getUniqueId());
        if (active != null) {
            syncOnlineBuff(active, currentServerTick());
            if (active.remainingTicks > 0) {
                writePlayerPdc(player, active);
            } else {
                clearPlayerPdc(player);
            }
        }
    }

    public void restorePlayer(Player player) {
        if (player == null) {
            return;
        }
        long nowTick = currentServerTick();
        // Offline time never reduces remainingTicks because Minecraft freezes PotionEffects while offline.
        Optional<ActiveCookingBuff> restored = readPlayerPdc(player, nowTick);
        if (restored.isEmpty()) {
            activeByPlayer.remove(player.getUniqueId());
            clearPlayerPdc(player);
            clampHealthIfOverMax(player);
            return;
        }
        ActiveCookingBuff state = restored.get();
        activeByPlayer.put(player.getUniqueId(), state);
        writePlayerPdc(player, state);
    }

    public ApplyResult applyDishBuff(Player player, CookingItems.StoredDishMeta dish) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(dish, "dish");
        UUID uuid = player.getUniqueId();
        long nowTick = currentServerTick();
        ActiveCookingBuff previous = activeByPlayer.get(uuid);
        if (previous != null) {
            syncOnlineBuff(previous, nowTick);
        } else {
            previous = readPlayerPdc(player, nowTick).orElse(null);
        }
        boolean replacedPrevious = previous != null && previous.remainingTicks() > 0;

        List<BuffSpec> clamped = clampDishBuffs(dish);
        Map<String, ActiveEffect> current = snapshotPlayerEffects(player);
        Map<String, ActiveEffect> prevCooking = previous == null
                ? Map.of()
                : toActiveEffectMap(previous.trackedEffects);

        RemovalPlan plan = BuffProtectionLogic.planReplacement(current, prevCooking, clamped);
        for (String removeKey : plan.effectsToRemove()) {
            removeEffectSafely(player, removeKey);
        }

        Map<String, TrackedEffect> newlyTracked = new LinkedHashMap<>();
        int maxTicks = 0;
        for (BuffSpec spec : plan.effectsToApply()) {
            String key = CookingBuffCaps.normalize(spec.effectType());
            PotionEffectType type = toPotionEffectType(key);
            if (type == null) {
                continue;
            }
            int ticks = Math.max(1, spec.durationSeconds()) * 20;
            player.addPotionEffect(new PotionEffect(type, ticks, spec.amplifier(), true, true, true));
            newlyTracked.put(key, new TrackedEffect(key, spec.amplifier(), ticks));
            maxTicks = Math.max(maxTicks, ticks);
        }

        boolean satiety = !dish.bizarre() && (dish.satiety() || clamped.stream().anyMatch(BuffSpec::satiety));
        if (satiety && newlyTracked.isEmpty()) {
            maxTicks = 300 * 20;
        }
        if (newlyTracked.isEmpty() && !satiety) {
            activeByPlayer.remove(uuid);
            clearPlayerPdc(player);
            // B-251: 喫食時の対ボス効果分岐（ボス料理ON=適用／非ボス・ゲートOFF=旧DISH解除）。
            // バニラ効果が上位保護で入らなくても、料理を食べた事実で1枠の置換えを行う。
            BossDishPrepApplier.applyOnConsume(uuid, dish.dishId(), bossDishesEnabled());
            return new ApplyResult(List.of(), plan.protectedEffects(), replacedPrevious, false);
        }

        ActiveCookingBuff state = new ActiveCookingBuff(
                dish.dishId(),
                dish.displayName(),
                dish.stars(),
                maxTicks,
                nowTick,
                satiety,
                dish.bizarre(),
                newlyTracked);
        activeByPlayer.put(uuid, state);
        writePlayerPdc(player, state);
        // B-251: 既存料理バフを適用したうえで喫食時分岐を行う（直接喫食・食卓取り分け共通経路）。
        // ボス料理ON=applyFamily／非ボス料理・ゲートOFF=旧DISH解除。サービス未登録時はバニラバフのみ。
        BossDishPrepApplier.applyOnConsume(uuid, dish.dishId(), bossDishesEnabled());
        return new ApplyResult(plan.effectsToApply(), plan.protectedEffects(), replacedPrevious, satiety);
    }

    public boolean extendActiveBuffs(Player player, int extraSeconds) {
        if (player == null || extraSeconds <= 0) {
            return false;
        }
        ActiveCookingBuff active = activeByPlayer.get(player.getUniqueId());
        if (active == null || active.bizarre) {
            return false;
        }
        syncOnlineBuff(active, currentServerTick());
        if (active.remainingTicks <= 0) {
            return false;
        }

        boolean extendedAny = false;
        int maxEffectTicks = 0;
        Map<String, TrackedEffect> updatedEffects = new LinkedHashMap<>(active.trackedEffects);
        for (Map.Entry<String, TrackedEffect> entry : active.trackedEffects.entrySet()) {
            String key = entry.getKey();
            PotionEffectType type = toPotionEffectType(key);
            if (type == null) {
                continue;
            }
            PotionEffect current = player.getPotionEffect(type);
            if (current == null) {
                continue;
            }
            ActiveEffect tracked = entry.getValue().toActiveEffect();
            if (BuffProtectionLogic.isProtectedNonCookingEffect(
                    new ActiveEffect(key, current.getAmplifier(), current.getDuration()), tracked)) {
                continue;
            }
            int nextTicks = BuffProtectionLogic.clampExtendedTicks(current.getDuration(), extraSeconds);
            if (nextTicks > current.getDuration()) {
                player.addPotionEffect(new PotionEffect(type, nextTicks, current.getAmplifier(), true, true, true));
                updatedEffects.put(key, new TrackedEffect(key, current.getAmplifier(), nextTicks));
                maxEffectTicks = Math.max(maxEffectTicks, nextTicks);
                extendedAny = true;
            }
        }

        active.trackedEffects.clear();
        active.trackedEffects.putAll(updatedEffects);
        int maxCapTicks = CookingBuffCaps.MAX_DURATION_SECONDS * 20;
        int nextRem = Math.min(maxCapTicks, Math.max(active.remainingTicks + extraSeconds * 20, maxEffectTicks));
        if (nextRem > active.remainingTicks) {
            active.remainingTicks = nextRem;
            extendedAny = true;
        }
        if (extendedAny) {
            writePlayerPdc(player, active);
        }
        return extendedAny;
    }

    public boolean hasSatiety(UUID playerId) {
        ActiveCookingBuff active = activeByPlayer.get(playerId);
        if (active == null || !active.satiety) {
            return false;
        }
        syncOnlineBuff(active, currentServerTick());
        return active.remainingTicks > 0;
    }

    public boolean onFoodDrain(Player player) {
        if (player == null) {
            return false;
        }
        ActiveCookingBuff active = activeByPlayer.get(player.getUniqueId());
        if (active == null || !active.satiety) {
            return false;
        }
        syncOnlineBuff(active, currentServerTick());
        if (active.remainingTicks <= 0) {
            return false;
        }
        SatietyTickResult res = BuffProtectionLogic.stepSatietyDrain(active.satietyCounter);
        active.satietyCounter = res.nextCounter();
        return res.cancelDrain();
    }

    public Optional<ActiveCookingBuff> getActiveBuff(UUID playerId) {
        ActiveCookingBuff active = activeByPlayer.get(playerId);
        if (active == null) {
            return Optional.empty();
        }
        syncOnlineBuff(active, currentServerTick());
        return active.remainingTicks > 0 ? Optional.of(active) : Optional.empty();
    }

    public void clearPlayer(Player player) {
        if (player == null) {
            return;
        }
        activeByPlayer.remove(player.getUniqueId());
        clearPlayerPdc(player);
    }

    public void onMilkConsume(Player player) {
        clearPlayer(player);
    }

    private void tickExpiration() {
        long nowTick = currentServerTick();
        List<UUID> expired = new ArrayList<>();
        for (Map.Entry<UUID, ActiveCookingBuff> entry : activeByPlayer.entrySet()) {
            UUID id = entry.getKey();
            ActiveCookingBuff active = entry.getValue();
            Player online = plugin.getServer().getPlayer(id);
            if (online == null || !online.isOnline()) {
                continue;
            }
            if (nowTick > active.lastSyncTick) {
                syncOnlineBuff(active, nowTick);
            } else {
                advanceBuffTicks(active, EXPIRY_TASK_PERIOD_TICKS, nowTick);
            }
            if (active.remainingTicks <= 0) {
                expired.add(id);
            } else {
                writePlayerPdc(online, active);
            }
        }
        for (UUID id : expired) {
            activeByPlayer.remove(id);
            Player online = plugin.getServer().getPlayer(id);
            if (online != null && online.isOnline()) {
                clearPlayerPdc(online);
                clampHealthIfOverMax(online);
            }
        }
    }

    private long currentServerTick() {
        return Math.max(0L, plugin.getServer().getCurrentTick());
    }

    private static void syncOnlineBuff(ActiveCookingBuff active, long nowTick) {
        if (active == null || nowTick <= active.lastSyncTick) {
            return;
        }
        int elapsed = (int) Math.min(Integer.MAX_VALUE, nowTick - active.lastSyncTick);
        advanceBuffTicks(active, elapsed, nowTick);
    }

    private static void advanceBuffTicks(ActiveCookingBuff active, int elapsedTicks, long syncTick) {
        active.lastSyncTick = syncTick;
        if (elapsedTicks <= 0) {
            return;
        }
        active.remainingTicks = Math.max(0, active.remainingTicks - elapsedTicks);
        Map<String, TrackedEffect> next = BuffProtectionLogic.advanceTrackedEffects(active.trackedEffects, elapsedTicks);
        active.trackedEffects.clear();
        active.trackedEffects.putAll(next);
    }

    private List<BuffSpec> clampDishBuffs(CookingItems.StoredDishMeta dish) {
        if (dish.bizarre()) {
            List<BuffSpec> biz = new ArrayList<>();
            for (BuffSpec raw : dish.buffs()) {
                CookingBuffCaps.clampBizarre(raw).ifPresent(biz::add);
            }
            if (biz.isEmpty()) {
                CookingBuffCaps.clampBizarre(BuffSpec.potion("NAUSEA", 0, 8)).ifPresent(biz::add);
            }
            return List.copyOf(biz);
        }
        return CookingBuffCaps.clampAll(dish.buffs());
    }

    private void removeEffectSafely(Player player, String effectKey) {
        PotionEffectType type = toPotionEffectType(effectKey);
        if (type == null || !player.hasPotionEffect(type)) {
            return;
        }
        player.removePotionEffect(type);
        if (type.equals(PotionEffectType.HEALTH_BOOST) && !player.isDead() && player.getHealth() > 0.0) {
            AttributeInstance maxHpAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double newMax = maxHpAttr != null ? maxHpAttr.getValue() : 20.0;
            double clamped = BuffProtectionLogic.clampHealthAfterBoostRemoval(player.getHealth(), newMax);
            if (player.getHealth() > clamped) {
                player.setHealth(clamped);
            }
        }
    }

    private static Map<String, ActiveEffect> snapshotPlayerEffects(Player player) {
        Map<String, ActiveEffect> map = new LinkedHashMap<>();
        for (PotionEffect eff : player.getActivePotionEffects()) {
            String key = TYPE_TO_NAME.get(eff.getType());
            if (key != null) {
                map.put(key, new ActiveEffect(key, eff.getAmplifier(), eff.getDuration()));
            }
        }
        return map;
    }

    private static void clampHealthIfOverMax(Player player) {
        if (player == null || player.isDead()) {
            return;
        }
        AttributeInstance maxHp = player.getAttribute(Attribute.MAX_HEALTH);
        if (maxHp != null && player.getHealth() > maxHp.getValue()) {
            player.setHealth(BuffProtectionLogic.clampHealthAfterBoostRemoval(
                    player.getHealth(), maxHp.getValue()));
        }
    }

    public static Map<String, ActiveEffect> toActiveEffectMap(Map<String, TrackedEffect> tracked) {
        return BuffProtectionLogic.toActiveEffectMap(tracked);
    }

    public static String encodeTrackedEffects(Map<String, TrackedEffect> effects) {
        return BuffProtectionLogic.encodeTrackedEffects(effects);
    }

    public static Map<String, TrackedEffect> decodeTrackedEffects(String raw) {
        return BuffProtectionLogic.decodeTrackedEffects(raw);
    }

    private static Optional<ActiveCookingBuff> readPlayerPdc(Player player, long nowTick) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        return BuffProtectionLogic.restorePersistedState(
                pdc.get(CookingKeys.BUFF_DISH_ID, PersistentDataType.STRING),
                pdc.get(CookingKeys.BUFF_DISPLAY_NAME, PersistentDataType.STRING),
                pdc.get(CookingKeys.BUFF_STARS, PersistentDataType.INTEGER),
                pdc.get(CookingKeys.BUFF_REMAINING_TICKS, PersistentDataType.INTEGER),
                pdc.get(CookingKeys.BUFF_SATIETY, PersistentDataType.BYTE),
                pdc.get(CookingKeys.BUFF_BIZARRE, PersistentDataType.BYTE),
                pdc.get(CookingKeys.BUFF_EFFECTS, PersistentDataType.STRING))
                .map(s -> new ActiveCookingBuff(
                        s.dishId(), s.displayName(), s.stars(), s.remainingTicks(), nowTick,
                        s.satiety(), s.bizarre(), s.trackedEffects()));
    }

    private static void writePlayerPdc(Player player, ActiveCookingBuff state) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        pdc.set(CookingKeys.BUFF_DISH_ID, PersistentDataType.STRING, state.dishId);
        pdc.set(CookingKeys.BUFF_DISPLAY_NAME, PersistentDataType.STRING, state.displayName);
        pdc.set(CookingKeys.BUFF_STARS, PersistentDataType.INTEGER, state.stars);
        pdc.set(CookingKeys.BUFF_REMAINING_TICKS, PersistentDataType.INTEGER, state.remainingTicks);
        pdc.set(CookingKeys.BUFF_SATIETY, PersistentDataType.BYTE, state.satiety ? (byte) 1 : (byte) 0);
        pdc.set(CookingKeys.BUFF_BIZARRE, PersistentDataType.BYTE, state.bizarre ? (byte) 1 : (byte) 0);
        pdc.set(CookingKeys.BUFF_EFFECTS, PersistentDataType.STRING, encodeTrackedEffects(state.trackedEffects));
    }

    private static void clearPlayerPdc(Player player) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        pdc.remove(CookingKeys.BUFF_DISH_ID);
        pdc.remove(CookingKeys.BUFF_DISPLAY_NAME);
        pdc.remove(CookingKeys.BUFF_STARS);
        pdc.remove(CookingKeys.BUFF_EXPIRES_AT);
        pdc.remove(CookingKeys.BUFF_REMAINING_TICKS);
        pdc.remove(CookingKeys.BUFF_SATIETY);
        pdc.remove(CookingKeys.BUFF_BIZARRE);
        pdc.remove(CookingKeys.BUFF_EFFECTS);
    }

    public static PotionEffectType toPotionEffectType(String effectName) {
        return NAME_TO_TYPE.get(CookingBuffCaps.normalize(effectName));
    }

    private static Map<String, PotionEffectType> buildEffectMap() {
        Map<String, PotionEffectType> map = new LinkedHashMap<>();
        map.put("STRENGTH", PotionEffectType.STRENGTH);
        map.put("RESISTANCE", PotionEffectType.RESISTANCE);
        map.put("HASTE", PotionEffectType.HASTE);
        map.put("SPEED", PotionEffectType.SPEED);
        map.put("LUCK", PotionEffectType.LUCK);
        map.put("HEALTH_BOOST", PotionEffectType.HEALTH_BOOST);
        map.put("ABSORPTION", PotionEffectType.ABSORPTION);
        map.put("REGENERATION", PotionEffectType.REGENERATION);
        map.put("JUMP_BOOST", PotionEffectType.JUMP_BOOST);
        map.put("FIRE_RESISTANCE", PotionEffectType.FIRE_RESISTANCE);
        map.put("WATER_BREATHING", PotionEffectType.WATER_BREATHING);
        map.put("NIGHT_VISION", PotionEffectType.NIGHT_VISION);
        map.put("SLOW_FALLING", PotionEffectType.SLOW_FALLING);
        map.put("NAUSEA", PotionEffectType.NAUSEA);
        map.put("HUNGER", PotionEffectType.HUNGER);
        map.put("SLOWNESS", PotionEffectType.SLOWNESS);
        map.put("GLOWING", PotionEffectType.GLOWING);
        map.put("BLINDNESS", PotionEffectType.BLINDNESS);
        map.put("WEAKNESS", PotionEffectType.WEAKNESS);
        return Map.copyOf(map);
    }

    private static Map<PotionEffectType, String> invertEffectMap(Map<String, PotionEffectType> forward) {
        Map<PotionEffectType, String> inv = new LinkedHashMap<>();
        for (Map.Entry<String, PotionEffectType> e : forward.entrySet()) {
            inv.put(e.getValue(), e.getKey());
        }
        return Map.copyOf(inv);
    }
}
