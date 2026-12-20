package dev.fugu.potions.alchemy;

import dev.fugu.potions.BossPotionSpecs;
import dev.fugu.potions.PotionKind;
import dev.fugu.potions.PotionLogic;
import dev.fugu.potions.PotionTexts;
import dev.fugu.potions.PotionTuning;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.potion.PotionType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Bidirectional Companion UI bridge over {@code fugu:alchemy_s2c} (FAL1) and {@code fugu:alchemy_c2s} (FAK1).
 * Preserves {@code companion-required: false}: non-mod players use chat summaries and the physical cauldron.
 */
public final class AlchemyCompanionBridge implements PluginMessageListener, Listener {
    private static final String USE_PERM = "fugu.potions.use";
    private static final long NORMAL_PACKET_MIN_MS = 150L;
    private static final long MUTATE_PACKET_MIN_MS = 350L;
    private static final long NOTICE_TTL_MS = 4_000L;
    private static final long NEARBY_CACHE_TTL_MS = 800L;

    private static final class UiSession {
        boolean open;
        String tab = "DEX";
        String selectedId = "magnet";
        long seq;
        final Set<String> sessionNewKinds = new HashSet<>();
        long lastPacketAtMs;
        long lastMutateAtMs;
        String lastNotice = "";
        long noticeUntilMs;
        AlchemyCauldronManager.NearbyCauldronInfo cachedNearby;
        long nearbyCachedAtMs;
    }

    private final AlchemyHost host;
    private final JavaPlugin plugin;
    private final AlchemyProgressStore progressStore;
    private final AlchemyCauldronManager cauldronManager;
    private final Set<UUID> companionPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UiSession> sessions = new ConcurrentHashMap<>();
    private BukkitTask refreshTask;

    public AlchemyCompanionBridge(
            AlchemyHost host,
            AlchemyProgressStore progressStore,
            AlchemyCauldronManager cauldronManager) {
        this.host = Objects.requireNonNull(host, "host");
        this.plugin = host.plugin();
        this.progressStore = Objects.requireNonNull(progressStore, "progressStore");
        this.cauldronManager = Objects.requireNonNull(cauldronManager, "cauldronManager");
    }

    public void start() {
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, AlchemyWireCodec.S2C_CHANNEL);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, AlchemyWireCodec.C2S_CHANNEL, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        refreshTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickOpenSessions, 20L, 20L);
    }

    public void shutdown() {
        if (refreshTask != null) {
            refreshTask.cancel();
            refreshTask = null;
        }
        HandlerList.unregisterAll(this);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, AlchemyWireCodec.S2C_CHANNEL);
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, AlchemyWireCodec.C2S_CHANNEL, this);
        companionPlayers.clear();
        sessions.clear();
    }

    public boolean isCompanionReady(Player player) {
        if (player == null) {
            return false;
        }
        if (companionPlayers.contains(player.getUniqueId())) {
            return true;
        }
        try {
            for (String channel : player.getListeningPluginChannels()) {
                if (AlchemyWireCodec.S2C_CHANNEL.equalsIgnoreCase(channel)) {
                    companionPlayers.add(player.getUniqueId());
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore offline/mock players without channel table
        }
        return false;
    }

    public boolean openScreen(Player player, String initialTab, String notice) {
        if (!isCompanionReady(player) || !player.hasPermission(USE_PERM)) {
            return false;
        }
        if (progressStore.isLoadedSuccessfully()) {
            cauldronManager.tryRetryCompletionReward(player, true);
        }
        UiSession session = sessions.computeIfAbsent(player.getUniqueId(), ignored -> new UiSession());
        session.open = true;
        session.nearbyCachedAtMs = 0L;
        if (initialTab != null && AlchemyWireCodec.VALID_TABS.contains(initialTab)) {
            session.tab = initialTab;
        }
        return sendSnapshot(player, session, notice == null ? "" : notice);
    }

    public void openFor(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!openScreen(player, "CAULDRON", "")) {
            AlchemyCauldronManager.NearbyCauldronInfo nearby = cauldronManager.describeNearby(player);
            player.sendMessage(host.chatComponent(
                    nearby.hasNearby() ? nearby.summary() : "周囲7m以内に禁断の錬金炉がありません（/alchemy でガイド表示）"));
        }
    }

    public void pushIfOpen(Player player, String notice) {
        if (player == null) {
            return;
        }
        UiSession session = sessions.get(player.getUniqueId());
        if (session != null && session.open && isCompanionReady(player)) {
            session.nearbyCachedAtMs = 0L;
            sendSnapshot(player, session, notice == null ? "" : notice);
        }
    }

    @EventHandler
    public void onChannelRegister(PlayerRegisterChannelEvent event) {
        if (AlchemyWireCodec.S2C_CHANNEL.equalsIgnoreCase(event.getChannel())) {
            companionPlayers.add(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        companionPlayers.remove(id);
        sessions.remove(id);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (player == null || !AlchemyWireCodec.C2S_CHANNEL.equals(channel)) {
            return;
        }
        if (!player.hasPermission(USE_PERM)) {
            return;
        }
        companionPlayers.add(player.getUniqueId());
        AlchemyWireCodec.AlchemyAction action;
        try {
            action = AlchemyWireCodec.decodeAction(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "Ignored invalid alchemy_c2s payload from " + player.getName(), ex);
            return;
        }
        UiSession session = sessions.computeIfAbsent(player.getUniqueId(), ignored -> new UiSession());
        if ("CLOSE".equals(action.action())) {
            session.open = false;
            return;
        }
        long nowMs = System.currentTimeMillis();
        boolean mutating = isMutatingAction(action.action());
        if (nowMs - session.lastPacketAtMs < NORMAL_PACKET_MIN_MS) {
            return;
        }
        if (mutating && nowMs - session.lastMutateAtMs < MUTATE_PACKET_MIN_MS) {
            return;
        }
        session.lastPacketAtMs = nowMs;
        if (mutating) {
            session.lastMutateAtMs = nowMs;
        }
        handleAction(player, session, action);
    }

    private static boolean isMutatingAction(String action) {
        return "BREW_FUGU".equals(action)
                || "BREW_VANILLA".equals(action)
                || "TOGGLE_MINIGAME".equals(action)
                || "STIR_NEARBY".equals(action)
                || "REFUND_NEARBY".equals(action);
    }

    private void handleAction(Player player, UiSession session, AlchemyWireCodec.AlchemyAction action) {
        switch (action.action()) {
            case "OPEN" -> {
                if (progressStore.isLoadedSuccessfully()) {
                    cauldronManager.tryRetryCompletionReward(player, true);
                }
                session.open = true;
                session.nearbyCachedAtMs = 0L;
                if (!action.tab().isEmpty()) {
                    session.tab = action.tab();
                }
                if (!action.targetId().isEmpty()) {
                    session.selectedId = action.targetId();
                }
                sendSnapshot(player, session, "");
            }
            case "SWITCH_TAB" -> {
                session.open = true;
                if (!action.tab().isEmpty()) {
                    session.tab = action.tab();
                }
                sendSnapshot(player, session, "");
            }
            case "SELECT" -> {
                session.open = true;
                if (!action.targetId().isEmpty()) {
                    session.selectedId = action.targetId();
                    session.sessionNewKinds.remove(action.targetId());
                }
                sendSnapshot(player, session, "");
            }
            case "BREW_FUGU" -> {
                session.open = true;
                String notice = brewFuguFromInventory(player, session, action.targetId());
                sendSnapshot(player, session, notice);
            }
            case "BREW_VANILLA" -> {
                session.open = true;
                String notice = brewVanillaFromInventory(player, action.targetId(), action.modifier());
                sendSnapshot(player, session, notice);
            }
            case "CLEAR_EFFECT" -> {
                session.open = true;
                PotionKind kind = PotionKind.byId(action.targetId());
                String notice;
                if (kind != null && host.clearKind(player, kind)) {
                    notice = "解除しました: " + PotionTexts.shortName(kind);
                } else {
                    notice = "対象の効果は現在発動していません";
                }
                sendSnapshot(player, session, notice);
            }
            case "CLEAR_ALL" -> {
                session.open = true;
                List<PotionKind> removed = host.discardAll(player);
                String notice = removed.isEmpty()
                        ? "解除できるFugu効果はありません"
                        : "すべて解除しました（" + PotionTexts.labels(removed) + "）";
                sendSnapshot(player, session, notice);
            }
            case "TOGGLE_MINIGAME" -> {
                session.open = true;
                Boolean next = progressStore.tryToggleMinigame(player.getUniqueId());
                String notice;
                if (next == null) {
                    notice = "錬金進捗データの保護中のため設定を変更できません";
                } else if (next) {
                    notice = "かき混ぜミニゲームを ON にしました";
                } else {
                    notice = "かき混ぜミニゲームを OFF（自動攪拌）にしました";
                }
                sendSnapshot(player, session, notice);
            }
            case "STIR_NEARBY" -> {
                session.open = true;
                session.nearbyCachedAtMs = 0L;
                if (!canUsePhysicalOrCraftAction(player)) {
                    sendSnapshot(player, session, "現在の状態では操作できません");
                    return;
                }
                AlchemyCauldronManager.UiActionResult res = cauldronManager.stirNearbyFromUi(player);
                sendSnapshot(player, session, res.notice());
            }
            case "REFUND_NEARBY" -> {
                session.open = true;
                session.nearbyCachedAtMs = 0L;
                if (!canUsePhysicalOrCraftAction(player)) {
                    sendSnapshot(player, session, "現在の状態では操作できません");
                    return;
                }
                AlchemyCauldronManager.UiActionResult res = cauldronManager.refundNearbyFromUi(player);
                sendSnapshot(player, session, res.notice());
            }
            case "CLOSE" -> session.open = false;
            default -> {}
        }
    }

    private static boolean canUsePhysicalOrCraftAction(Player player) {
        return player != null
                && player.isOnline()
                && !player.isDead()
                && player.getGameMode() != GameMode.SPECTATOR;
    }

    private String brewFuguFromInventory(Player player, UiSession session, String targetId) {
        if (!canUsePhysicalOrCraftAction(player)) {
            return "現在の状態では調合できません";
        }
        if (AlchemyCauldronManager.isRaidWorld(player.getWorld())) {
            return "レイド内では調合できません";
        }
        if (!progressStore.ensureHealthy()) {
            return "錬金進捗データの保護中のため調合できません";
        }
        PotionKind kind = PotionKind.byId(targetId);
        if (kind == null) {
            return "不明なポーションIDです";
        }
        if (!host.isKindEnabled(kind)) {
            return "このポーションは現在無効化されています";
        }
        if (kind.isBossPrep()
                && !BossPotionUnlock.isUnlocked(
                        kind, AlchemyCauldronManager.resolveAlchemistLevel(player.getUniqueId()))) {
            return BossPotionUnlock.unlockMessage(BossPotionUnlock.requiredLevelForKind(kind));
        }
        AlchemyRecipeCatalog.FuguRecipe recipe = AlchemyRecipeCatalog.fuguRecipe(kind);
        if (recipe == null) {
            return "レシピが見つかりません";
        }
        session.selectedId = kind.id();

        boolean survivalCost = player.getGameMode() != GameMode.CREATIVE;
        BossPotionSpecs.Spec bossSpec = BossPotionSpecs.specFor(kind);
        Map<Material, Integer> required;
        List<String> refinedToConsume = List.of();
        if (bossSpec != null) {
            // B-251 王殺し霊薬: ベース素材 + 精錬残滓（PDC）を原子的消費する。
            required = new LinkedHashMap<>();
            if (bossSpec.requiresBaseMaterial()) {
                required.merge(Material.NETHER_WART, 1, Integer::sum);
            }
            if (survivalCost) {
                required.merge(Material.GLASS_BOTTLE, 1, Integer::sum);
            }
            if (!hasAllMaterials(player, required)) {
                if (survivalCost && countPlainGlassBottles(player) < 1) {
                    return "ガラス瓶が1本不足しています";
                }
                return "必要素材が不足しています";
            }
            refinedToConsume = chooseRefinedToConsume(player, bossSpec);
            if (refinedToConsume == null) {
                return "精錬残滓が不足しています";
            }
        } else {
            required = toMaterialCounts(recipe.ingredients());
            if (required == null) {
                return "レシピ素材の定義が不正です";
            }
            if (survivalCost) {
                required.merge(Material.GLASS_BOTTLE, 1, Integer::sum);
            }
            if (!hasAllMaterials(player, required)) {
                if (survivalCost && countPlainGlassBottles(player) < 1) {
                    return "ガラス瓶が1本不足しています";
                }
                return "必要素材が不足しています";
            }
        }
        if (!hasEmptyStorageSlot(player)) {
            return "インベントリに空き枠がありません";
        }
        ConsumeOutcome consumeResult = consumeMaterialsAtomicallyWithTrialFlag(player, required, refinedToConsume);
        if (!consumeResult.success()) {
            return "素材の消費に失敗しました";
        }

        AlchemyProgressStore.ProgressSnapshot before = progressStore.snapshot(player.getUniqueId());
        int chancePct = AlchemyRank.concentrateChancePct(before.rankLevel(), false);
        boolean concentrated = ThreadLocalRandom.current().nextInt(100) < chancePct;
        ItemStack out = host.createFuguPotion(kind, 1, concentrated);
        // B-304: 練習瓶を消費した場合は FUGU 完成霊薬へタグを伝播する。
        AlchemyCauldronManager.stampTrialKitIfNeeded(out, consumeResult.consumedTrialBottle());
        AlchemyCauldronManager.giveOrDrop(player, out, player.getLocation());
        player.getWorld().playSound(player.getLocation(), Sound.BLOCK_BREWING_STAND_BREW, 0.9f, concentrated ? 1.35f : 1.05f);

        boolean wasDiscovered = before.discoveredCounts().containsKey(kind.id());
        cauldronManager.recordBrewDiscovery(player, kind, concentrated, false);
        if (kind.isBossPrep()) {
            AlchemyCauldronManager.recordBossBrewXp(
                    plugin,
                    player.getUniqueId(),
                    player.getWorld() == null ? null : player.getWorld().getName(),
                    kind,
                    1);
        }
        if (!wasDiscovered && progressStore.isLoadedSuccessfully()) {
            session.sessionNewKinds.add(kind.id());
        }
        return (concentrated ? "★ 濃縮成功！ [濃縮] " : "調合完了: ") + PotionTexts.name(kind);
    }

    private String brewVanillaFromInventory(Player player, String targetId, String modifierRaw) {
        if (!canUsePhysicalOrCraftAction(player)) {
            return "現在の状態では醸造できません";
        }
        if (AlchemyCauldronManager.isRaidWorld(player.getWorld())) {
            return "レイド内では醸造できません";
        }
        if (!progressStore.ensureHealthy()) {
            return "錬金進捗データの保護中のため醸造できません";
        }
        AlchemyRecipeCatalog.VanillaRecipe recipe = AlchemyRecipeCatalog.vanillaRecipe(targetId);
        if (recipe == null) {
            return "不明なバニラポーションIDです";
        }
        AlchemyRecipeCatalog.BrewModifier modifier = AlchemyRecipeCatalog.BrewModifier.parse(modifierRaw);
        PotionType resultType = recipe.baseType();
        AlchemyRecipeCatalog.VanillaForm resultForm = AlchemyRecipeCatalog.VanillaForm.NORMAL;
        ArrayList<String> needed = new ArrayList<>(recipe.ingredients());
        switch (modifier) {
            case EXTENDED -> {
                if (recipe.extendedType() == null) {
                    return recipe.nameJa() + " は時間延長できません";
                }
                resultType = recipe.extendedType();
                needed.add("redstone");
            }
            case UPGRADED -> {
                if (recipe.upgradedType() == null) {
                    return recipe.nameJa() + " は強化 II にできません";
                }
                resultType = recipe.upgradedType();
                needed.add("glowstone_dust");
            }
            case SPLASH -> {
                resultForm = AlchemyRecipeCatalog.VanillaForm.SPLASH;
                needed.add("gunpowder");
            }
            case LINGERING -> {
                resultForm = AlchemyRecipeCatalog.VanillaForm.LINGERING;
                needed.add("gunpowder");
                needed.add("dragon_breath");
            }
            case NONE -> {}
        }

        Map<Material, Integer> required = toMaterialCounts(needed);
        if (required == null) {
            return "必要素材の定義が不正です";
        }
        boolean survivalCost = player.getGameMode() != GameMode.CREATIVE;
        if (survivalCost) {
            required.merge(Material.GLASS_BOTTLE, 1, Integer::sum);
        }
        if (!hasAllMaterials(player, required)) {
            if (survivalCost && countPlainGlassBottles(player) < 1) {
                return "ガラス瓶が1本不足しています";
            }
            return "必要素材が不足しています";
        }
        if (!hasEmptyStorageSlot(player)) {
            return "インベントリに空き枠がありません";
        }
        ConsumeOutcome consumeResult = consumeMaterialsAtomicallyWithTrialFlag(player, required, List.of());
        if (!consumeResult.success()) {
            return "素材の消費に失敗しました";
        }

        Material bottleMat = switch (resultForm) {
            case NORMAL -> Material.POTION;
            case SPLASH -> Material.SPLASH_POTION;
            case LINGERING -> Material.LINGERING_POTION;
        };
        ItemStack out = new ItemStack(bottleMat, 1);
        // B-304: 練習瓶を消費した場合はバニラ完成ポーションへもタグを伝播する。
        AlchemyCauldronManager.stampTrialKitIfNeeded(out, consumeResult.consumedTrialBottle());
        if (out.getItemMeta() instanceof PotionMeta meta) {
            meta.setBasePotionType(resultType);
            out.setItemMeta(meta);
        }
        AlchemyCauldronManager.giveOrDrop(player, out, player.getLocation());
        player.getWorld().playSound(player.getLocation(), Sound.BLOCK_BREWING_STAND_BREW, 0.9f, 1.0f);
        AlchemyProgressStore.BrewProgressResult res = progressStore.recordVanillaBrew(player.getUniqueId(), false);
        if (progressStore.isLoadedSuccessfully() && res.xpGained() > 0 && res.newLevel() > res.oldLevel()) {
            player.sendMessage(host.chatComponent(
                    "錬金ランクアップ！ Lv." + res.newLevel() + "「" + AlchemyRank.titleForLevel(res.newLevel()) + "」"));
            player.getWorld().playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
        }
        return "醸造完了: " + AlchemyRecipeCatalog.vanillaPotionNameJa(resultType, resultForm);
    }

    private void tickOpenSessions() {
        long nowMs = System.currentTimeMillis();
        for (Map.Entry<UUID, UiSession> entry : sessions.entrySet()) {
            UiSession session = entry.getValue();
            if (!session.open) {
                continue;
            }
            Player player = plugin.getServer().getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) {
                session.open = false;
                continue;
            }
            String activeNotice = nowMs < session.noticeUntilMs ? session.lastNotice : "";
            sendSnapshot(player, session, activeNotice);
        }
    }

    private boolean sendSnapshot(Player player, UiSession session, String notice) {
        long nowMs = System.currentTimeMillis();
        String effectiveNotice;
        if (notice != null && !notice.isEmpty()) {
            session.lastNotice = notice;
            session.noticeUntilMs = nowMs + NOTICE_TTL_MS;
            effectiveNotice = notice;
        } else if (nowMs < session.noticeUntilMs) {
            effectiveNotice = session.lastNotice;
        } else {
            session.lastNotice = "";
            effectiveNotice = "";
        }
        AlchemyWireCodec.AlchemySnapshot snapshot = buildSnapshot(player, session, effectiveNotice, nowMs);
        byte[] payload = AlchemyWireCodec.encodeSnapshot(snapshot);
        try {
            player.sendPluginMessage(plugin, AlchemyWireCodec.S2C_CHANNEL, payload);
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "Failed to send alchemy_s2c to " + player.getName(), ex);
            return false;
        }
    }

    /** Boss kinds are listed only when enabled by the config gate and unlocked by ALCHEMIST level. */
    static boolean isBossKindVisible(PotionKind kind, boolean kindEnabled, int alchemistLevel) {
        return kindEnabled && BossPotionUnlock.isUnlocked(kind, alchemistLevel);
    }

    private AlchemyWireCodec.AlchemySnapshot buildSnapshot(
            Player player, UiSession session, String notice, long nowMs) {
        AlchemyProgressStore.ProgressSnapshot prog = progressStore.snapshot(player.getUniqueId());
        int alchemistLevel = AlchemyCauldronManager.resolveAlchemistLevel(player.getUniqueId());
        PotionTuning tuning = host.tuning();
        Map<Material, Integer> invCounts = inventoryCounts(player);
        int bottleCount = countPlainGlassBottles(player);
        boolean hasBottleOrCreative = player.getGameMode() == GameMode.CREATIVE || bottleCount >= 1;

        Map<String, Integer> refinedCounts = refinedCounts(player);
        List<AlchemyWireCodec.FuguEntry> fuguEntries = new ArrayList<>();
        Set<PotionKind> seenKinds = new HashSet<>();
        for (AlchemyRecipeCatalog.FuguRecipe recipe : AlchemyRecipeCatalog.fuguRecipes()) {
            PotionKind kind = recipe.kind();
            if (kind.isBossPrep()) {
                // 王殺し霊薬: config 解禁かつ錬金術師レベル解禁時のみ「王殺しの霊薬」区分として
                // 一度だけ出す（代替精錬残滓エントリを統合）。未解禁種は一覧にも出さない。
                if (!seenKinds.add(kind) || !isBossKindVisible(kind, host.isKindEnabled(kind), alchemistLevel)) {
                    continue;
                }
            }
            int durationSec = tuning.durationSeconds(kind);
            int concentratedSec = PotionLogic.concentratedDurationSeconds(durationSec);
            int brewCount = prog.discoveredCounts().getOrDefault(kind.id(), 0);
            boolean discovered = brewCount > 0;
            boolean isNew = session.sessionNewKinds.contains(kind.id());
            BossPotionSpecs.Spec bossSpec = BossPotionSpecs.specFor(kind);
            List<String> entryIngredients;
            boolean hasAll;
            if (bossSpec != null) {
                entryIngredients = bossSpec.displayIngredientKeys();
                hasAll = hasBottleOrCreative && hasBossMaterials(invCounts, refinedCounts, bossSpec);
            } else {
                entryIngredients = recipe.ingredients();
                hasAll = hasBottleOrCreative && hasMaterialsFromMap(invCounts, recipe.ingredients());
            }
            fuguEntries.add(new AlchemyWireCodec.FuguEntry(
                    kind.id(),
                    PotionTexts.name(kind),
                    PotionTexts.shortName(kind),
                    PotionTexts.loreFirst(kind, tuning),
                    PotionTexts.loreSecond(kind, tuning),
                    durationSec,
                    concentratedSec,
                    host.shopPrice(kind),
                    PotionTexts.liquidRgb(kind),
                    discovered,
                    brewCount,
                    isNew,
                    entryIngredients,
                    AlchemyRecipeCatalog.materialNamesJa(entryIngredients),
                    hasAll));
        }

        List<AlchemyWireCodec.VanillaEntry> vanillaEntries = new ArrayList<>();
        for (AlchemyRecipeCatalog.VanillaRecipe recipe : AlchemyRecipeCatalog.vanillaRecipes()) {
            boolean hasAll = hasBottleOrCreative && hasMaterialsFromMap(invCounts, recipe.ingredients());
            vanillaEntries.add(new AlchemyWireCodec.VanillaEntry(
                    recipe.id(),
                    recipe.nameJa(),
                    recipe.summaryJa(),
                    recipe.liquidRgb(),
                    recipe.ingredients(),
                    AlchemyRecipeCatalog.materialNamesJa(recipe.ingredients()),
                    recipe.modifiersJa(),
                    hasAll));
        }

        List<AlchemyWireCodec.ActiveEffect> activeEffects = new ArrayList<>();
        for (Map.Entry<PotionKind, Long> active : host.activeRemainingMillis(player).entrySet()) {
            PotionKind kind = active.getKey();
            int remainingSec = Math.max(1, (int) Math.ceil(active.getValue() / 1000.0d));
            int totalSec = Math.max(remainingSec, tuning.durationSeconds(kind));
            activeEffects.add(new AlchemyWireCodec.ActiveEffect(
                    kind.id(),
                    PotionTexts.name(kind),
                    remainingSec,
                    totalSec,
                    PotionTexts.liquidRgb(kind)));
        }

        AlchemyCauldronManager.NearbyCauldronInfo nearby = session.cachedNearby;
        if (nearby == null || nowMs - session.nearbyCachedAtMs >= NEARBY_CACHE_TTL_MS) {
            nearby = cauldronManager.describeNearby(player);
            session.cachedNearby = nearby;
            session.nearbyCachedAtMs = nowMs;
        }

        String effectiveNotice = notice;
        if (effectiveNotice == null || effectiveNotice.isEmpty()) {
            if (!progressStore.isLoadedSuccessfully()) {
                effectiveNotice = "錬金進捗データ保護中（調合・記録停止）";
            } else if ("CAULDRON".equals(session.tab) && !cauldronManager.isLoadedSuccessfully()) {
                effectiveNotice = "錬金炉データ保護中（設置・撤去停止）";
            }
        }

        return new AlchemyWireCodec.AlchemySnapshot(
                session.open,
                ++session.seq,
                session.tab,
                session.selectedId,
                prog.rankLevel(),
                prog.rankTitleJa(),
                prog.xp(),
                prog.nextRankXp(),
                prog.concentrateChancePct(),
                // 分母（表示エントリ数）と分子を整合させる: 解禁時は発見済みの王殺し系も数え、
                // ゲートOFF時は従来23種のみで数える（23/23を維持）。
                BossPotionSpecs.snapshotDiscoveredCount(
                        prog.discoveredCounts(),
                        kind -> !kind.isBossPrep()
                                || isBossKindVisible(kind, host.isKindEnabled(kind), alchemistLevel)),
                fuguEntries.size(),
                prog.masterTitleUnlocked(),
                prog.completionRewardClaimed(),
                prog.minigameEnabled(),
                bottleCount,
                nearby.hasNearby(),
                nearby.summary(),
                nearby.ingredients(),
                nearby.stirring(),
                nearby.previewName(),
                nearby.previewRgb(),
                List.copyOf(fuguEntries),
                List.copyOf(vanillaEntries),
                List.copyOf(activeEffects),
                effectiveNotice == null ? "" : effectiveNotice);
    }

    private static boolean listeningChannel(Player player, String channel) {
        for (String c : player.getListeningPluginChannels()) {
            if (channel.equalsIgnoreCase(c)) {
                return true;
            }
        }
        return false;
    }

    private static Map<Material, Integer> inventoryCounts(Player player) {
        HashMap<Material, Integer> counts = new HashMap<>();
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (AlchemyCauldronManager.isPlainAlchemyIngredient(item)) {
                counts.merge(item.getType(), item.getAmount(), Integer::sum);
            }
        }
        return counts;
    }

    private static int countPlainGlassBottles(Player player) {
        return countAcceptedGlassBottles(player);
    }

    /** B-304: 平文瓶＋正規練習瓶の合計（UI 表示・事前チェック・消費で共通利用）。 */
    static int countAcceptedGlassBottles(Player player) {
        int count = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (AlchemyCauldronManager.isAcceptedEmptyGlassBottle(item)) {
                count += item.getAmount();
            }
        }
        return count;
    }

    private static boolean hasMaterialsFromMap(Map<Material, Integer> invCounts, List<String> ingredients) {
        Map<Material, Integer> req = toMaterialCounts(ingredients);
        if (req == null) {
            return false;
        }
        for (Map.Entry<Material, Integer> entry : req.entrySet()) {
            if (invCounts.getOrDefault(entry.getKey(), 0) < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    private static Map<Material, Integer> toMaterialCounts(List<String> keys) {
        LinkedHashMap<Material, Integer> map = new LinkedHashMap<>();
        for (String key : keys) {
            String norm = AlchemyRecipeCatalog.normalizeMaterial(key);
            if (norm == null) {
                return null;
            }
            Material mat = Material.matchMaterial(norm.toUpperCase(Locale.ROOT));
            if (mat == null || AlchemyCauldronManager.isAirMaterial(mat) || !AlchemyCauldronManager.isItemMaterial(mat)) {
                return null;
            }
            map.merge(mat, 1, Integer::sum);
        }
        return map;
    }

    private static boolean hasAllMaterials(Player player, Map<Material, Integer> required) {
        Map<Material, Integer> counts = inventoryCounts(player);
        int bottles = countPlainGlassBottles(player);
        for (Map.Entry<Material, Integer> e : required.entrySet()) {
            int have = e.getKey() == Material.GLASS_BOTTLE
                    ? bottles
                    : counts.getOrDefault(e.getKey(), 0);
            if (have < e.getValue()) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasEmptyStorageSlot(Player player) {
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item == null || AlchemyCauldronManager.isAirMaterial(item.getType())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Refined-residue lookup that never calls {@code BossPotionSpecs.refinedIdOf} for
     * meta-less stacks (that method calls registry-backed {@code Material.isAir()} first,
     * which fails class initialization in headless Paper 26.2 tests).
     */
    private static String refinedIdOfSafe(ItemStack item) {
        if (item == null || !item.hasItemMeta() || AlchemyCauldronManager.isAirMaterial(item.getType())) {
            return null;
        }
        return BossPotionSpecs.refinedIdOf(item);
    }

    private static Map<String, Integer> refinedCounts(Player player) {
        HashMap<String, Integer> counts = new HashMap<>();
        for (ItemStack item : player.getInventory().getStorageContents()) {
            String refinedId = refinedIdOfSafe(item);
            if (refinedId != null) {
                counts.merge(refinedId, item.getAmount(), Integer::sum);
            }
        }
        return counts;
    }

    private static boolean hasBossMaterials(
            Map<Material, Integer> invCounts, Map<String, Integer> refinedCounts, BossPotionSpecs.Spec spec) {
        // Material.NETHER_WART が BossPotionSpecs.BASE_MATERIAL_KEY（nether_wart）に対応する。
        if (spec.requiresBaseMaterial() && invCounts.getOrDefault(Material.NETHER_WART, 0) < 1) {
            return false;
        }
        if (spec.requiresBothRefined()) {
            return spec.refinedIds().stream().allMatch(id -> refinedCounts.getOrDefault(id, 0) >= 1);
        }
        return spec.refinedIds().stream().anyMatch(id -> refinedCounts.getOrDefault(id, 0) >= 1);
    }

    /** 消費する精錬残滓 ID 群を選ぶ（代替は所持している最初の 1 種、深淵は両方）。不足時は null。 */
    private static List<String> chooseRefinedToConsume(Player player, BossPotionSpecs.Spec spec) {
        Map<String, Integer> counts = refinedCounts(player);
        if (spec.requiresBothRefined()) {
            return spec.refinedIds().stream().allMatch(id -> counts.getOrDefault(id, 0) >= 1)
                    ? spec.refinedIds()
                    : null;
        }
        for (String refinedId : spec.refinedIds()) {
            if (counts.getOrDefault(refinedId, 0) >= 1) {
                return List.of(refinedId);
            }
        }
        return null;
    }

    /** B-304: 原子消費の結果（成功可否と、練習瓶を1本でも消費したか）。 */
    record ConsumeOutcome(boolean success, boolean consumedTrialBottle) {}

    private static boolean consumeMaterialsAtomically(
            Player player, Map<Material, Integer> required, List<String> refinedToConsume) {
        return consumeMaterialsAtomicallyWithTrialFlag(player, required, refinedToConsume).success();
    }

    /**
     * 素材を原子的消費する。瓶は平文瓶＋正規練習瓶を受け付け、消費した瓶に練習瓶が
     * 含まれていたかを捕捉する（失敗時はインベントリを一切変更しない＝原子性維持）。
     */
    static ConsumeOutcome consumeMaterialsAtomicallyWithTrialFlag(
            Player player, Map<Material, Integer> required, List<String> refinedToConsume) {
        boolean consumedTrialBottle = false;
        ItemStack[] contents = player.getInventory().getStorageContents();
        ItemStack[] copy = new ItemStack[contents.length];
        for (int i = 0; i < contents.length; i++) {
            copy[i] = contents[i] == null ? null : contents[i].clone();
        }
        for (Map.Entry<Material, Integer> entry : required.entrySet()) {
            int rem = entry.getValue();
            Material mat = entry.getKey();
            for (int i = 0; i < copy.length && rem > 0; i++) {
                ItemStack item = copy[i];
                if (item == null || item.getType() != mat) {
                    continue;
                }
                boolean plain = mat == Material.GLASS_BOTTLE
                        ? AlchemyCauldronManager.isAcceptedEmptyGlassBottle(item)
                        : AlchemyCauldronManager.isPlainAlchemyIngredient(item);
                if (!plain) {
                    continue;
                }
                int take = Math.min(rem, item.getAmount());
                if (take > 0 && mat == Material.GLASS_BOTTLE
                        && AlchemyCauldronManager.isTrialGlassBottle(item)) {
                    consumedTrialBottle = true;
                }
                rem -= take;
                if (item.getAmount() <= take) {
                    copy[i] = null;
                } else {
                    item.setAmount(item.getAmount() - take);
                }
            }
            if (rem > 0) {
                return new ConsumeOutcome(false, false);
            }
        }
        for (String refinedId : refinedToConsume) {
            boolean consumed = false;
            for (int i = 0; i < copy.length && !consumed; i++) {
                ItemStack item = copy[i];
                if (item != null && refinedId.equals(refinedIdOfSafe(item))) {
                    if (item.getAmount() <= 1) {
                        copy[i] = null;
                    } else {
                        item.setAmount(item.getAmount() - 1);
                    }
                    consumed = true;
                }
            }
            if (!consumed) {
                return new ConsumeOutcome(false, false);
            }
        }
        player.getInventory().setStorageContents(copy);
        return new ConsumeOutcome(true, consumedTrialBottle);
    }
}
