package dev.fugu.villager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.inventory.PlayerInventory;

/**
 * D-049 item↔item: bump give qty toward Oracle parity, residual entirely in coin. No surplus
 * coin refund when give ≥ receive.
 */
public final class VillagerBarter {
    public record Quote(
            long coinMinor,
            long oracleVersion,
            String source,
            String targetId,
            List<ItemStack> give,
            long vGiveMinor,
            long vReceiveMinor,
            int uses,
            int maxUses,
            boolean soldOut,
            int specialPrice,
            int reputationScore,
            int qtyBumped) {}

    /** Lightweight slot representation for plain-item requirement unit tests. */
    static final class PlainSlot {
        final Material material;
        int amount;
        final boolean plain;

        PlainSlot(Material material, int amount, boolean plain) {
            this.material = material;
            this.amount = amount;
            this.plain = plain;
        }
    }

    private final VillagerPricing pricing;

    public VillagerBarter(VillagerPricing pricing) {
        this.pricing = pricing;
    }

    /** Checks air materials without triggering Paper's RegistryAccess in unit tests. */
    private static boolean isAir(Material m) {
        return m == null || m == Material.AIR || m == Material.CAVE_AIR || m == Material.VOID_AIR;
    }

    public static boolean isBarter(MerchantRecipe recipe) {
        if (recipe == null) {
            return false;
        }
        if (VillagerPricing.emeraldCount(recipe) > 0) {
            return false;
        }
        ItemStack result = recipe.getResult();
        if (result == null || isAir(result.getType())) {
            return false;
        }
        return !nonAirIngredients(recipe).isEmpty();
    }

    public static List<ItemStack> nonAirIngredients(MerchantRecipe recipe) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack ing : recipe.getIngredients()) {
            if (ing != null && !isAir(ing.getType()) && ing.getAmount() > 0) {
                out.add(ing.clone());
            }
        }
        return out;
    }

    public Quote priceOf(AbstractVillager villager, Player player, MerchantRecipe recipe) {
        VillagerVanillaAdjust.Snapshot snap =
                VillagerVanillaAdjust.snapshot(villager, player, recipe);
        ItemStack result = recipe.getResult().clone();
        String targetId = VillagerPricing.targetId(result);
        VillagerPricing.ValueRecv vRecv = pricing.valueOf(result);
        long enchantBonus = pricing.enchantBonusMinor(result, result.getAmount());
        long vReceiveMinor = VillagerPricing.safeAdd(vRecv.totalMinor(), enchantBonus);
        List<ItemStack> baseIngs = nonAirIngredients(recipe);
        if (baseIngs.isEmpty()) {
            return emptyFail(targetId, snap);
        }

        ItemStack primary = baseIngs.get(0).clone();
        ItemStack adjusted1 = adjustedIngredient1(villager, player, recipe);
        if (adjusted1 != null
                && adjusted1.getType() == primary.getType()
                && adjusted1.getAmount() > 0) {
            primary.setAmount(Math.max(1, adjusted1.getAmount()));
        }
        int baseAmt = Math.max(1, primary.getAmount());
        primary.setAmount(baseAmt);

        long vFixed = 0L;
        long maxVersion = vRecv.oracleVersion();
        String source = vRecv.source();
        List<ItemStack> fixedGives = new ArrayList<>();
        for (int i = 1; i < baseIngs.size(); i++) {
            ItemStack fixed = baseIngs.get(i).clone();
            VillagerPricing.ValueRecv v = pricing.valueOf(fixed);
            vFixed += v.totalMinor();
            maxVersion = Math.max(maxVersion, v.oracleVersion());
            if (!"oracle".equals(v.source())) {
                source = mixSource(source, v.source());
            }
            fixedGives.add(fixed);
        }

        VillagerPricing.ValueRecv vPrimaryUnit = pricing.valueOfUnit(primary.getType());
        maxVersion = Math.max(maxVersion, vPrimaryUnit.oracleVersion());
        source = mixSource(source, vPrimaryUnit.source());
        long unit = Math.max(1L, vPrimaryUnit.unitMinor());

        int maxAmt = Math.max(baseAmt, primary.getMaxStackSize());
        long needMinor = Math.max(0L, vReceiveMinor - vFixed);
        int needAmt = (int) Math.min(maxAmt, Math.max(baseAmt, (needMinor + unit - 1L) / unit));
        int bumped = Math.max(0, needAmt - baseAmt);
        primary.setAmount(needAmt);

        long vGive = vFixed + (long) needAmt * unit;
        long coin = Math.max(0L, vReceiveMinor - vGive);
        if (bumped > 0) {
            source = source + "+qty";
        }
        if (coin > 0) {
            source = source + "+coin";
        }

        List<ItemStack> give = new ArrayList<>();
        give.add(primary);
        give.addAll(fixedGives);
        return new Quote(
                coin,
                maxVersion,
                source,
                targetId,
                List.copyOf(give),
                vGive,
                vReceiveMinor,
                snap.uses(),
                snap.maxUses(),
                snap.soldOut(),
                snap.specialPrice(),
                snap.reputationScore(),
                bumped);
    }

    private static ItemStack adjustedIngredient1(
            AbstractVillager villager, Player player, MerchantRecipe recipe) {
        int oldSpecial = recipe.getSpecialPrice();
        try {
            if (player != null
                    && villager instanceof org.bukkit.entity.Villager v
                    && !recipe.shouldIgnoreDiscounts()) {
                int rep = VillagerVanillaAdjust.reputationScore(v, player)
                        + VillagerVanillaAdjust.heroOfTheVillageBonus(player);
                recipe.setSpecialPrice(-(int) Math.floor(rep * (double) recipe.getPriceMultiplier()));
            }
            return recipe.getAdjustedIngredient1();
        } finally {
            recipe.setSpecialPrice(oldSpecial);
        }
    }

    private static String mixSource(String a, String b) {
        if (a == null || a.isBlank()) {
            return b;
        }
        if (b == null || b.isBlank() || a.contains(b)) {
            return a;
        }
        if ("oracle".equals(a) && "oracle".equals(b)) {
            return "oracle";
        }
        return a + "/" + b;
    }

    private static Quote emptyFail(String targetId, VillagerVanillaAdjust.Snapshot snap) {
        return new Quote(
                0L,
                0L,
                "invalid",
                targetId,
                List.of(),
                0L,
                0L,
                snap.uses(),
                snap.maxUses(),
                true,
                snap.specialPrice(),
                snap.reputationScore(),
                0);
    }

    public boolean matches(Quote live, long expectedCoin, long expectedVersion, String source) {
        if (!live.source().equals(source)) {
            return false;
        }
        if (live.coinMinor() != expectedCoin) {
            return false;
        }
        if (source.contains("oracle") && live.oracleVersion() != expectedVersion) {
            return false;
        }
        return true;
    }

    public static String formatGive(List<ItemStack> give) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < give.size(); i++) {
            if (i > 0) {
                sb.append(" + ");
            }
            ItemStack s = give.get(i);
            sb.append(s.getType().name()).append("×").append(s.getAmount());
        }
        return sb.toString();
    }

    /**
     * Verifies all required items exist as plain (no meta, empty PDC) items, merging duplicate
     * materials before checking.
     */
    public static boolean hasItems(PlayerInventory inv, List<ItemStack> give) {
        if (inv == null || give == null) {
            return false;
        }
        Map<Material, Integer> merged = mergeItemRequirements(give);
        for (Map.Entry<Material, Integer> entry : merged.entrySet()) {
            if (TraderSellService.countPlain(inv, entry.getKey()) < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Removes the required plain (no meta, empty PDC) items and returns clones of the actual
     * consumed stacks. Returns an empty list (without mutating inventory) if any item is missing.
     */
    public static List<ItemStack> removeItems(PlayerInventory inv, List<ItemStack> give) {
        if (inv == null || give == null) {
            return List.of();
        }
        Map<Material, Integer> merged = mergeItemRequirements(give);
        if (merged.isEmpty()) {
            return List.of();
        }
        for (Map.Entry<Material, Integer> entry : merged.entrySet()) {
            if (TraderSellService.countPlain(inv, entry.getKey()) < entry.getValue()) {
                return List.of();
            }
        }
        ItemStack[] contents = inv.getStorageContents();
        ItemStack[] backup = new ItemStack[contents.length];
        for (int i = 0; i < contents.length; i++) {
            backup[i] = contents[i] == null ? null : contents[i].clone();
        }
        List<ItemStack> consumed = new ArrayList<>();
        for (Map.Entry<Material, Integer> entry : merged.entrySet()) {
            Material type = entry.getKey();
            int left = entry.getValue();
            for (int i = 0; i < contents.length && left > 0; i++) {
                ItemStack slot = contents[i];
                if (!TraderSellService.isPlain(slot, type)) {
                    continue;
                }
                int take = Math.min(left, slot.getAmount());
                ItemStack part = slot.clone();
                part.setAmount(take);
                consumed.add(part);
                int remain = slot.getAmount() - take;
                if (remain <= 0) {
                    contents[i] = null;
                } else {
                    slot.setAmount(remain);
                }
                left -= take;
            }
            if (left > 0) {
                inv.setStorageContents(backup);
                return List.of();
            }
        }
        inv.setStorageContents(contents);
        return List.copyOf(consumed);
    }

    static Map<Material, Integer> mergeItemRequirements(List<ItemStack> give) {
        Map<Material, Integer> merged = new LinkedHashMap<>();
        if (give == null) {
            return merged;
        }
        for (ItemStack need : give) {
            if (need == null || isAir(need.getType()) || need.getAmount() <= 0) {
                continue;
            }
            merged.merge(need.getType(), need.getAmount(), Math::addExact);
        }
        return merged;
    }

    static Map<Material, Integer> mergeRequirements(List<TraderRequirement> requirements) {
        Map<Material, Integer> merged = new LinkedHashMap<>();
        if (requirements == null) {
            return merged;
        }
        for (TraderRequirement req : requirements) {
            if (req == null || isAir(req.material()) || req.amount() <= 0) {
                continue;
            }
            merged.merge(req.material(), req.amount(), Math::addExact);
        }
        return merged;
    }

    static boolean hasPlainSlots(List<PlainSlot> slots, Map<Material, Integer> mergedRequirements) {
        if (slots == null || mergedRequirements == null) {
            return false;
        }
        for (Map.Entry<Material, Integer> entry : mergedRequirements.entrySet()) {
            int count = 0;
            for (PlainSlot slot : slots) {
                if (slot != null && slot.plain && slot.material == entry.getKey() && slot.amount > 0) {
                    count += slot.amount;
                }
            }
            if (count < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    static List<PlainSlot> consumePlainSlots(
            List<PlainSlot> slots, Map<Material, Integer> mergedRequirements) {
        if (!hasPlainSlots(slots, mergedRequirements)) {
            return List.of();
        }
        List<PlainSlot> consumed = new ArrayList<>();
        for (Map.Entry<Material, Integer> entry : mergedRequirements.entrySet()) {
            int left = entry.getValue();
            for (PlainSlot slot : slots) {
                if (left <= 0) {
                    break;
                }
                if (slot == null || !slot.plain || slot.material != entry.getKey() || slot.amount <= 0) {
                    continue;
                }
                int take = Math.min(left, slot.amount);
                slot.amount -= take;
                consumed.add(new PlainSlot(slot.material, take, true));
                left -= take;
            }
        }
        return List.copyOf(consumed);
    }
}
