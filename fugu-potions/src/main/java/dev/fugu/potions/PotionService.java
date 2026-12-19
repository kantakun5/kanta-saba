package dev.fugu.potions;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.FoodProperties;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import dev.fugu.api.combat.BossPrepService;
import dev.fugu.companion.bridge.CompanionFovService;
import dev.fugu.potions.actionbar.PotionsActionBarCompat;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

public final class PotionService {
    private final FuguPotionsPlugin plugin;
    private final PotionTuning tuning;
    private final PotionLogic logic;
    private final PotionAttributes attributes;
    private final PotionItems items;
    private final PotionSpecialEffects specialEffects = new PotionSpecialEffects();
    private final Map<UUID, Integer> saturationGeneration = new HashMap<>();
    private boolean bossPotionsEnabled;
    private int phase;

    public PotionService(FuguPotionsPlugin plugin, PotionItems items, PotionTuning tuning) {
        this.plugin = plugin;
        this.tuning = tuning == null ? PotionTuning.defaults() : tuning;
        this.logic = new PotionLogic(this.tuning);
        this.attributes = new PotionAttributes(plugin, this.tuning);
        this.items = items;
    }

    public ItemStack createItem(PotionKind kind, int count) {
        return items.create(kind, count);
    }

    public ItemStack createItem(PotionKind kind, int count, boolean concentrated) {
        return items.create(kind, count, concentrated);
    }

    public PotionItems items() {
        return items;
    }

    public PotionTuning tuning() {
        return tuning;
    }

    public PotionSpecialEffects specialEffects() {
        return specialEffects;
    }

    /** B-251 王殺し霊薬の解禁ゲート（{@code boss-potions.enabled}、既定 OFF）。 */
    public boolean isBossPotionsEnabled() {
        return bossPotionsEnabled;
    }

    public void setBossPotionsEnabled(boolean bossPotionsEnabled) {
        this.bossPotionsEnabled = bossPotionsEnabled;
    }

    public PotionKind kindOf(ItemStack stack) {
        return items.kindOf(stack);
    }

    public boolean active(Player player, PotionKind kind) {
        return player != null && logic.has(player.getUniqueId(), kind, System.currentTimeMillis());
    }

    /** Pure read for the QoL guard bridge (no {@code dev.fugu.api.qol.*} exposure). */
    public boolean isDashWindActive(UUID playerId) {
        return playerId != null
                && logic.has(playerId, PotionKind.DASH_WIND, System.currentTimeMillis());
    }

    public boolean canGrow(Player player) {
        if (active(player, PotionKind.GROW)) {
            return true;
        }
        return headroom(player);
    }

    public boolean canAmplify(Player player) {
        return player != null && !PotionLogic.planAmplify(effectViews(player), tuning).isEmpty();
    }

    public void drink(Player player, PotionKind kind) {
        drink(player, kind, false);
    }

    public void drink(Player player, PotionKind kind, boolean concentrated) {
        if (player == null || kind == null) {
            return;
        }
        if (kind.isBossPrep() && !bossPotionsEnabled) {
            return;
        }
        applyDrink(player, kind, concentrated, true);
        if (kind == PotionKind.MYSTERY_BREW) {
            triggerMysteryBrew(player, concentrated);
        }
    }

    public void clearFromMilk(Player player) {
        discard(player, true);
    }

    public List<PotionKind> discard(Player player) {
        return discard(player, false);
    }

    public boolean clearKind(Player player, PotionKind kind) {
        if (player == null || kind == null) {
            return false;
        }
        boolean wasActive = active(player, kind);
        List<PotionLogic.AmplifyMark> marks = logic.clearKind(player.getUniqueId(), kind);
        attributes.clearKind(player, kind);
        specialEffects.clearKind(player.getUniqueId(), kind);
        if (kind.isBossPrep()) {
            clearBossPrep(player.getUniqueId(), List.of(kind));
        }
        if (kind == PotionKind.AMPLIFY) {
            revertAmplify(player, marks);
        }
        if (wasActive && PotionLogic.fov(kind)) {
            resetFov(player);
        }
        return wasActive;
    }

    public Map<PotionKind, Long> activeRemainingMillis(Player player) {
        if (player == null) {
            return Map.of();
        }
        return logic.activeRemainingMillis(player.getUniqueId(), System.currentTimeMillis());
    }

    public boolean rescueGrow(Player player) {
        if (!active(player, PotionKind.GROW)) {
            return false;
        }
        logic.clearKind(player.getUniqueId(), PotionKind.GROW);
        attributes.clearKind(player, PotionKind.GROW);
        return true;
    }

    public void onFood(FoodLevelChangeEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        PotionLogic.FoodMode mode = foodMode(player.getUniqueId());
        if (mode == null) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || item.getType().isAir()) {
            return;
        }
        int current = player.getFoodLevel();
        Integer next = PotionLogic.adjustFoodLevel(current, event.getFoodLevel(), mode, tuning);
        if (next == null) {
            return;
        }
        event.setFoodLevel(next);
        FoodProperties food = item.getData(DataComponentTypes.FOOD);
        if (food == null) {
            return;
        }
        float target = PotionLogic.adjustSaturation(player.getSaturation(), food.saturation(), next, mode, tuning);
        UUID id = player.getUniqueId();
        int generation = saturationGeneration.merge(id, 1, Integer::sum);
        plugin.getServer().getScheduler().runTask(plugin, () -> applySaturation(id, generation, target));
    }

    public void tick() {
        if (!plugin.isEnabled()) {
            return;
        }
        phase++;
        long now = System.currentTimeMillis();
        if ((phase & 1) == 0) {
            for (PotionLogic.Expired expired : logic.expire(now)) {
                finish(expired, true);
            }
        }
        Particle.DustOptions dust = new Particle.DustOptions(Color.fromRGB(PotionFeedback.SMELL_DUST_RGB), PotionFeedback.SMELL_DUST_SIZE);
        for (UUID id : logic.playersWith(PotionKind.POOP_SMELL, now)) {
            Player player = plugin.getServer().getPlayer(id);
            if (player == null || !player.isOnline() || player.getWorld() == null) {
                continue;
            }
            Location at = player.getLocation().add(0.0, 1.9, 0.0);
            player.getWorld().spawnParticle(Particle.DUST, at, 2, 0.25, 0.25, 0.25, 0.0, dust);
        }
        specialEffects.slowTick(now, id -> logic.has(id, PotionKind.DECOY_CLONE, now));
    }

    public void slipTick() {
        if (!plugin.isEnabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID id : logic.playersWith(PotionKind.POOP_SLIP, now)) {
            Player player = plugin.getServer().getPlayer(id);
            if (player == null || !player.isOnline() || player.isDead() || player.isInsideVehicle()) {
                continue;
            }
            Vector velocity = player.getVelocity();
            boolean onGround = standing(player);
            boolean falling = !onGround && velocity.getY() < 0.0;
            PotionLogic.Motion next = PotionLogic.slip(
                    new PotionLogic.Motion(velocity.getX(), velocity.getY(), velocity.getZ()),
                    onGround,
                    player.isFlying(),
                    player.isGliding(),
                    player.isInWater(),
                    falling,
                    tuning);
            if (next.x() == velocity.getX() && next.z() == velocity.getZ()) {
                continue;
            }
            player.setVelocity(new Vector(next.x(), velocity.getY(), next.z()));
        }
        specialEffects.fastTick(
                now,
                kind -> logic.playersWith(kind, now),
                id -> logic.has(id, PotionKind.DECOY_CLONE, now));
    }

    public void onInteract(PlayerInteractEvent event) {
        specialEffects.onInteract(event, active(event.getPlayer(), PotionKind.DASH_WIND));
    }

    public void onExpChange(PlayerExpChangeEvent event) {
        int amount = event.getAmount();
        if (amount > 0 && active(event.getPlayer(), PotionKind.DOUBLE_XP)) {
            event.setAmount(PotionLogic.scaleXp(amount, tuning));
        }
    }

    public boolean onTempIceBreak(BlockBreakEvent event) {
        return specialEffects.onTempIceBreak(event);
    }

    public boolean onTempIceFade(BlockFadeEvent event) {
        return specialEffects.onTempIceFade(event);
    }

    public boolean onTempIcePistonExtend(BlockPistonExtendEvent event) {
        return specialEffects.onTempIcePistonExtend(event);
    }

    public boolean onTempIcePistonRetract(BlockPistonRetractEvent event) {
        return specialEffects.onTempIcePistonRetract(event);
    }

    public void onTempIceBlockExplode(BlockExplodeEvent event) {
        specialEffects.onTempIceExplode(event.blockList());
    }

    public void onTempIceEntityExplode(EntityExplodeEvent event) {
        specialEffects.onTempIceExplode(event.blockList());
    }

    public void onChunkUnload(ChunkUnloadEvent event) {
        specialEffects.onChunkUnload(event);
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        long now = System.currentTimeMillis();
        specialEffects.onEntitiesLoad(event, id -> logic.has(id, PotionKind.DECOY_CLONE, now));
    }

    public boolean isOwnedDecoy(Entity entity) {
        return specialEffects.isOwnedDecoy(entity);
    }

    public void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            discard(player, false);
        }
        specialEffects.shutdown();
    }

    private void applyDrink(Player player, PotionKind kind, boolean concentrated, boolean playFeedback) {
        long now = System.currentTimeMillis();
        int baseSeconds = tuning.durationSeconds(kind);
        int seconds = concentrated ? PotionLogic.concentratedDurationSeconds(baseSeconds) : baseSeconds;
        long durationMillis = seconds * 1_000L;
        PotionLogic.DrinkResult result = logic.drink(player.getUniqueId(), kind, now, durationMillis);
        for (PotionLogic.Expired expired : result.expired()) {
            finish(expired, expired.kind() != kind);
        }
        if (result.replaced() != null) {
            attributes.clearKind(player, result.replaced());
            specialEffects.clearKind(player.getUniqueId(), result.replaced());
        }
        attributes.apply(player, kind);
        if (result.applyAmplify()) {
            applyAmplify(player);
        }
        specialEffects.onDrink(player, kind);
        if (kind.isBossPrep()) {
            applyBossPrep(player, kind, durationMillis);
        }
        if (PotionLogic.fov(kind)) {
            sendFov(player, kind, seconds);
        }
        if (playFeedback) {
            String line;
            if (result.refreshed()) {
                line = PotionTexts.refreshed(kind, seconds);
            } else if (result.replaced() != null) {
                line = PotionTexts.overwritten(kind, result.replaced(), seconds);
            } else {
                line = PotionTexts.drank(kind, seconds);
            }
            player.sendMessage(PotionFeedback.chat(line));
            playDrink(player, kind);
        }
    }

    /** P2-1: 王殺し系を解除する経路（milk/discard/期限切れ/個別解除）で対ボス効果も解除する。 */
    private void clearBossPrep(UUID playerId, Collection<PotionKind> removedKinds) {
        try {
            BossPrepService service = Bukkit.getServicesManager().load(BossPrepService.class);
            BossPotionSpecs.clearBossPrepIfRemoved(service, playerId, removedKinds);
        } catch (LinkageError | RuntimeException ex) {
            // サービス未登録時は霊薬側の解除のみで継続する。
        }
    }

    private void applyBossPrep(Player player, PotionKind kind, long durationMillis) {
        try {
            BossPrepService service = Bukkit.getServicesManager().load(BossPrepService.class);
            BossPotionSpecs.applyBossPrep(service, player.getUniqueId(), kind, durationMillis);
        } catch (LinkageError | RuntimeException ex) {
            // 対ボス効果サービス未登録時は、霊薬自体の効果のみで継続する。
        }
    }

    private void triggerMysteryBrew(Player player, boolean concentrated) {
        ArrayList<PotionKind> candidates = new ArrayList<>();
        boolean raidWorld = PotionSpecialEffects.isRaidWorld(player.getWorld());
        for (PotionKind candidate : PotionKind.values()) {
            if (candidate == PotionKind.MYSTERY_BREW || candidate.isBossPrep()) {
                continue;
            }
            if (candidate == PotionKind.GROW && !canGrow(player)) {
                continue;
            }
            if (candidate == PotionKind.AMPLIFY
                    && !PotionLogic.amplifyDrinkAllowed(active(player, PotionKind.AMPLIFY), canAmplify(player))) {
                continue;
            }
            if (candidate == PotionKind.FEATHER_STEP && raidWorld) {
                continue;
            }
            candidates.add(candidate);
        }
        List<PotionKind> picked = PotionLogic.pickMysteryPair(candidates, ThreadLocalRandom.current());
        if (picked.isEmpty()) {
            return;
        }
        if (picked.size() == 2 && PotionLogic.opposite(picked.get(0)) == picked.get(1) && candidates.size() > 2) {
            ArrayList<PotionKind> retryPool = new ArrayList<>(candidates);
            retryPool.remove(picked.get(0));
            retryPool.remove(picked.get(1));
            List<PotionKind> replacement = PotionLogic.pickMysteryPair(retryPool, ThreadLocalRandom.current());
            if (!replacement.isEmpty()) {
                picked = List.of(picked.get(0), replacement.get(0));
            }
        }
        for (PotionKind sub : picked) {
            applyDrink(player, sub, concentrated, false);
        }
        if (picked.size() == 2) {
            player.sendMessage(PotionFeedback.chat(PotionTexts.mysteryTriggered(picked.get(0), picked.get(1))));
        }
    }

    private List<PotionKind> discard(Player player, boolean milk) {
        PotionLogic.ClearResult result = logic.clear(player.getUniqueId());
        clearBossPrep(player.getUniqueId(), result.kinds());
        attributes.clearAll(player);
        specialEffects.clearPlayer(player.getUniqueId());
        revertAmplify(player, result.amplifyMarks());
        List<PotionKind> kinds = PotionTexts.ordered(result.kinds());
        resetFov(player);
        if (milk && !kinds.isEmpty()) {
            player.sendMessage(PotionFeedback.chat(PotionTexts.milk(kinds)));
        }
        return kinds;
    }

    private void finish(PotionLogic.Expired expired, boolean tell) {
        specialEffects.clearKind(expired.playerId(), expired.kind());
        // 期限切れ解除は「現在有効な別の王殺し種が無い場合のみ」行う
        // （古い王殺しの期限切れで新しい王殺しの対ボス効果まで消さないため）。
        if (expired.kind().isBossPrep()) {
            Map<PotionKind, Long> active =
                    logic.activeRemainingMillis(expired.playerId(), System.currentTimeMillis());
            if (BossPotionSpecs.shouldClearBossPrepOnExpiry(expired.kind(), active.keySet())) {
                clearBossPrep(expired.playerId(), List.of(expired.kind()));
            }
        }
        Player player = plugin.getServer().getPlayer(expired.playerId());
        if (player == null || !player.isOnline()) {
            return;
        }
        attributes.clearKind(player, expired.kind());
        if (expired.kind() == PotionKind.AMPLIFY) {
            revertAmplify(player, expired.amplifyMarks());
        }
        if (PotionLogic.fov(expired.kind())) {
            resetFov(player);
        }
        if (tell) {
            PotionsActionBarCompat.show("FuguPotions", player, PotionFeedback.actionBar(expired.kind(), PotionTexts.expired(expired.kind())));
        }
    }

    public double scaleDamage(double damage, boolean attackerDealtUp, boolean victimBoss, boolean victimTakenUp) {
        return PotionLogic.scaleDamage(damage, attackerDealtUp, victimBoss, victimTakenUp, tuning);
    }

    public double scaleFall(double damage) {
        return PotionLogic.scaleFallDamage(damage, true, tuning);
    }

    private void applyAmplify(Player player) {
        List<PotionLogic.AmplifyChange> changes = PotionLogic.planAmplify(effectViews(player), tuning);
        ArrayList<PotionLogic.AmplifyChange> applied = new ArrayList<>();
        for (PotionLogic.AmplifyChange change : changes) {
            NamespacedKey key = NamespacedKey.fromString(change.effectKey());
            if (key == null) {
                continue;
            }
            PotionEffectType type = Registry.EFFECT.get(key);
            if (type == null) {
                continue;
            }
            PotionEffect current = player.getPotionEffect(type);
            if (current == null || current.isInfinite() || current.getDuration() < 0) {
                continue;
            }
            if (current.getAmplifier() != change.originalAmplifier()) {
                continue;
            }
            player.addPotionEffect(current.withAmplifier(change.amplifier()));
            applied.add(change);
        }
        logic.rememberAmplify(player.getUniqueId(), applied);
    }

    private List<PotionLogic.EffectView> effectViews(Player player) {
        ArrayList<PotionLogic.EffectView> views = new ArrayList<>();
        for (PotionEffect effect : player.getActivePotionEffects()) {
            views.add(new PotionLogic.EffectView(
                    effect.getType().getKey().asString(),
                    effect.getAmplifier(),
                    effect.getDuration(),
                    effect.isInfinite() || effect.getDuration() < 0));
        }
        return views;
    }

    private void revertAmplify(Player player, List<PotionLogic.AmplifyMark> marks) {
        for (PotionLogic.AmplifyMark mark : marks) {
            NamespacedKey key = NamespacedKey.fromString(mark.effectKey());
            if (key == null) {
                continue;
            }
            PotionEffectType type = Registry.EFFECT.get(key);
            if (type == null) {
                continue;
            }
            PotionEffect current = player.getPotionEffect(type);
            if (current == null || current.isInfinite() || current.getDuration() < 0) {
                continue;
            }
            if (!PotionLogic.shouldRestoreAmplify(current.getAmplifier(), mark.appliedAmplifier())) {
                continue;
            }
            player.addPotionEffect(current.withAmplifier(mark.originalAmplifier()));
        }
    }

    private PotionLogic.FoodMode foodMode(UUID playerId) {
        long now = System.currentTimeMillis();
        if (logic.has(playerId, PotionKind.FOOD_DOUBLE, now)) {
            return PotionLogic.FoodMode.DOUBLE;
        }
        if (logic.has(playerId, PotionKind.FOOD_HALF, now)) {
            return PotionLogic.FoodMode.HALF;
        }
        return null;
    }

    private void applySaturation(UUID playerId, int generation, float target) {
        if (!plugin.isEnabled() || saturationGeneration.getOrDefault(playerId, 0) != generation) {
            return;
        }
        Player player = plugin.getServer().getPlayer(playerId);
        if (player == null || !player.isOnline() || foodMode(playerId) == null) {
            return;
        }
        float cap = Math.max(0f, player.getFoodLevel());
        player.setSaturation(Math.min(Math.max(0f, target), cap));
        player.sendHealthUpdate();
    }

    private boolean headroom(Player player) {
        Location feet = player.getLocation();
        World world = feet.getWorld();
        if (world == null) {
            return false;
        }
        return PotionLogic.headroomClear(
                feet.getX(), feet.getY(), feet.getZ(), (x, y, z) -> blocked(world, x, y, z), tuning);
    }

    private boolean sendFov(Player player, PotionKind kind, int durationSeconds) {
        try {
            CompanionFovService service = Bukkit.getServicesManager().load(CompanionFovService.class);
            if (service == null) {
                return false;
            }
            int holdTicks = Math.min(12_000, Math.max(1, durationSeconds) * 20);
            return service.sendFov(
                    player,
                    tuning.fovMultiplier(kind),
                    tuning.fovFadeTicks(),
                    holdTicks,
                    tuning.fovFadeTicks());
        } catch (LinkageError ex) {
            return false;
        }
    }

    private void resetFov(Player player) {
        try {
            CompanionFovService service = Bukkit.getServicesManager().load(CompanionFovService.class);
            if (service == null) {
                return;
            }
            service.resetFov(player);
        } catch (LinkageError ex) {
            return;
        }
    }

    private void playDrink(Player player, PotionKind kind) {
        if (player.getWorld() == null) {
            return;
        }
        Location at = player.getLocation().add(0.0, 1.0, 0.0);
        player.getWorld().spawnParticle(
                Particle.ENTITY_EFFECT, at, 8, 0.25, 0.4, 0.25, 0.0, PotionFeedback.liquid(kind));
        PotionFeedback.DrinkCue cue = PotionFeedback.cue(kind);
        player.getWorld().playSound(at, cue.sound(), SoundCategory.PLAYERS, cue.volume(), cue.pitch());
        if (cue.extra() != null && cue.extraCount() > 0) {
            player.getWorld().spawnParticle(cue.extra(), at, cue.extraCount(), 0.3, 0.4, 0.3, 0.01);
        }
    }

    private static boolean standing(Player player) {
        Location feet = player.getLocation();
        if (feet.getWorld() == null) {
            return false;
        }
        return player.collidesAt(feet.clone().subtract(0.0, 0.08, 0.0));
    }

    private static boolean blocked(World world, int x, int y, int z) {
        if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return false;
        }
        return world.getBlockAt(x, y, z).isCollidable();
    }
}
