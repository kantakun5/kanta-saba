package dev.fugu.villager;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;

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

    private final VillagerPricing pricing;

    public VillagerBarter(VillagerPricing pricing) {
        this.pricing = pricing;
    }

    public static boolean isBarter(MerchantRecipe recipe) {
        if (recipe == null) {
            return false;
        }
        if (VillagerPricing.emeraldCount(recipe) > 0) {
            return false;
        }
        ItemStack result = recipe.getResult();
        if (result == null || result.getType().isAir()) {
            return false;
        }
        return !nonAirIngredients(recipe).isEmpty();
    }

    public static List<ItemStack> nonAirIngredients(MerchantRecipe recipe) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack ing : recipe.getIngredients()) {
            if (ing != null && !ing.getType().isAir() && ing.getAmount() > 0) {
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
        List<ItemStack> baseIngs = nonAirIngredients(recipe);
        if (baseIngs.isEmpty()) {
            return emptyFail(targetId, snap);
        }

        // Start from vanilla-adjusted first ingredient when it matches primary.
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
        long needMinor = Math.max(0L, vRecv.totalMinor() - vFixed);
        int needAmt = (int) Math.min(maxAmt, Math.max(baseAmt, (needMinor + unit - 1L) / unit));
        int bumped = Math.max(0, needAmt - baseAmt);
        primary.setAmount(needAmt);

        long vGive = vFixed + (long) needAmt * unit;
        long coin = Math.max(0L, vRecv.totalMinor() - vGive);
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
                vRecv.totalMinor(),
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
            if (player != null && villager instanceof org.bukkit.entity.Villager) {
                int rep = 0;
                if (villager instanceof org.bukkit.entity.Villager v) {
                    rep = VillagerVanillaAdjust.reputationScore(v, player);
                    rep += VillagerVanillaAdjust.heroOfTheVillageBonus(player);
                }
                if (!recipe.shouldIgnoreDiscounts()) {
                    int special = -(int) Math.floor(rep * (double) recipe.getPriceMultiplier());
                    recipe.setSpecialPrice(special);
                }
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

    public static boolean hasItems(org.bukkit.inventory.PlayerInventory inv, List<ItemStack> give) {
        for (ItemStack need : give) {
            if (countSimilar(inv, need) < need.getAmount()) {
                return false;
            }
        }
        return true;
    }

    public static void removeItems(org.bukkit.inventory.PlayerInventory inv, List<ItemStack> give) {
        for (ItemStack need : give) {
            removeSimilar(inv, need.getType(), need.getAmount());
        }
    }

    private static int countSimilar(org.bukkit.inventory.PlayerInventory inv, ItemStack need) {
        int n = 0;
        for (ItemStack slot : inv.getStorageContents()) {
            if (slot != null && slot.getType() == need.getType()) {
                n += slot.getAmount();
            }
        }
        return n;
    }

    private static void removeSimilar(
            org.bukkit.inventory.PlayerInventory inv, Material type, int amount) {
        int left = amount;
        ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack slot = contents[i];
            if (slot == null || slot.getType() != type) {
                continue;
            }
            int take = Math.min(left, slot.getAmount());
            slot.setAmount(slot.getAmount() - take);
            if (slot.getAmount() <= 0) {
                contents[i] = null;
            }
            left -= take;
        }
        inv.setStorageContents(contents);
    }
}
