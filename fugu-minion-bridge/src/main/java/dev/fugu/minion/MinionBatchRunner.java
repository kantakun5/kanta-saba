package dev.fugu.minion;

import com.artillexstudios.axminions.api.AxMinionsAPI;
import com.artillexstudios.axminions.api.minions.Minion;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Sells linked-chest contents through the Fugu ledger.
 *
 * <p>Order, so a crash cannot both keep the items and pay: remove on the main thread, flush a
 * pending file, then {@code postSourceRewardAsync} with that operation id. If the file cannot be
 * written, the items go back and nothing is posted. After the file exists, a failed post or a
 * crash is retried with the same id and the items stay removed.
 */
final class MinionBatchRunner {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    private final JavaPlugin plugin;
    private final Logger logger;
    private final OwnerBook book;
    private final java.nio.file.Path bookFile;
    private final SellJournal journal;
    private final int intervalMinutes;
    private final long capCoins;
    private final String fallbackCurrencyId;
    private final Set<String> paying = ConcurrentHashMap.newKeySet();

    MinionBatchRunner(
            JavaPlugin plugin,
            OwnerBook book,
            java.nio.file.Path bookFile,
            SellJournal journal,
            int intervalMinutes,
            long capCoins,
            String fallbackCurrencyId) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.book = book;
        this.bookFile = bookFile;
        this.journal = journal;
        this.intervalMinutes = intervalMinutes;
        this.capCoins = capCoins;
        this.fallbackCurrencyId = fallbackCurrencyId;
    }

    void recover() {
        retryPending();
    }

    void runScheduled() {
        retryPending();
        sellNew();
    }

    String runNow() {
        int retried = retryPending();
        String fresh = sellNew();
        if (retried > 0) {
            return MinionTexts.started();
        }
        return fresh;
    }

    private int retryPending() {
        Ledger ledger = ledger();
        if (ledger == null) {
            return 0;
        }
        int started = 0;
        for (SellJournal.Pending pending : journal.load()) {
            if (!paying.add(pending.operationId())) {
                continue;
            }
            post(pending, ledger, null);
            started++;
        }
        return started;
    }

    private String sellNew() {
        Ledger ledger = ledger();
        if (ledger == null) {
            return MinionTexts.noEconomy();
        }
        MinionPriceMath.ShopRates rates = ShopRatesReader.rates(plugin);
        if (rates == null) {
            return MinionTexts.invalidScale();
        }
        String day = MinionDay.dayKey(Instant.now());
        Set<UUID> pendingOwners = new HashSet<>();
        Map<UUID, Long> reserved = new HashMap<>();
        for (SellJournal.Pending pending : journal.load()) {
            pendingOwners.add(pending.owner());
            if (day.equals(pending.dayKey())) {
                long already = reserved.getOrDefault(pending.owner(), 0L);
                try {
                    reserved.put(pending.owner(), Math.addExact(already, pending.amountMinor()));
                } catch (ArithmeticException ex) {
                    reserved.put(pending.owner(), Long.MAX_VALUE);
                }
            }
        }
        Map<UUID, List<Slot>> scanned;
        try {
            scanned = scan(rates);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "minion scan failed", ex);
            return MinionTexts.nothing();
        }
        boolean sawCap = false;
        int started = 0;
        for (Map.Entry<UUID, List<Slot>> entry : scanned.entrySet()) {
            UUID owner = entry.getKey();
            if (pendingOwners.contains(owner)) {
                continue;
            }
            List<Slot> slots = entry.getValue();
            if (slots.isEmpty()) {
                continue;
            }
            long room;
            try {
                room =
                        MinionPriceMath.roomMinor(
                                capCoins, rates.scale(), book.spent(owner, day), reserved.getOrDefault(owner, 0L));
            } catch (ArithmeticException ex) {
                sawCap = true;
                continue;
            }
            if (room < 1L) {
                sawCap = true;
                continue;
            }
            ArrayList<MinionSellPlanner.Pile> piles = new ArrayList<>();
            HashMap<String, Slot> byId = new HashMap<>();
            for (Slot slot : slots) {
                piles.add(new MinionSellPlanner.Pile(slot.id, slot.materialKey, slot.unitMinor, slot.amount));
                byId.put(slot.id, slot);
            }
            MinionSellPlanner.Plan plan = MinionSellPlanner.plan(piles, room);
            if (plan.empty()) {
                sawCap = true;
                continue;
            }
            if (removeAndPay(owner, day, plan, byId, ledger)) {
                started++;
            }
        }
        if (started > 0) {
            return MinionTexts.started();
        }
        if (sawCap) {
            return MinionTexts.capped();
        }
        return MinionTexts.nothing();
    }

    private boolean removeAndPay(
            UUID owner,
            String day,
            MinionSellPlanner.Plan plan,
            Map<String, Slot> byId,
            Ledger ledger) {
        long sum = 0L;
        try {
            for (MinionSellPlanner.Take take : plan.takes()) {
                sum = Math.addExact(sum, take.minor());
            }
        } catch (ArithmeticException ex) {
            return false;
        }
        if (sum != plan.totalMinor() || sum < 1L) {
            return false;
        }
        ArrayList<Taken> taken = new ArrayList<>();
        boolean removed = true;
        try {
            for (MinionSellPlanner.Take take : plan.takes()) {
                Slot slot = byId.get(take.id());
                if (slot == null || !takeFrom(slot, take, taken)) {
                    removed = false;
                    break;
                }
            }
        } catch (RuntimeException ex) {
            removed = false;
            logger.log(Level.WARNING, "minion sell remove failed owner=" + owner, ex);
        }
        if (!removed) {
            try {
                undo(taken);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "minion sell restore failed owner=" + owner, ex);
            }
            return false;
        }
        String opId = "minion-sell-" + UUID.randomUUID();
        HashMap<String, Long> bonusBySlotId = new HashMap<>();
        for (Map.Entry<String, Slot> entry : byId.entrySet()) {
            bonusBySlotId.put(entry.getKey(), entry.getValue().enchantBonusMinor);
        }
        List<SellJournal.Sale> sales = filterOracleEligibleSales(plan, bonusBySlotId);
        SellJournal.Pending pending =
                new SellJournal.Pending(opId, owner, day, plan.totalMinor(), ledger.currencyId(), sales);
        if (!journal.write(pending)) {
            undo(taken);
            return false;
        }
        if (!paying.add(opId)) {
            return true;
        }
        post(pending, ledger, plan);
        return true;
    }

    private boolean takeFrom(Slot slot, MinionSellPlanner.Take take, List<Taken> taken) {
        ItemStack stack = slot.inventory.getItem(slot.index);
        if (stack == null || stack.getType().isAir() || stack.getAmount() < take.count()) {
            return false;
        }
        if (!stack.getType().getKey().toString().equals(take.materialKey())) {
            return false;
        }
        ItemStack removed = stack.clone();
        removed.setAmount(take.count());
        int left = stack.getAmount() - take.count();
        if (left <= 0) {
            slot.inventory.setItem(slot.index, null);
        } else {
            stack.setAmount(left);
            slot.inventory.setItem(slot.index, stack);
        }
        taken.add(new Taken(slot.inventory, slot.index, slot.dropAt, removed));
        return true;
    }

    private void undo(List<Taken> taken) {
        for (int i = taken.size() - 1; i >= 0; i--) {
            Taken item = taken.get(i);
            ItemStack now = item.inventory.getItem(item.index);
            if (now == null || now.getType().isAir()) {
                item.inventory.setItem(item.index, item.stack);
                continue;
            }
            Map<Integer, ItemStack> leftover = item.inventory.addItem(item.stack);
            for (ItemStack drop : leftover.values()) {
                Location at = item.dropAt;
                if (at.getWorld() != null) {
                    at.getWorld().dropItemNaturally(at, drop);
                } else {
                    logger.warning("minion sell could not return " + drop.getType());
                }
            }
        }
    }

    private void post(SellJournal.Pending pending, Ledger ledger, MinionSellPlanner.Plan plan) {
        CurrencyId currencyId;
        try {
            currencyId = new CurrencyId(pending.currencyId());
        } catch (RuntimeException ex) {
            paying.remove(pending.operationId());
            logger.warning("minion sell bad currency op=" + pending.operationId());
            return;
        }
        try {
            ledger.currency
                .postSourceRewardAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(pending.operationId()),
                                new PlayerId(pending.owner().toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, pending.amountMinor()),
                                ledger.context,
                                "minion_sell"))
                .whenComplete(
                        (result, error) -> {
                            try {
                                if (!plugin.isEnabled()) {
                                    paying.remove(pending.operationId());
                                    logger.warning(
                                            "minion sell callback while disabled op=" + pending.operationId());
                                    return;
                                }
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> finish(pending, result, error, plan, ledger.scale));
                            } catch (RuntimeException ex) {
                                paying.remove(pending.operationId());
                                logger.log(
                                        Level.WARNING, "minion sell callback failed op=" + pending.operationId(), ex);
                            }
                        });
        } catch (RuntimeException ex) {
            paying.remove(pending.operationId());
            logger.log(Level.WARNING, "minion sell post failed op=" + pending.operationId(), ex);
        }
    }

    private void finish(
            SellJournal.Pending pending,
            CurrencyService.PostingResult result,
            Throwable error,
            MinionSellPlanner.Plan plan,
            int scale) {
        try {
            if (error != null || result == null || result.errorCode() != FuguErrorCode.OK) {
                logger.warning(
                        "minion_sell failed owner="
                                + pending.owner()
                                + " op="
                                + pending.operationId()
                                + " code="
                                + (result == null ? "error" : result.errorCode()));
                return;
            }
            if (!book.counted(pending.owner(), pending.dayKey(), pending.operationId())) {
                for (SellJournal.Sale sale : pending.sales()) {
                    MinionTradeLog.record(plugin, sale.targetId(), sale.quantity(), sale.amountMinor());
                }
            }
            boolean fresh =
                    book.addSpent(
                            pending.owner(), pending.dayKey(), pending.operationId(), pending.amountMinor());
            if (!book.save(bookFile)) {
                logger.warning("minion sell spent not saved op=" + pending.operationId());
                return;
            }
            journal.delete(pending.operationId());
            logger.info(
                    "minion_sell owner="
                            + pending.owner()
                            + " minor="
                            + pending.amountMinor()
                            + " op="
                            + pending.operationId()
                            + " replay="
                            + result.replay());
            if (!fresh) {
                return;
            }
            var player = Bukkit.getPlayer(pending.owner());
            if (player == null || !player.isOnline()) {
                return;
            }
            String coins = MinionPriceMath.formatMinor(pending.amountMinor(), scale);
            if (plan != null && !plan.empty()) {
                player.sendMessage(
                        MinionTexts.summary(
                                intervalMinutes,
                                itemName(plan.primaryMaterial()),
                                plan.moreThanOneKind(),
                                coins));
            } else {
                player.sendMessage(MinionTexts.arrived(coins));
            }
        } finally {
            paying.remove(pending.operationId());
        }
    }

    private Map<UUID, List<Slot>> scan(MinionPriceMath.ShopRates rates) {
        AxMinionsAPI api = AxMinionsAPI.getINSTANCE();
        if (api == null || api.getMinions() == null) {
            return Map.of();
        }
        HashMap<UUID, List<Slot>> byOwner = new HashMap<>();
        HashSet<String> seenChests = new HashSet<>();
        ArrayList<Minion> minions = new ArrayList<>();
        for (Minion minion : api.getMinions()) {
            if (minion != null) {
                minions.add(minion);
            }
        }
        for (Minion minion : minions) {
            try {
                scanOne(minion, rates, byOwner, seenChests);
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "minion scan skipped", ex);
            }
        }
        return byOwner;
    }

    private void scanOne(
            Minion minion,
            MinionPriceMath.ShopRates rates,
            Map<UUID, List<Slot>> byOwner,
            Set<String> seenChests) {
        if (minion.getType() == null || "seller".equalsIgnoreCase(minion.getType().getName())) {
            return;
        }
        UUID owner = minion.getOwnerUUID();
        if (owner == null || !book.enabled(owner)) {
            return;
        }
        Location chest = minion.getLinkedChest();
        Inventory inventory = minion.getLinkedInventory();
        if (chest == null || chest.getWorld() == null || inventory == null) {
            return;
        }
        String chestKey = chestKey(inventory, chest);
        if (!seenChests.add(chestKey)) {
            return;
        }
        List<Slot> slots = byOwner.computeIfAbsent(owner, id -> new ArrayList<>());
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack == null || MinionStackRules.skip(stack)) {
                continue;
            }
            String materialKey = stack.getType().getKey().toString();
            boolean zeroEnchantBonus =
                    MinionStackRules.isGachaPrizeItem(stack) || MinionStackRules.isTraderBought(stack);
            int[] enchantLevels =
                    zeroEnchantBonus ? new int[0] : MinionStackRules.enchantLevelList(stack);
            long enchantBonusMinor =
                    zeroEnchantBonus
                            ? 0L
                            : MinionPriceMath.enchantBonusMinor(
                                    enchantLevels,
                                    rates.enchantBase(),
                                    rates.enchantCapMajor(),
                                    rates.scale());
            long unit =
                    MinionPriceMath.unitSellMinor(
                            rates, oracleMajor(materialKey), enchantLevels, zeroEnchantBonus);
            if (unit < 1L) {
                continue;
            }
            slots.add(
                    new Slot(
                            chestKey + "|" + i,
                            inventory,
                            i,
                            chest,
                            materialKey,
                            unit,
                            enchantBonusMinor,
                            stack.getAmount()));
        }
    }

    private Double oracleMajor(String materialKey) {
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle == null) {
            return null;
        }
        return oracle.getQuote(materialKey).map(PriceOracleService.Quote::price).orElse(null);
    }

    private Ledger ledger() {
        CurrencyService currency = Bukkit.getServicesManager().load(CurrencyService.class);
        ControlPlaneService plane = Bukkit.getServicesManager().load(ControlPlaneService.class);
        if (currency == null || plane == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = plane.status();
        if (status.localState() != CoreLocalState.ACTIVE || status.adoptedContext().isEmpty()) {
            return null;
        }
        MinionPriceMath.ShopRates rates = ShopRatesReader.rates(plugin);
        int scale = rates == null ? 2 : rates.scale();
        String currencyId = ShopRatesReader.currencyId(plugin, fallbackCurrencyId);
        return new Ledger(currency, status.adoptedContext().get(), scale, currencyId);
    }

    private Component itemName(String materialKey) {
        Material material = Material.matchMaterial(materialKey);
        if (material == null) {
            return Component.text(materialKey);
        }
        return Component.translatable(material.translationKey());
    }

    static String chestKey(Inventory inventory, Location chest) {
        if (inventory != null) {
            try {
                DoubleChestInventory dci = doubleChestInventory(inventory);
                if (dci != null) {
                    Location left = sideLocation(dci.getLeftSide());
                    Location right = sideLocation(dci.getRightSide());
                    if (left != null && right != null) {
                        String a = blockKey(left);
                        String b = blockKey(right);
                        return a.compareTo(b) <= 0 ? a + "&" + b : b + "&" + a;
                    }
                    if (left != null) {
                        return blockKey(left);
                    }
                    if (right != null) {
                        return blockKey(right);
                    }
                }
            } catch (RuntimeException ignored) {
                // Fall back to the linked block coordinate if a half-unloaded double chest throws.
            }
        }
        return blockKey(chest);
    }

    private static DoubleChestInventory doubleChestInventory(Inventory inventory) {
        if (inventory instanceof DoubleChestInventory dci) {
            return dci;
        }
        InventoryHolder holder = inventory.getHolder(false);
        if (holder instanceof DoubleChest dc && dc.getInventory() instanceof DoubleChestInventory dci) {
            return dci;
        }
        return null;
    }

    private static Location sideLocation(Inventory side) {
        if (side == null) {
            return null;
        }
        try {
            Location direct = side.getLocation();
            if (direct != null && direct.getWorld() != null) {
                return direct;
            }
        } catch (RuntimeException ignored) {
            // Try holder below.
        }
        try {
            return holderLocation(side.getHolder(false));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Location holderLocation(InventoryHolder holder) {
        Location loc = null;
        if (holder instanceof BlockState state) {
            loc = state.getLocation();
        } else if (holder != null && holder.getInventory() != null) {
            loc = holder.getInventory().getLocation();
        }
        return loc != null && loc.getWorld() != null ? loc : null;
    }

    private static String blockKey(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return "unknown|0|0|0";
        }
        return loc.getWorld().getUID()
                + "|"
                + loc.getBlockX()
                + "|"
                + loc.getBlockY()
                + "|"
                + loc.getBlockZ();
    }

    static boolean shouldRecordTradeLog(long enchantBonusMinor) {
        return enchantBonusMinor <= 0L;
    }

    static List<SellJournal.Sale> filterOracleEligibleSales(
            MinionSellPlanner.Plan plan, Map<String, Long> enchantBonusBySlotId) {
        if (plan == null || plan.empty()) {
            return List.of();
        }
        ArrayList<SellJournal.Sale> sales = new ArrayList<>();
        for (MinionSellPlanner.Take take : plan.takes()) {
            long bonus =
                    enchantBonusBySlotId == null
                            ? 0L
                            : enchantBonusBySlotId.getOrDefault(take.id(), 0L);
            if (shouldRecordTradeLog(bonus)) {
                sales.add(new SellJournal.Sale(take.materialKey(), take.count(), take.minor()));
            }
        }
        return sales;
    }

    private record Slot(
            String id,
            Inventory inventory,
            int index,
            Location dropAt,
            String materialKey,
            long unitMinor,
            long enchantBonusMinor,
            int amount) {}

    private record Taken(Inventory inventory, int index, Location dropAt, ItemStack stack) {}

    private record Ledger(CurrencyService currency, ControlContext context, int scale, String currencyId) {}
}
