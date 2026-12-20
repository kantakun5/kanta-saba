package dev.fugu.enchant.forge;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.enchant.EnchantBridgeConfig;
import dev.fugu.enchant.EnchantHands;
import dev.fugu.enchant.EnchantLevels;
import dev.fugu.enchant.EnchantLoreService;
import dev.fugu.enchant.EnchantStatLore;
import dev.fugu.enchant.EnchantTrueLevels;
import dev.fugu.enchant.UnbreakingDurability;
import dev.fugu.enchant.forge.ForgeWireCodec.EnchantRowPayload;
import dev.fugu.enchant.forge.ForgeWireCodec.MaterialChoicePayload;
import dev.fugu.enchant.forge.ForgeWireCodec.PreviewPayload;
import dev.fugu.enchant.forge.ForgeWireCodec.SequencePayload;
import dev.fugu.enchant.forge.ForgeWireCodec.SlotPayload;
import dev.fugu.enchant.forge.ForgeWireCodec.SnapshotPayload;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Core server-authoritative Enchant Forge service (B-202).
 *
 * <p>Guarantees:
 * - Strict snapshot verification before/after async SINK charge (automatic 100% refund on any mismatch)
 * - Locked inventory slots during the 3.8s anvil tug-of-war animation (zero dupes, zero loss, zero reroll abuse)
 * - Immediate deterministic commit on disconnect or plugin shutdown once charged
 * - Full preservation of {@code fugu:gacha_prize}, {@code fugu:enchant_true_*}, B-160 affixes, and durability pools
 * - Clean SPI hook to {@link SmithingSkillService} for future Smithing life-skill integration
 */
public final class ForgeSessionService {
    public static final double MAX_ANVIL_REACH = 6.5;
    private static final SecureRandom RNG = new SecureRandom();

    public static final class SessionState {
        final UUID playerId;
        ForgeWorldStage.BlockPosKey anvilKey;
        int baseSlot = -1;
        int materialSlot = -1;
        final Set<String> selectedEnchants = new LinkedHashSet<>();
        long cachedBalanceMinor;
        int currencyScale = 2;
        boolean balanceAvailable;
        String phase = "PREP";
        SequencePayload lastSequence;
        String notice = "";
        boolean noticeError;
        boolean chargingInFlight;
        PendingForgeRun activeRun;
        boolean classicMode;
        boolean classicUiOpen;

        SessionState(UUID playerId, ForgeWorldStage.BlockPosKey anvilKey) {
            this.playerId = playerId;
            this.anvilKey = anvilKey;
        }
    }

    private static final class PendingForgeRun {
        final long attemptId;
        final String attemptNonce;
        final int baseSlot;
        final int materialSlot;
        final String baseFingerprint;
        final String materialFingerprint;
        final List<String> selectedEnchants;
        final Map<String, Integer> appliedTargets;
        final ForgeMath.Outcome outcome;
        final boolean curseInflicted;
        final List<Enchantment> cursesToInflict;
        final boolean materialGachaPrize;
        final String degradedEnchantKey;
        final String degradedEnchantJa;
        final int degradedFromLv;
        final int degradedToLv;
        final long chargedMinor;
        final int chargedScale;
        final int chargedXpLevels;
        final int maxTargetLevel;
        final SequencePayload sequence;
        boolean finalized;

        PendingForgeRun(
                long attemptId,
                String attemptNonce,
                int baseSlot,
                int materialSlot,
                String baseFingerprint,
                String materialFingerprint,
                List<String> selectedEnchants,
                Map<String, Integer> appliedTargets,
                ForgeMath.Outcome outcome,
                boolean curseInflicted,
                List<Enchantment> cursesToInflict,
                boolean materialGachaPrize,
                String degradedEnchantKey,
                String degradedEnchantJa,
                int degradedFromLv,
                int degradedToLv,
                long chargedMinor,
                int chargedScale,
                int chargedXpLevels,
                int maxTargetLevel,
                SequencePayload sequence) {
            this.attemptId = attemptId;
            this.attemptNonce = attemptNonce;
            this.baseSlot = baseSlot;
            this.materialSlot = materialSlot;
            this.baseFingerprint = baseFingerprint;
            this.materialFingerprint = materialFingerprint;
            this.selectedEnchants = selectedEnchants;
            this.appliedTargets = appliedTargets;
            this.outcome = outcome;
            this.curseInflicted = curseInflicted;
            this.cursesToInflict = cursesToInflict;
            this.materialGachaPrize = materialGachaPrize;
            this.degradedEnchantKey = degradedEnchantKey;
            this.degradedEnchantJa = degradedEnchantJa;
            this.degradedFromLv = degradedFromLv;
            this.degradedToLv = degradedToLv;
            this.chargedMinor = chargedMinor;
            this.chargedScale = chargedScale;
            this.chargedXpLevels = chargedXpLevels;
            this.maxTargetLevel = maxTargetLevel;
            this.sequence = sequence;
        }
    }

    private final JavaPlugin plugin;
    private final EnchantBridgeConfig bridgeConfig;
    private final EnchantLoreService loreService;
    private final ForgeEconomyBridge economy;
    private final ForgeWorldStage worldStage;
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Set<UUID> classicPreference = ConcurrentHashMap.newKeySet();
    private final AtomicLong attemptSeq = new AtomicLong(1L);
    private volatile BiConsumer<Player, SnapshotPayload> snapshotPusher;
    private volatile BiConsumer<Player, SnapshotPayload> classicGuiUpdater;

    public ForgeSessionService(
            JavaPlugin plugin,
            EnchantBridgeConfig bridgeConfig,
            EnchantLoreService loreService,
            ForgeEconomyBridge economy,
            ForgeWorldStage worldStage) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.bridgeConfig = Objects.requireNonNull(bridgeConfig, "bridgeConfig");
        this.loreService = loreService;
        this.economy = Objects.requireNonNull(economy, "economy");
        this.worldStage = Objects.requireNonNull(worldStage, "worldStage");
    }

    public void setSnapshotPusher(BiConsumer<Player, SnapshotPayload> pusher) {
        this.snapshotPusher = pusher;
    }

    public void setClassicGuiUpdater(BiConsumer<Player, SnapshotPayload> updater) {
        this.classicGuiUpdater = updater;
    }

    public boolean prefersClassic(UUID playerId) {
        return playerId != null && classicPreference.contains(playerId);
    }

    public boolean toggleClassicPreference(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        if (classicPreference.contains(playerId)) {
            classicPreference.remove(playerId);
            return false;
        }
        classicPreference.add(playerId);
        return true;
    }

    private ForgeSmithingBridge.SkillSnapshot querySmithing(UUID playerId) {
        return ForgeSmithingBridge.query(playerId);
    }

    public SessionState sessionOf(UUID playerId) {
        return playerId == null ? null : sessions.get(playerId);
    }

    /** Returns true if the player has a charge or active forge animation locking their selected slots. */
    public boolean isSlotLocked(UUID playerId, int invSlot) {
        SessionState st = sessions.get(playerId);
        if (st == null) {
            return false;
        }
        if (st.chargingInFlight) {
            return invSlot == st.baseSlot || invSlot == st.materialSlot;
        }
        PendingForgeRun run = st.activeRun;
        if (run != null && !run.finalized) {
            return invSlot == run.baseSlot || invSlot == run.materialSlot;
        }
        return false;
    }

    public boolean isForgeBusy(UUID playerId) {
        SessionState st = sessions.get(playerId);
        if (st == null) {
            return false;
        }
        return st.chargingInFlight || (st.activeRun != null && !st.activeRun.finalized);
    }

    public boolean isAnvilActivelyForging(Block anvilBlock) {
        return anvilBlock != null && worldStage.isAnvilActivelyForging(ForgeWorldStage.BlockPosKey.of(anvilBlock));
    }

    /**
     * True when the given anvil block (or its support cell) has a charging or actively forging
     * session bound to it (B-243a QoL guard surface). {@link #isForgeBusy(UUID)} remains the
     * per-player check.
     */
    public boolean isAnvilChargingOrActive(Block anvilBlock) {
        if (anvilBlock == null || worldStage == null) {
            return false;
        }
        ForgeWorldStage.BlockPosKey key = ForgeWorldStage.BlockPosKey.of(anvilBlock);
        if (worldStage.isAnvilActivelyForging(key)) {
            return true;
        }
        ForgeWorldStage.BlockPosKey above =
                ForgeWorldStage.BlockPosKey.of(anvilBlock.getRelative(0, 1, 0));
        if (worldStage.isAnvilActivelyForging(above)) {
            return true;
        }
        for (SessionState st : sessions.values()) {
            boolean busy = st.chargingInFlight || (st.activeRun != null && !st.activeRun.finalized);
            if (busy && st.anvilKey != null && (st.anvilKey.equals(key) || st.anvilKey.equals(above))) {
                return true;
            }
        }
        return false;
    }

    public void refreshView(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        SessionState st = sessions.get(player.getUniqueId());
        if (st != null) {
            pushView(player, st);
        }
    }

    private static boolean isForbiddenWorld(World world) {
        return world == null || world.getName().toLowerCase(Locale.ROOT).startsWith("fugu_raid");
    }

    public void openAtAnvil(Player player, Block anvilBlock, boolean forceClassic) {
        if (player == null
                || player.isDead()
                || player.getGameMode() == GameMode.SPECTATOR
                || anvilBlock == null
                || !ForgeEligibility.isAnvilBlock(anvilBlock.getType())) {
            return;
        }
        if (isForbiddenWorld(anvilBlock.getWorld()) || isForbiddenWorld(player.getWorld())) {
            player.sendMessage(Component.text("このワールドでは鍛造できません", NamedTextColor.RED));
            return;
        }
        ForgeWorldStage.BlockPosKey anvilKey = ForgeWorldStage.BlockPosKey.of(anvilBlock);
        if (worldStage.isAnvilBusy(anvilKey, player.getUniqueId())) {
            player.sendMessage(Component.text("この金床は別のプレイヤーが鍛造中です", NamedTextColor.RED));
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), id -> new SessionState(id, anvilKey));
        if (isForgeBusy(player.getUniqueId())) {
            // Already charging or forging: re-open view without mutating active state
            st.classicMode = forceClassic || prefersClassic(player.getUniqueId());
            st.classicUiOpen = st.classicMode;
            pushView(player, st);
            return;
        }
        st.anvilKey = anvilKey;
        st.phase = "PREP";
        st.lastSequence = null;
        st.notice = "ベース装備と素材を選んで鍛造できます";
        st.noticeError = false;
        st.classicMode = forceClassic || prefersClassic(player.getUniqueId());
        st.classicUiOpen = st.classicMode;
        revalidateSelection(player, st);
        pushView(player, st);
        refreshBalanceAsync(player, st);
    }

    /**
     * B-237 Wave B: opens the forge at the anvil whose server-side {@link AnvilInventory} is
     * currently open for {@code player} (vanilla {@code AnvilScreen} chip direct transition).
     * Never scans nearby blocks or picks a different anvil: when the open container cannot be
     * strictly re-validated, it only sends guidance and leaves the open screen untouched.
     *
     * @return true only when the forge was opened at the currently open anvil
     */
    public boolean tryOpenFromCurrentAnvilContainer(Player player, boolean companionSupported) {
        if (player == null
                || !player.isOnline()
                || player.isDead()
                || player.getGameMode() == GameMode.SPECTATOR) {
            return false;
        }
        if (player.isPermissionSet("fugu.enchant.forge") && !player.hasPermission("fugu.enchant.forge")) {
            player.sendMessage(Component.text("[鍛造] 鍛造を開く権限がありません", NamedTextColor.RED));
            return false;
        }
        if (isForbiddenWorld(player.getWorld())) {
            player.sendMessage(Component.text("このワールドでは鍛造できません", NamedTextColor.RED));
            return false;
        }
        if (isForgeBusy(player.getUniqueId())) {
            player.sendMessage(Component.text("[鍛造] 現在鍛造が進行中です", NamedTextColor.RED));
            return false;
        }
        String unconfirmedAnvil =
                "[鍛造] 現在開いている金床を確認できません。金床の前で Shift+右クリックしてください";
        var view = player.getOpenInventory();
        var top = view == null ? null : view.getTopInventory();
        if (!(top instanceof AnvilInventory anvilInv)) {
            player.sendMessage(Component.text(unconfirmedAnvil, NamedTextColor.RED));
            return false;
        }
        Location loc = anvilInv.getLocation();
        if (loc == null
                || loc.getWorld() == null
                || !loc.getWorld().equals(player.getWorld())
                || isForbiddenWorld(loc.getWorld())) {
            player.sendMessage(Component.text(unconfirmedAnvil, NamedTextColor.RED));
            return false;
        }
        Block anvilBlock = loc.getBlock();
        if (anvilBlock == null || !ForgeEligibility.isAnvilBlock(anvilBlock.getType())) {
            player.sendMessage(Component.text(unconfirmedAnvil, NamedTextColor.RED));
            return false;
        }
        Location pLoc = player.getLocation();
        boolean tooFar =
                pLoc == null || pLoc.getWorld() == null || !loc.getWorld().equals(pLoc.getWorld());
        if (!tooFar) {
            double dx = pLoc.getX() - (anvilBlock.getX() + 0.5);
            double dy = pLoc.getY() - (anvilBlock.getY() + 0.5);
            double dz = pLoc.getZ() - (anvilBlock.getZ() + 0.5);
            tooFar = dx * dx + dy * dy + dz * dz > MAX_ANVIL_REACH * MAX_ANVIL_REACH;
        }
        if (tooFar) {
            player.sendMessage(
                    Component.text(
                            "[鍛造] 金床から離れすぎています。金床の前で Shift+右クリックしてください",
                            NamedTextColor.RED));
            return false;
        }
        ForgeWorldStage.BlockPosKey anvilKey = ForgeWorldStage.BlockPosKey.of(anvilBlock);
        if (worldStage.isAnvilBusy(anvilKey, player.getUniqueId())
                || isAnvilChargingOrActive(anvilBlock)) {
            player.sendMessage(Component.text("この金床は現在鍛造中です", NamedTextColor.RED));
            return false;
        }
        boolean useClassic = prefersClassic(player.getUniqueId()) || !companionSupported;
        if (!useClassic) {
            // Close the server-side AnvilInventory first so its slot contents return to the
            // player inventory before the first forge snapshot is built from them.
            player.closeInventory();
            openAtAnvil(player, anvilBlock, false);
        } else {
            openAtAnvil(player, anvilBlock, true);
        }
        return true;
    }

    public void handleSelectBase(Player player, int slot) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || isForgeBusy(player.getUniqueId())) {
            return;
        }
        if (slot < 0 || slot > 35) {
            return;
        }
        ItemStack stack = player.getInventory().getItem(slot);
        if (!ForgeEligibility.isBaseEligible(stack)) {
            st.notice = "このアイテムはベース装備にできません";
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        st.baseSlot = slot;
        if (st.materialSlot == slot) {
            st.materialSlot = -1;
            st.selectedEnchants.clear();
        }
        st.phase = "PREP";
        st.lastSequence = null;
        st.notice = "ベース装備をセットしました: " + ForgeEligibility.displayNameJa(stack);
        st.noticeError = false;
        reconcileSelectedEnchants(player, st);
        pushView(player, st);
    }

    public void handleSelectMaterial(Player player, int slot) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || isForgeBusy(player.getUniqueId())) {
            return;
        }
        if (slot < 0 || slot > 35) {
            return;
        }
        if (slot == st.baseSlot) {
            st.notice = "ベース装備と同じ枠は素材にできません";
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        ItemStack stack = player.getInventory().getItem(slot);
        if (!ForgeEligibility.isMaterialEligible(stack)) {
            st.notice = "エンチャントが付いた非保護アイテムのみ素材にできます";
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        st.materialSlot = slot;
        st.selectedEnchants.clear();
        st.phase = "PREP";
        st.lastSequence = null;
        // Auto-select first selectable non-curse enchant for immediate smooth preview
        ItemStack baseStack = st.baseSlot >= 0 ? player.getInventory().getItem(st.baseSlot) : null;
        for (Map.Entry<Enchantment, Integer> entry : EnchantStatLore.enchantsOf(stack).entrySet()) {
            String norm = normalizeKey(entry.getKey());
            if (norm == null || ForgeMath.isCurseKey(norm)) {
                continue;
            }
            if (conflictWithBase(norm, baseStack) == null) {
                st.selectedEnchants.add(norm);
                break;
            }
        }
        st.notice = "素材をセットしました: " + ForgeEligibility.displayNameJa(stack);
        st.noticeError = false;
        reconcileSelectedEnchants(player, st);
        pushView(player, st);
    }

    public void handleClearBase(Player player) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || isForgeBusy(player.getUniqueId())) {
            return;
        }
        st.baseSlot = -1;
        st.phase = "PREP";
        st.lastSequence = null;
        st.notice = "ベース装備を解除しました";
        st.noticeError = false;
        reconcileSelectedEnchants(player, st);
        pushView(player, st);
    }

    public void handleClearMaterial(Player player) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || isForgeBusy(player.getUniqueId())) {
            return;
        }
        st.materialSlot = -1;
        st.selectedEnchants.clear();
        st.phase = "PREP";
        st.lastSequence = null;
        st.notice = "素材を解除しました";
        st.noticeError = false;
        pushView(player, st);
    }

    public void handleToggleEnchant(Player player, String rawKey) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || isForgeBusy(player.getUniqueId())) {
            return;
        }
        String norm = EnchantBridgeContract.normalizeEnchantKey(rawKey);
        if (norm == null || ForgeMath.isCurseKey(norm)) {
            return;
        }
        if (st.selectedEnchants.contains(norm)) {
            st.selectedEnchants.remove(norm);
            st.notice = "";
            st.noticeError = false;
            pushView(player, st);
            return;
        }
        ItemStack mat = st.materialSlot >= 0 ? player.getInventory().getItem(st.materialSlot) : null;
        ItemStack base = st.baseSlot >= 0 ? player.getInventory().getItem(st.baseSlot) : null;
        if (mat == null || !hasEnchantKey(mat, norm)) {
            return;
        }
        String baseConflict = conflictWithBase(norm, base);
        if (baseConflict != null) {
            st.notice = baseConflict;
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        for (String existing : st.selectedEnchants) {
            if (ForgeMath.isExclusiveConflict(norm, existing)) {
                st.notice = "幸運とシルクタッチは同時に選べません";
                st.noticeError = true;
                pushView(player, st);
                return;
            }
        }
        st.selectedEnchants.add(norm);
        st.notice = "";
        st.noticeError = false;
        pushView(player, st);
    }

    public void handleSelectAll(Player player) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || isForgeBusy(player.getUniqueId())) {
            return;
        }
        ItemStack mat = st.materialSlot >= 0 ? player.getInventory().getItem(st.materialSlot) : null;
        ItemStack base = st.baseSlot >= 0 ? player.getInventory().getItem(st.baseSlot) : null;
        if (mat == null) {
            return;
        }
        st.selectedEnchants.clear();
        for (Enchantment e : EnchantStatLore.enchantsOf(mat).keySet()) {
            String norm = normalizeKey(e);
            if (norm == null || ForgeMath.isCurseKey(norm)) {
                continue;
            }
            if (conflictWithBase(norm, base) != null) {
                continue;
            }
            boolean clash = false;
            for (String prev : st.selectedEnchants) {
                if (ForgeMath.isExclusiveConflict(norm, prev)) {
                    clash = true;
                    break;
                }
            }
            if (!clash) {
                st.selectedEnchants.add(norm);
            }
        }
        st.notice = "選択可能なエンチャントをすべて選択しました";
        st.noticeError = false;
        pushView(player, st);
    }

    public void handleClearSelection(Player player) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || isForgeBusy(player.getUniqueId())) {
            return;
        }
        st.selectedEnchants.clear();
        st.notice = "選択を解除しました";
        st.noticeError = false;
        pushView(player, st);
    }

    public void handleResetPrep(Player player) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || isForgeBusy(player.getUniqueId())) {
            return;
        }
        st.phase = "PREP";
        st.lastSequence = null;
        st.selectedEnchants.clear();
        revalidateSelection(player, st);
        st.notice = "次の鍛造を準備できます";
        st.noticeError = false;
        pushView(player, st);
        refreshBalanceAsync(player, st);
    }

    public void handleSwitchToClassic(Player player) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null
                || player.isDead()
                || player.getGameMode() == GameMode.SPECTATOR
                || isForgeBusy(player.getUniqueId())) {
            return;
        }
        if (resolveValidAnvil(player, st.anvilKey) == null) {
            return;
        }
        st.classicMode = true;
        st.classicUiOpen = true;
        pushView(player, st);
    }

    public void onClassicGuiClosed(Player player) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.get(player.getUniqueId());
        if (st != null) { 
            st.classicUiOpen = false;
            if (!isForgeBusy(player.getUniqueId())) {
                sessions.remove(player.getUniqueId(), st);
            }
        }
    }

    public void handleClose(Player player) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.get(player.getUniqueId());
        if (st != null) {
            st.classicUiOpen = false;
            if (!isForgeBusy(player.getUniqueId())) {
                sessions.remove(player.getUniqueId(), st);
            }
        }
    }

    public void handleStartForge(Player player, String clientTermsFingerprint) {
        SessionState st = sessions.get(player.getUniqueId());
        if (st == null || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        if (isForgeBusy(player.getUniqueId())) {
            st.notice = "鍛造が進行中です";
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        Block anvilBlock = resolveValidAnvil(player, st.anvilKey);
        if (anvilBlock == null) {
            st.notice = "金床の近く（6.5m以内）で実行してください";
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        if (worldStage.isAnvilBusy(st.anvilKey, player.getUniqueId())) {
            st.notice = "この金床は別のプレイヤーが鍛造中です";
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        revalidateSelection(player, st);
        SnapshotPayload snap = buildSnapshot(player, st);
        if (!snap.preview().canStart()) {
            st.notice = snap.preview().blockReason();
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        if (clientTermsFingerprint == null
                || clientTermsFingerprint.isEmpty()
                || !clientTermsFingerprint.equals(snap.termsFingerprint())) {
            st.notice = "条件が変化したため再確認してください";
            st.noticeError = true;
            pushView(player, st);
            return;
        }
        ItemStack baseStack = player.getInventory().getItem(st.baseSlot);
        ItemStack matStack = player.getInventory().getItem(st.materialSlot);
        if (!ForgeEligibility.isBaseEligible(baseStack) || !ForgeEligibility.isMaterialEligible(matStack)) {
            st.notice = "対象アイテムが変化しました";
            st.noticeError = true;
            pushView(player, st);
            return;
        }

        final int lockedBaseSlot = st.baseSlot;
        final int lockedMatSlot = st.materialSlot;
        final String baseFp = itemFingerprint(baseStack);
        final String matFp = itemFingerprint(matStack);
        final List<String> chosen = List.copyOf(st.selectedEnchants);
        final long totalCostMinor = snap.preview().totalCostMinor();
        final int costScale = st.currencyScale;
        final int reqXp = snap.preview().requiredXpLevels();
        final long attemptId = attemptSeq.getAndIncrement();
        final String attemptNonce = attemptId + ":" + UUID.randomUUID();

        st.chargingInFlight = true;
        st.notice = "鍛造費用を決済中...";
        st.noticeError = false;
        pushView(player, st);

        economy.chargeSinkAsync(
                player.getUniqueId(),
                totalCostMinor,
                costScale,
                attemptNonce,
                outcome -> {
                    st.chargingInFlight = false;
                    if (outcome != ForgeEconomyBridge.ChargeOutcome.CHARGED) {
                        st.notice =
                                outcome == ForgeEconomyBridge.ChargeOutcome.INSUFFICIENT_FUNDS
                                        ? "コインが不足しています"
                                        : "経済システムが応答しません（課金なし）";
                        st.noticeError = true;
                        if (player.isOnline()) {
                            pushView(player, st);
                            refreshBalanceAsync(player, st);
                        }
                        return;
                    }
                    // Charged! Re-verify strictly on main thread before committing.
                    if (!player.isOnline() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
                        economy.refundAsync(player.getUniqueId(), totalCostMinor, costScale, "offline-" + attemptNonce);
                        return;
                    }
                    Block liveAnvil = resolveValidAnvil(player, st.anvilKey);
                    ItemStack liveBase = player.getInventory().getItem(lockedBaseSlot);
                    ItemStack liveMat = player.getInventory().getItem(lockedMatSlot);
                    if (liveAnvil == null
                            || worldStage.isAnvilBusy(st.anvilKey, player.getUniqueId())
                            || !ForgeEligibility.isBaseEligible(liveBase)
                            || !ForgeEligibility.isMaterialEligible(liveMat)
                            || !baseFp.equals(itemFingerprint(liveBase))
                            || !matFp.equals(itemFingerprint(liveMat))
                            || player.getLevel() < reqXp) {
                        economy.refundAsync(player.getUniqueId(), totalCostMinor, costScale, "mismatch-" + attemptNonce);
                        st.notice = "条件不一致のため全額返金しました";
                        st.noticeError = true;
                        pushView(player, st);
                        refreshBalanceAsync(player, st);
                        return;
                    }
                    // Consume XP immediately, determine server-authoritative outcome, and start 3.8s stage!
                    player.setLevel(Math.max(0, player.getLevel() - reqXp));
                    st.cachedBalanceMinor = Math.max(0L, st.cachedBalanceMinor - totalCostMinor);

                    PendingForgeRun run =
                            planForgeRun(
                                    player,
                                    attemptId,
                                    attemptNonce,
                                    lockedBaseSlot,
                                    lockedMatSlot,
                                    baseFp,
                                    matFp,
                                    liveBase,
                                    liveMat,
                                    chosen,
                                    totalCostMinor,
                                    costScale,
                                    reqXp);
                    st.activeRun = run;
                    st.phase = "FORGING";
                    st.lastSequence = run.sequence;
                    st.notice = "金床で鍛造中…！";
                    st.noticeError = false;

                    boolean started =
                            worldStage.startStage(
                                    player,
                                    liveAnvil,
                                    liveBase,
                                    liveMat,
                                    run.outcome,
                                    new ForgeMath.TugTimeline(
                                            run.sequence.dramaPattern(),
                                            run.sequence.strikeTimesMs(),
                                            run.sequence.tugPositions()),
                                    run.sequence.resultHeadline(),
                                    () -> finalizeRun(Bukkit.getPlayer(player.getUniqueId()), player.getUniqueId(), run, false));
                    if (!started) {
                        // Fallback: finalize immediately without losing anything
                        finalizeRun(player, player.getUniqueId(), run, false);
                        return;
                    }
                    pushView(player, st);
                });
    }

    private PendingForgeRun planForgeRun(
            Player player,
            long attemptId,
            String attemptNonce,
            int baseSlot,
            int matSlot,
            String baseFp,
            String matFp,
            ItemStack baseStack,
            ItemStack matStack,
            List<String> chosen,
            long chargedMinor,
            int chargedScale,
            int chargedXpLevels) {
        UUID pid = player.getUniqueId();
        ForgeSmithingBridge.SkillSnapshot skill = querySmithing(pid);
        double skillSuccess = skill.successBonusPct();
        double skillGreat = skill.greatSuccessBonusPct();
        double skillCritRed = skill.critFailReductionPct();
        double skillCurseRes = skill.curseResistFactor();

        Map<String, Integer> baseMap = toNormalizedMap(baseStack);
        Map<String, Integer> matMap = toNormalizedMap(matStack);

        int maxTarget = 1;
        for (String key : chosen) {
            int bLv = baseMap.getOrDefault(key, 0);
            int mLv = matMap.getOrDefault(key, 1);
            maxTarget = Math.max(maxTarget, ForgeMath.computeMergeLevel(bLv, mLv, false));
        }
        double finalSuccess = ForgeMath.finalSuccessRatePct(maxTarget, chosen.size(), skillSuccess);
        double greatWithin = ForgeMath.greatSuccessWithinSuccessPct(skillGreat);
        double critWithin = ForgeMath.critFailWithinFailPct(skillCritRed);

        ForgeMath.Outcome outcome =
                ForgeMath.rollOutcome(
                        finalSuccess,
                        greatWithin,
                        critWithin,
                        RNG.nextDouble() * 100.0,
                        RNG.nextDouble() * 100.0);

        Map<String, Integer> appliedTargets = new LinkedHashMap<>();
        if (outcome.isWin()) {
            boolean great = outcome == ForgeMath.Outcome.GREAT_SUCCESS;
            for (String key : chosen) {
                int bLv = baseMap.getOrDefault(key, 0);
                int mLv = matMap.getOrDefault(key, 1);
                appliedTargets.put(key, ForgeMath.computeMergeLevel(bLv, mLv, great));
            }
        }

        // Curse transfer roll (only curses donor carries that base does NOT already possess)
        List<Enchantment> donorCurses = collectNewCurses(baseStack, matStack);
        boolean curseInflicted = false;
        if (!donorCurses.isEmpty()) {
            double curseChance = ForgeMath.curseRiskPct(outcome, skillCurseRes);
            if (curseChance > 0.0 && RNG.nextDouble() * 100.0 < curseChance) {
                curseInflicted = true;
            }
        }

        // Crit fail degradation target: prefer highest base enchant among chosen, else highest non-curse base enchant
        String degKey = "";
        String degJa = "";
        int degFrom = 0;
        int degTo = 0;
        if (outcome == ForgeMath.Outcome.CRIT_FAIL) {
            String pick = null;
            int pickLv = 0;
            for (String k : chosen) {
                int lv = baseMap.getOrDefault(k, 0);
                if (lv > pickLv) {
                    pick = k;
                    pickLv = lv;
                }
            }
            if (pick == null) {
                for (Map.Entry<String, Integer> e : baseMap.entrySet()) {
                    if (!ForgeMath.isCurseKey(e.getKey()) && e.getValue() > pickLv) {
                        pick = e.getKey();
                        pickLv = e.getValue();
                    }
                }
            }
            if (pick != null && pickLv > 1) {
                degKey = pick;
                degJa = ForgeEligibility.enchantNameJa(pick);
                degFrom = pickLv;
                degTo = ForgeMath.computeCritFailDegradedLevel(pickLv);
            }
        }

        ForgeMath.TugTimeline timeline = ForgeMath.buildTugTimeline(outcome, RNG.nextLong());
        String headline =
                switch (outcome) {
                    case GREAT_SUCCESS -> "★ 大成功!! ★";
                    case SUCCESS -> "✔ 錬成成功!";
                    case FAIL -> "✖ 錬成失敗…";
                    case CRIT_FAIL -> "⚠ 大失敗…!";
                };
        int durLost =
                (!outcome.isWin() && isBreakableGear(baseStack))
                        ? ForgeMath.FAIL_DURABILITY_LOSS_PCT
                        : 0;
        String detail =
                buildResultDetail(outcome, appliedTargets, curseInflicted, degJa, degFrom, degTo, durLost);

        SequencePayload seq =
                new SequencePayload(
                        attemptId,
                        outcome.name(),
                        timeline.dramaPattern(),
                        ForgeMath.FORGE_DURATION_MS,
                        timeline.strikeTimesCopy(),
                        timeline.tugPositionsCopy(),
                        baseStack.getType().getKey().toString(),
                        ForgeEligibility.displayNameJa(baseStack),
                        matStack.getType().getKey().toString(),
                        ForgeEligibility.displayNameJa(matStack),
                        headline,
                        detail,
                        curseInflicted,
                        degJa,
                        degFrom,
                        degTo,
                        durLost);

        return new PendingForgeRun(
                attemptId,
                attemptNonce,
                baseSlot,
                matSlot,
                baseFp,
                matFp,
                chosen,
                appliedTargets,
                outcome,
                curseInflicted,
                donorCurses,
                EnchantTrueLevels.hasGachaPrize(matStack),
                degKey,
                degJa,
                degFrom,
                degTo,
                chargedMinor,
                chargedScale,
                chargedXpLevels,
                maxTarget,
                seq);
    }

    private void finalizeRun(Player directPlayer, UUID playerId, PendingForgeRun run, boolean quitting) {
        if (run == null || run.finalized) {
            return;
        }
        run.finalized = true;
        SessionState st = sessions.get(playerId);
        Player player = directPlayer != null ? directPlayer : Bukkit.getPlayer(playerId);
        if (player == null || (!quitting && !player.isOnline())) {
            economy.refundAsync(playerId, run.chargedMinor, run.chargedScale, "dc-" + run.attemptNonce);
            if (st != null) {
                st.activeRun = null;
                st.phase = "PREP";
            }
            return;
        }
        PlayerInventory inv = player.getInventory();
        ItemStack liveBase = inv.getItem(run.baseSlot);
        ItemStack liveMat = inv.getItem(run.materialSlot);
        if (!ForgeEligibility.isBaseEligible(liveBase)
                || !ForgeEligibility.isMaterialEligible(liveMat)
                || !run.baseFingerprint.equals(itemFingerprint(liveBase))
                || !run.materialFingerprint.equals(itemFingerprint(liveMat))) {
            economy.refundAsync(playerId, run.chargedMinor, run.chargedScale, "post-mismatch-" + run.attemptNonce);
            if (run.chargedXpLevels > 0) {
                player.setLevel(player.getLevel() + run.chargedXpLevels);
            }
            if (st != null) {
                st.activeRun = null;
                st.phase = "PREP";
                st.notice = "アイテム不整合を検知し全額返金しました";
                st.noticeError = true;
                if (!quitting) {
                    pushView(player, st);
                }
            }
            return;
        }

        // Consume 1 donor material
        if (liveMat.getAmount() > 1) {
            liveMat.setAmount(liveMat.getAmount() - 1);
            inv.setItem(run.materialSlot, liveMat);
        } else {
            inv.setItem(run.materialSlot, null);
        }

        // Apply result atomically to base item
        int resultingMaxLv = applyOutcomeToBase(liveBase, run);
        inv.setItem(run.baseSlot, liveBase);

        if (run.outcome.isWin()) {
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH7_FORGE);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
        }

        // Notify future Smithing life-skill SPI (both win & fail grant Smithing XP)
        ForgeSmithingBridge.recordAttempt(
                plugin.getLogger(),
                playerId,
                run.outcome.name(),
                run.maxTargetLevel,
                run.selectedEnchants.size(),
                run.chargedMinor,
                run.curseInflicted,
                resultingMaxLv);

        // Chat feedback
        sendOutcomeChat(player, run);

        if (st != null) {
            st.activeRun = null;
            st.phase = "RESULT";
            st.lastSequence = run.sequence;
            st.selectedEnchants.clear();
            if (inv.getItem(run.materialSlot) == null || !ForgeEligibility.isMaterialEligible(inv.getItem(run.materialSlot))) {
                st.materialSlot = -1;
            }
            st.notice = run.sequence.resultHeadline() + " " + run.sequence.resultDetail();
            st.noticeError = !run.outcome.isWin();
            if (!quitting) {
                pushView(player, st);
                refreshBalanceAsync(player, st);
            }
        }
    }

    private int applyOutcomeToBase(ItemStack liveBase, PendingForgeRun run) {
        ItemMeta meta = liveBase.getItemMeta();
        int resultingMaxLv = 0;
        if (meta == null) {
            return 0;
        }
        if (run.materialGachaPrize) {
            EnchantTrueLevels.markGachaPrize(meta);
        }
        if (run.outcome.isWin()) {
            for (Map.Entry<String, Integer> entry : run.appliedTargets.entrySet()) {
                Enchantment ench = resolveEnchant(entry.getKey());
                if (ench != null) {
                    setEnchantTrueAware(meta, ench, entry.getValue());
                    resultingMaxLv = Math.max(resultingMaxLv, entry.getValue());
                }
            }
        } else if (run.outcome == ForgeMath.Outcome.CRIT_FAIL
                && run.degradedEnchantKey != null
                && !run.degradedEnchantKey.isEmpty()
                && run.degradedToLv > 0) {
            Enchantment degEnch = resolveEnchant(run.degradedEnchantKey);
            if (degEnch != null) {
                setEnchantTrueAware(meta, degEnch, run.degradedToLv);
            }
        }
        if (run.curseInflicted && !run.cursesToInflict.isEmpty()) {
            for (Enchantment curse : run.cursesToInflict) {
                if (curse != null && !meta.hasEnchant(curse)) {
                    meta.addEnchant(curse, 1, true);
                }
            }
        }
        liveBase.setItemMeta(meta);

        // Re-sync expanded unbreaking durability pool BEFORE applying fail wear
        int unbreakingSoft =
                EnchantHands.soft(
                        EnchantLevels.level(liveBase, Enchantment.UNBREAKING),
                        bridgeConfig.softCap(Enchantment.UNBREAKING));
        if (unbreakingSoft > 0) {
            UnbreakingDurability.apply(liveBase, unbreakingSoft, plugin);
        }

        // Apply -25% durability wear on FAIL / CRIT_FAIL (never breaks item; >=1 durability left; skips unbreakable)
        if (!run.outcome.isWin()) {
            ItemMeta wearMeta = liveBase.getItemMeta();
            if (wearMeta != null && !wearMeta.isUnbreakable() && wearMeta instanceof Damageable dmg) {
                int maxDur =
                        dmg.hasMaxDamage()
                                ? dmg.getMaxDamage()
                                : liveBase.getType().getMaxDurability();
                if (maxDur > 1) {
                    int curDmg = dmg.hasDamage() ? dmg.getDamage() : 0;
                    dmg.setDamage(ForgeMath.computeFailDurabilityDamage(maxDur, curDmg));
                    liveBase.setItemMeta(wearMeta);
                }
            }
        }

        if (loreService != null) {
            loreService.refresh(liveBase);
        }
        return resultingMaxLv;
    }

    private static void sendOutcomeChat(Player player, PendingForgeRun run) {
        NamedTextColor msgColor =
                switch (run.outcome) {
                    case GREAT_SUCCESS -> NamedTextColor.GOLD;
                    case SUCCESS -> NamedTextColor.GREEN;
                    case FAIL -> NamedTextColor.RED;
                    case CRIT_FAIL -> NamedTextColor.DARK_RED;
                };
        player.sendMessage(
                Component.text("[鍛造] ", NamedTextColor.GOLD)
                        .append(Component.text(run.sequence.resultHeadline() + " ", msgColor))
                        .append(Component.text(run.sequence.resultDetail(), NamedTextColor.WHITE)));
    }

    /**
     * Commits any active forge run on player death without duplicating consumed materials in
     * {@link PlayerDeathEvent#getDrops()}.
     */
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (event == null) {
            return;
        }
        Player player = event.getEntity();
        UUID pid = player.getUniqueId();
        SessionState st = sessions.get(pid);
        if (st == null) {
            return;
        }
        worldStage.cancelForPlayer(pid);
        PendingForgeRun run = st.activeRun;
        if (run == null || run.finalized) {
            return;
        }
        if (event.getKeepInventory()) {
            finalizeRun(player, pid, run, true);
            return;
        }
        // Runs at EventPriority.LOW (before BindingCurseListener/VanishingCurseListener/DeathKeepListener).
        // Validate inv slots strictly, then independently sync BOTH inv and event.getDrops() so even
        // VANISHING_CURSE items (already omitted from drops by NMS) never desync drops vs inv!
        PlayerInventory inv = player.getInventory();
        ItemStack invBase = inv.getItem(run.baseSlot);
        ItemStack invMat = inv.getItem(run.materialSlot);
        if (!ForgeEligibility.isBaseEligible(invBase)
                || !ForgeEligibility.isMaterialEligible(invMat)
                || !run.baseFingerprint.equals(itemFingerprint(invBase))
                || !run.materialFingerprint.equals(itemFingerprint(invMat))) {
            finalizeRun(player, pid, run, true);
            return;
        }
        List<ItemStack> drops = event.getDrops();
        int baseIdx = -1;
        for (int i = 0; i < drops.size(); i++) {
            ItemStack cand = drops.get(i);
            if (cand != null && cand.equals(invBase)) {
                baseIdx = i;
                break;
            }
        }
        int matIdx = -1;
        for (int i = 0; i < drops.size(); i++) {
            if (i == baseIdx) {
                continue;
            }
            ItemStack cand = drops.get(i);
            if (cand != null && cand.equals(invMat)) {
                matIdx = i;
                break;
            }
        }
        run.finalized = true;
        int resultingMaxLv = applyOutcomeToBase(invBase, run);
        inv.setItem(run.baseSlot, invBase);
        if (baseIdx >= 0) {
            drops.set(baseIdx, invBase.clone());
        }
        if (invMat.getAmount() > 1) {
            invMat.setAmount(invMat.getAmount() - 1);
            inv.setItem(run.materialSlot, invMat);
            if (matIdx >= 0) {
                drops.set(matIdx, invMat.clone());
            }
        } else {
            inv.setItem(run.materialSlot, null);
            if (matIdx >= 0) {
                drops.remove(matIdx);
            }
        }
        ForgeSmithingBridge.recordAttempt(
                plugin.getLogger(),
                pid,
                run.outcome.name(),
                run.maxTargetLevel,
                run.selectedEnchants.size(),
                run.chargedMinor,
                run.curseInflicted,
                resultingMaxLv);
        sendOutcomeChat(player, run);
        st.activeRun = null;
        st.phase = "PREP";
        st.baseSlot = -1;
        st.materialSlot = -1;
        st.selectedEnchants.clear();
    }

    /**
     * Immediately commits any in-flight forge run before cross-world teleport or moving beyond anvil
     * reach (prevents world-inventory-swap reroll exploits).
     */
    public void onPlayerMoveAwayOrWorldChange(Player player, Location destination) {
        if (player == null) {
            return;
        }
        UUID pid = player.getUniqueId();
        SessionState st = sessions.get(pid);
        if (st == null || st.anvilKey == null) {
            return;
        }
        boolean worldChanged =
                destination == null
                        || destination.getWorld() == null
                        || !destination.getWorld().getName().equals(st.anvilKey.worldName());
        boolean outOfReach = worldChanged;
        if (!outOfReach) {
            Location anvilCenter =
                    new Location(
                            destination.getWorld(),
                            st.anvilKey.x() + 0.5,
                            st.anvilKey.y() + 0.5,
                            st.anvilKey.z() + 0.5);
            outOfReach = destination.distanceSquared(anvilCenter) > MAX_ANVIL_REACH * MAX_ANVIL_REACH;
        }
        if (!outOfReach) {
            return;
        }
        PendingForgeRun run = st.activeRun;
        if (run != null && !run.finalized) {
            worldStage.cancelForPlayer(pid);
            finalizeRun(player, pid, run, worldChanged);
            if (worldChanged) {
                sessions.remove(pid, st);
            }
        } else if (worldChanged && !st.chargingInFlight) {
            sessions.remove(pid, st);
        }
    }

    /** Immediately commits any in-flight forge run when a player quits so results cannot be dodged. */
    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        UUID pid = player.getUniqueId();
        SessionState st = sessions.remove(pid);
        worldStage.cancelForPlayer(pid);
        if (st != null && st.activeRun != null && !st.activeRun.finalized) {
            finalizeRun(player, pid, st.activeRun, true);
        }
    }

    public void shutdown() {
        List<Map.Entry<UUID, SessionState>> snapshot = new ArrayList<>(sessions.entrySet());
        sessions.clear();
        try {
            for (Map.Entry<UUID, SessionState> entry : snapshot) {
                SessionState st = entry.getValue();
                if (st != null && st.activeRun != null && !st.activeRun.finalized) {
                    try {
                        finalizeRun(Bukkit.getPlayer(entry.getKey()), entry.getKey(), st.activeRun, true);
                    } catch (RuntimeException ex) {
                        plugin.getLogger().log(Level.WARNING, "Forge shutdown finalize failed for " + entry.getKey(), ex);
                    }
                }
            }
            for (Player online : Bukkit.getOnlinePlayers()) {
                try {
                    if (online.getOpenInventory().getTopInventory().getHolder() instanceof ForgeClassicGui.Holder) {
                        online.closeInventory();
                    }
                } catch (RuntimeException ignored) {
                }
            }
        } finally {
            economy.shutdown();
            worldStage.stop();
        }
    }

    /**
     * Sets an enchantment level on {@code meta} while keeping {@code fugu:enchant_true_*} PDC and
     * legacy single-pair PDC completely consistent (including downward drops across the 255 boundary).
     */
    static void setEnchantTrueAware(ItemMeta meta, Enchantment ench, int newLevel) {
        int safe = Math.max(1, Math.min(ForgeMath.MAX_ENCHANT_LEVEL, newLevel));
        meta.addEnchant(ench, Math.min(EnchantTrueLevels.VANILLA_STORE_CAP, safe), true);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String norm = normalizeKey(ench);
        if (safe > EnchantTrueLevels.VANILLA_STORE_CAP) {
            // Preserve any legacy pre-B-109c single-pair >255 enchant before overwriting TRUE_KEY/TRUE_LEVEL
            if (pdc.has(EnchantTrueLevels.TRUE_KEY, PersistentDataType.STRING)
                    && pdc.has(EnchantTrueLevels.TRUE_LEVEL, PersistentDataType.INTEGER)) {
                String prevLegacyKey = pdc.get(EnchantTrueLevels.TRUE_KEY, PersistentDataType.STRING);
                Integer prevLegacyLv = pdc.get(EnchantTrueLevels.TRUE_LEVEL, PersistentDataType.INTEGER);
                String prevNorm = EnchantBridgeContract.normalizeEnchantKey(prevLegacyKey);
                if (prevNorm != null
                        && !prevNorm.equals(norm)
                        && prevLegacyLv != null
                        && prevLegacyLv > EnchantTrueLevels.VANILLA_STORE_CAP) {
                    NamespacedKey prevPerKey = NamespacedKey.fromString("fugu:enchant_true_" + prevNorm);
                    if (prevPerKey != null) {
                        int existing =
                                pdc.has(prevPerKey, PersistentDataType.INTEGER)
                                        ? Objects.requireNonNullElse(
                                                pdc.get(prevPerKey, PersistentDataType.INTEGER), 0)
                                        : 0;
                        pdc.set(
                                prevPerKey,
                                PersistentDataType.INTEGER,
                                Math.max(existing, prevLegacyLv));
                    }
                }
            }
            EnchantTrueLevels.write(meta, ench, safe);
        } else if (norm != null) {
            NamespacedKey perKey = NamespacedKey.fromString("fugu:enchant_true_" + norm);
            if (perKey != null) {
                pdc.remove(perKey);
            }
            String legacyKey =
                    pdc.has(EnchantTrueLevels.TRUE_KEY, PersistentDataType.STRING)
                            ? pdc.get(EnchantTrueLevels.TRUE_KEY, PersistentDataType.STRING)
                            : null;
            if (legacyKey != null && norm.equals(EnchantBridgeContract.normalizeEnchantKey(legacyKey))) {
                pdc.remove(EnchantTrueLevels.TRUE_KEY);
                pdc.remove(EnchantTrueLevels.TRUE_LEVEL);
                // Promote any other >255 per-enchant PDC key into legacy pair if present
                for (NamespacedKey k : pdc.getKeys()) {
                    if ("fugu".equals(k.getNamespace()) && k.getKey().startsWith("enchant_true_")) {
                        String kName = k.getKey();
                        if (!"enchant_true_level".equals(kName)
                                && !"enchant_true_key".equals(kName)
                                && pdc.has(k, PersistentDataType.INTEGER)) {
                            Integer lv = pdc.get(k, PersistentDataType.INTEGER);
                            if (lv != null && lv > EnchantTrueLevels.VANILLA_STORE_CAP) {
                                String otherNorm = kName.substring("enchant_true_".length());
                                pdc.set(EnchantTrueLevels.TRUE_LEVEL, PersistentDataType.INTEGER, lv);
                                pdc.set(
                                        EnchantTrueLevels.TRUE_KEY,
                                        PersistentDataType.STRING,
                                        "minecraft:" + otherNorm);
                                break;
                            }
                        }
                    }
                }
            }
        }
    }

    public SnapshotPayload buildSnapshot(Player player, SessionState st) {
        UUID pid = player.getUniqueId();
        ForgeSmithingBridge.SkillSnapshot skill = querySmithing(pid);
        int smithLv = skill.level();
        double skillSuccess = skill.successBonusPct();
        double skillGreat = skill.greatSuccessBonusPct();
        double skillCritRed = skill.critFailReductionPct();
        double skillCurseRes = skill.curseResistFactor();

        List<SlotPayload> invList = new ArrayList<>();
        PlayerInventory inv = player.getInventory();
        for (int slot = 0; slot < 36; slot++) {
            ItemStack item = inv.getItem(slot);
            if (item == null || item.getType().isAir()) {
                continue;
            }
            boolean baseElig = ForgeEligibility.isBaseEligible(item);
            boolean matElig = ForgeEligibility.isMaterialEligible(item);
            if (!baseElig && !matElig) {
                continue;
            }
            Map<Enchantment, Integer> enchMap = EnchantStatLore.enchantsOf(item);
            int durPct = durabilityPercent(item);
            invList.add(
                    new SlotPayload(
                            slot,
                            item.getType().getKey().toString(),
                            ForgeEligibility.displayNameJa(item),
                            item.getAmount(),
                            baseElig,
                            matElig,
                            ForgeEligibility.hasAnyCurse(item),
                            EnchantTrueLevels.hasGachaPrize(item),
                            durPct,
                            enchMap.size(),
                            summarizeEnchants(enchMap)));
        }

        ItemStack baseStack = st.baseSlot >= 0 ? inv.getItem(st.baseSlot) : null;
        ItemStack matStack = st.materialSlot >= 0 ? inv.getItem(st.materialSlot) : null;
        Map<String, Integer> baseMap = toNormalizedMap(baseStack);

        List<EnchantRowPayload> baseRows = new ArrayList<>();
        if (baseStack != null) {
            for (Map.Entry<Enchantment, Integer> e : EnchantStatLore.enchantsOf(baseStack).entrySet()) {
                String norm = normalizeKey(e.getKey());
                if (norm != null) {
                    baseRows.add(
                            new EnchantRowPayload(
                                    norm,
                                    ForgeEligibility.enchantNameJa(norm),
                                    e.getValue(),
                                    ForgeMath.isCurseKey(norm)));
                }
            }
        }

        List<MaterialChoicePayload> matChoices = new ArrayList<>();
        long totalCostMinor = 0L;
        int selectedCount = 0;
        int maxTargetLv = 0;
        if (matStack != null) {
            for (Map.Entry<Enchantment, Integer> e : EnchantStatLore.enchantsOf(matStack).entrySet()) {
                String norm = normalizeKey(e.getKey());
                if (norm == null || ForgeMath.isCurseKey(norm)) {
                    continue;
                }
                int mLv = Math.min(ForgeMath.MAX_ENCHANT_LEVEL, Math.max(1, e.getValue()));
                int bLv = baseMap.getOrDefault(norm, 0);
                int pNorm = ForgeMath.computeMergeLevel(bLv, mLv, false);
                int pGreat = ForgeMath.computeMergeLevel(bLv, mLv, true);
                long singleCost = ForgeMath.singleEnchantCostMinor(pNorm, st.currencyScale);
                String conflict = conflictWithBase(norm, baseStack);
                if (conflict == null && !st.selectedEnchants.contains(norm)) {
                    for (String sel : st.selectedEnchants) {
                        if (ForgeMath.isExclusiveConflict(norm, sel)) {
                            conflict = "幸運/シルク排他";
                            break;
                        }
                    }
                }
                boolean selectable = conflict == null;
                boolean selected = selectable && st.selectedEnchants.contains(norm);
                if (selected) {
                    selectedCount++;
                    totalCostMinor += singleCost;
                    maxTargetLv = Math.max(maxTargetLv, pNorm);
                }
                matChoices.add(
                        new MaterialChoicePayload(
                                norm,
                                ForgeEligibility.enchantNameJa(norm),
                                mLv,
                                bLv,
                                pNorm,
                                pGreat,
                                singleCost,
                                selected,
                                selectable,
                                conflict == null ? "" : conflict));
            }
        }

        boolean matCurse = !collectNewCurses(baseStack, matStack).isEmpty();
        int reqXp = selectedCount > 0 ? ForgeMath.requiredXpLevels(maxTargetLv) : 0;
        double baseRate = selectedCount > 0 ? ForgeMath.baseSuccessRatePct(maxTargetLv) : 0.0;
        double multiPen = selectedCount > 0 ? ForgeMath.multiEnchantPenaltyPct(selectedCount) : 0.0;
        double finalRate =
                selectedCount > 0
                        ? ForgeMath.finalSuccessRatePct(maxTargetLv, selectedCount, skillSuccess)
                        : 0.0;
        double greatPct = ForgeMath.greatSuccessWithinSuccessPct(skillGreat);
        double critPct = ForgeMath.critFailWithinFailPct(skillCritRed);
        boolean hasCoins = st.balanceAvailable && st.cachedBalanceMinor >= totalCostMinor;
        boolean hasXp = player.getLevel() >= reqXp;

        String blockReason = "";
        if (baseStack == null) {
            blockReason = "ベース装備を選んでください";
        } else if (matStack == null) {
            blockReason = "素材アイテムを選んでください";
        } else if (selectedCount <= 0) {
            blockReason = "移すエンチャントを1つ以上選択";
        } else if (!st.balanceAvailable) {
            blockReason = "残高取得中...";
        } else if (!hasCoins) {
            blockReason = "コイン不足 (必要 " + ForgeMath.formatCoinsJa(totalCostMinor, st.currencyScale) + ")";
        } else if (!hasXp) {
            blockReason = "経験値不足 (必要 Lv." + reqXp + ")";
        } else if (isForgeBusy(pid)) {
            blockReason = "鍛造実行中...";
        }
        boolean canStart = blockReason.isEmpty();

        PreviewPayload preview =
                new PreviewPayload(
                        canStart,
                        blockReason,
                        selectedCount,
                        maxTargetLv,
                        baseRate,
                        multiPen,
                        skillSuccess,
                        finalRate,
                        greatPct,
                        critPct,
                        matCurse,
                        matCurse ? ForgeMath.curseRiskPct(ForgeMath.Outcome.SUCCESS, skillCurseRes) : 0.0,
                        matCurse ? ForgeMath.curseRiskPct(ForgeMath.Outcome.FAIL, skillCurseRes) : 0.0,
                        matCurse ? ForgeMath.curseRiskPct(ForgeMath.Outcome.CRIT_FAIL, skillCurseRes) : 0.0,
                        totalCostMinor,
                        reqXp,
                        hasCoins,
                        hasXp);

        String termsFp =
                buildTermsFingerprint(st, baseStack, matStack, totalCostMinor, reqXp);

        return new SnapshotPayload(
                st.phase,
                st.anvilKey.worldName(),
                st.anvilKey.x(),
                st.anvilKey.y(),
                st.anvilKey.z(),
                st.cachedBalanceMinor,
                st.currencyScale,
                player.getLevel(),
                smithLv,
                skillSuccess,
                skillGreat,
                skillCritRed,
                skillCurseRes * 100.0,
                st.baseSlot,
                st.materialSlot,
                invList,
                baseRows,
                matChoices,
                preview,
                st.lastSequence,
                termsFp,
                st.notice,
                st.noticeError);
    }

    private void pushView(Player player, SessionState st) {
        if (player == null || !player.isOnline()) {
            return;
        }
        SnapshotPayload snap = buildSnapshot(player, st);
        if (st.classicMode) {
            if (!st.classicUiOpen) {
                return;
            }
            BiConsumer<Player, SnapshotPayload> updater = this.classicGuiUpdater;
            if (updater != null) {
                updater.accept(player, snap);
            }
        } else {
            BiConsumer<Player, SnapshotPayload> pusher = this.snapshotPusher;
            if (pusher != null) {
                pusher.accept(player, snap);
            }
        }
    }

    private void refreshBalanceAsync(Player player, SessionState st) {
        economy.queryBalanceAsync(
                player.getUniqueId(),
                bal -> {
                    st.cachedBalanceMinor = bal.balanceMinor();
                    st.currencyScale = bal.scale();
                    st.balanceAvailable = bal.available();
                    if (player.isOnline() && sessions.get(player.getUniqueId()) == st) {
                        pushView(player, st);
                    }
                });
    }

    private void revalidateSelection(Player player, SessionState st) {
        if (st.baseSlot >= 0) {
            if (!ForgeEligibility.isBaseEligible(player.getInventory().getItem(st.baseSlot))) {
                st.baseSlot = -1;
            }
        }
        if (st.materialSlot >= 0) {
            if (st.materialSlot == st.baseSlot
                    || !ForgeEligibility.isMaterialEligible(player.getInventory().getItem(st.materialSlot))) {
                st.materialSlot = -1;
                st.selectedEnchants.clear();
            }
        }
        reconcileSelectedEnchants(player, st);
    }

    private void reconcileSelectedEnchants(Player player, SessionState st) {
        ItemStack mat = st.materialSlot >= 0 ? player.getInventory().getItem(st.materialSlot) : null;
        ItemStack base = st.baseSlot >= 0 ? player.getInventory().getItem(st.baseSlot) : null;
        if (mat == null) {
            st.selectedEnchants.clear();
            return;
        }
        Map<String, Integer> matMap = toNormalizedMap(mat);
        st.selectedEnchants.removeIf(
                k -> !matMap.containsKey(k) || ForgeMath.isCurseKey(k) || conflictWithBase(k, base) != null);
    }

    private Block resolveValidAnvil(Player player, ForgeWorldStage.BlockPosKey key) {
        if (player == null || player.isDead() || key == null) {
            return null;
        }
        World w = Bukkit.getWorld(key.worldName());
        if (w == null || !w.equals(player.getWorld()) || isForbiddenWorld(w)) {
            return null;
        }
        Location anvilCenter = new Location(w, key.x() + 0.5, key.y() + 0.5, key.z() + 0.5);
        if (player.getLocation().distanceSquared(anvilCenter) > MAX_ANVIL_REACH * MAX_ANVIL_REACH) {
            return null;
        }
        Block b = w.getBlockAt(key.x(), key.y(), key.z());
        return ForgeEligibility.isAnvilBlock(b.getType()) ? b : null;
    }

    private static String buildTermsFingerprint(
            SessionState st, ItemStack base, ItemStack mat, long costMinor, int reqXp) {
        List<String> sorted = new ArrayList<>(st.selectedEnchants);
        Collections.sort(sorted);
        String raw =
                st.baseSlot
                        + "|"
                        + st.materialSlot
                        + "|"
                        + itemFingerprint(base)
                        + "|"
                        + itemFingerprint(mat)
                        + "|"
                        + String.join(",", sorted)
                        + "|"
                        + costMinor
                        + "|"
                        + reqXp;
        return sha256Hex(raw);
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String itemFingerprint(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return "AIR";
        }
        Map<String, Integer> emap = toNormalizedMap(stack);
        List<String> parts = new ArrayList<>(emap.size());
        for (Map.Entry<String, Integer> e : emap.entrySet()) {
            parts.add(e.getKey() + "=" + e.getValue());
        }
        Collections.sort(parts);
        int dmg = 0;
        if (stack.hasItemMeta() && stack.getItemMeta() instanceof Damageable d && d.hasDamage()) {
            dmg = d.getDamage();
        }
        return stack.getType().name()
                + "#"
                + stack.getAmount()
                + "#d"
                + dmg
                + "#g"
                + (EnchantTrueLevels.hasGachaPrize(stack) ? 1 : 0)
                + "#p"
                + (ForgeEligibility.isProtectedItem(stack) ? 1 : 0)
                + "#"
                + String.join(";", parts);
    }

    private static boolean isBreakableGear(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return stack.getType().getMaxDurability() > 1;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta.isUnbreakable() || !(meta instanceof Damageable dmg)) {
            return false;
        }
        int maxDur = dmg.hasMaxDamage() ? dmg.getMaxDamage() : stack.getType().getMaxDurability();
        return maxDur > 1;
    }

    private static String buildResultDetail(
            ForgeMath.Outcome outcome,
            Map<String, Integer> applied,
            boolean curseInflicted,
            String degJa,
            int degFrom,
            int degTo,
            int durLostPct) {
        StringBuilder sb = new StringBuilder();
        if (outcome.isWin()) {
            int shown = 0;
            for (Map.Entry<String, Integer> e : applied.entrySet()) {
                if (shown > 0) {
                    sb.append(" / ");
                }
                sb.append(ForgeEligibility.enchantNameJa(e.getKey())).append(" Lv.").append(e.getValue());
                shown++;
                if (shown >= 3 && applied.size() > 3) {
                    sb.append(" 他").append(applied.size() - 3).append("種");
                    break;
                }
            }
        } else if (outcome == ForgeMath.Outcome.CRIT_FAIL) {
            sb.append(durLostPct > 0 ? "耐久-" + durLostPct + "%" : "不壊");
            if (degJa != null && !degJa.isEmpty() && degFrom > degTo) {
                sb.append(" / ").append(degJa).append(" Lv.").append(degFrom).append("→").append(degTo);
            }
        } else {
            sb.append(durLostPct > 0 ? "素材消費・ベース耐久-" + durLostPct + "%（Lv維持）" : "素材消費（不壊・Lv維持）");
        }
        if (curseInflicted) {
            sb.append(" [⚠呪い混入!]");
        }
        return sb.toString();
    }

    private static String conflictWithBase(String normKey, ItemStack baseStack) {
        if (baseStack == null) {
            return null;
        }
        for (String existing : toNormalizedMap(baseStack).keySet()) {
            if (ForgeMath.isExclusiveConflict(normKey, existing)) {
                return "ベース装備と排他（幸運/シルク）";
            }
        }
        return null;
    }

    private static boolean hasEnchantKey(ItemStack stack, String normKey) {
        return toNormalizedMap(stack).containsKey(normKey);
    }

    private static Map<String, Integer> toNormalizedMap(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return Map.of();
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> e : EnchantStatLore.enchantsOf(stack).entrySet()) {
            String norm = normalizeKey(e.getKey());
            if (norm != null) {
                out.put(norm, e.getValue());
            }
        }
        return out;
    }

    private static List<Enchantment> collectNewCurses(ItemStack baseStack, ItemStack matStack) {
        if (matStack == null || matStack.getType().isAir()) {
            return List.of();
        }
        Set<String> baseKeys = toNormalizedMap(baseStack).keySet();
        List<Enchantment> curses = new ArrayList<>();
        for (Enchantment e : EnchantStatLore.enchantsOf(matStack).keySet()) {
            String norm = normalizeKey(e);
            if (norm != null && ForgeMath.isCurseKey(norm) && !baseKeys.contains(norm)) {
                curses.add(e);
            }
        }
        return curses;
    }

    private static String summarizeEnchants(Map<Enchantment, Integer> map) {
        if (map == null || map.isEmpty()) {
            return "エンチャントなし";
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (Map.Entry<Enchantment, Integer> e : map.entrySet()) {
            String norm = normalizeKey(e.getKey());
            if (norm == null) {
                continue;
            }
            if (count > 0) {
                sb.append(", ");
            }
            sb.append(ForgeEligibility.enchantNameJa(norm)).append(" ").append(e.getValue());
            count++;
            if (count >= 3 && map.size() > 3) {
                sb.append(" 他").append(map.size() - 3);
                break;
            }
        }
        return sb.toString();
    }

    private static int durabilityPercent(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return -1;
        }
        if (!stack.hasItemMeta()) {
            return stack.getType().getMaxDurability() > 0 ? 100 : -1;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta.isUnbreakable() || !(meta instanceof Damageable dmg)) {
            return -1;
        }
        int max = dmg.hasMaxDamage() ? dmg.getMaxDamage() : stack.getType().getMaxDurability();
        if (max <= 0) {
            return -1;
        }
        int cur = dmg.hasDamage() ? dmg.getDamage() : 0;
        int rem = Math.max(0, max - cur);
        return Math.max(0, Math.min(100, (int) Math.round((rem * 100.0) / max)));
    }

    private static String normalizeKey(Enchantment e) {
        if (e == null || e.getKey() == null) {
            return null;
        }
        return EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey());
    }

    private static Enchantment resolveEnchant(String normKey) {
        if (normKey == null || normKey.isBlank()) {
            return null;
        }
        NamespacedKey nk = NamespacedKey.minecraft(normKey.toLowerCase(Locale.ROOT));
        return Registry.ENCHANTMENT.get(nk);
    }
}
