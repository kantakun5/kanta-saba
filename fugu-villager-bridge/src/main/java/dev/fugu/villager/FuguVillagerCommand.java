package dev.fugu.villager;

import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.util.RayTraceResult;

public final class FuguVillagerCommand implements CommandExecutor, TabCompleter {
    private final FuguVillagerBridgePlugin plugin;
    private final VillagerPricing pricing;

    public FuguVillagerCommand(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
        this.pricing = new VillagerPricing(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("/fuguvillager <status|prices|quote|spawn-smoke>");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> status(sender);
            case "prices" -> prices(sender);
            case "quote" -> quote(sender, args);
            case "spawn-smoke" -> spawnSmoke(sender);
            default -> sender.sendMessage("/fuguvillager <status|prices|quote|spawn-smoke>");
        }
        return true;
    }

    private void status(CommandSender sender) {
        sender.sendMessage(
                "FuguVillagerBridge enabled="
                        + plugin.getConfig().getBoolean("enabled", true)
                        + " fallbackMinor="
                        + plugin.getConfig().getLong("emerald-fallback-minor", 100)
                        + " (右クリックでふぐコイン取引)");
    }

    private void quote(CommandSender sender, String[] args) {
        String id = args.length >= 2 ? args[1] : "minecraft:diamond";
        MerchantRecipe fake =
                new MerchantRecipe(new ItemStack(materialFromKey(id), 1), 0, 999, false);
        fake.addIngredient(new ItemStack(Material.EMERALD, 1));
        VillagerPricing.Quote q = pricing.priceBase(fake);
        sender.sendMessage(
                "quote "
                        + q.targetId()
                        + " = "
                        + pricing.formatMajor(q.amountMinor())
                        + " ("
                        + q.source()
                        + (q.oracleVersion() > 0 ? " v" + q.oracleVersion() : "")
                        + ")");
    }

    private static Material materialFromKey(String id) {
        String key = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        Material m = Material.matchMaterial(key);
        return m == null ? Material.DIAMOND : m;
    }

    private void spawnSmoke(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        if (!player.hasPermission("fugu.villager.admin") && !player.isOp()) {
            player.sendMessage("permission fugu.villager.admin（または OP）が必要");
            return;
        }
        Location loc = player.getLocation().clone().add(player.getLocation().getDirection().setY(0).normalize().multiply(2));
        loc.setY(player.getLocation().getY());
        Villager villager = player.getWorld().spawn(loc, Villager.class, v -> {
            v.customName(Component.text("FuguSmokeOracle", NamedTextColor.AQUA));
            v.setCustomNameVisible(true);
            v.setAI(false);
            v.setInvulnerable(true);
            v.setProfession(Villager.Profession.WEAPONSMITH);
            v.setVillagerLevel(5);
            if (v.getAttribute(Attribute.MOVEMENT_SPEED) != null) {
                v.getAttribute(Attribute.MOVEMENT_SPEED).setBaseValue(0);
            }
        });
        MerchantRecipe diamond = emeraldBuy(Material.DIAMOND, 1);
        MerchantRecipe iron = emeraldBuy(Material.IRON_INGOT, 1);
        // D-049 barter: cheap COAL → expensive DIAMOND → qty bump + coin residual
        MerchantRecipe barter = barterTrade(Material.COAL, 1, Material.DIAMOND, 1);
        villager.setRecipes(List.of(diamond, iron, barter));
        player.sendMessage(
                "spawn-smoke OK uuid="
                        + villager.getUniqueId()
                        + " — emerald買い + ぶつぶつ(COAL→DIAMOND)");
        player.sendMessage("ぶつぶつ用: /give @s coal 64");
        for (MerchantRecipe r : List.of(diamond, iron)) {
            VillagerPricing.Quote q = pricing.priceOf(villager, player, r);
            player.sendMessage(
                    "  expect "
                            + q.targetId()
                            + " = "
                            + pricing.formatMajor(q.amountMinor())
                            + " ("
                            + q.source()
                            + (q.oracleVersion() > 0 ? " v" + q.oracleVersion() : "")
                            + " ×"
                            + String.format(java.util.Locale.ROOT, "%.2f", q.factor())
                            + ")");
        }
        VillagerBarter.Quote bq = new VillagerBarter(pricing).priceOf(villager, player, barter);
        player.sendMessage(
                "  barter "
                        + bq.targetId()
                        + " give="
                        + VillagerBarter.formatGive(bq.give())
                        + " coin="
                        + pricing.formatMajor(bq.coinMinor())
                        + " ("
                        + bq.source()
                        + ")");
    }

    private static MerchantRecipe emeraldBuy(Material result, int amount) {
        // maxUses 4; multiplier 0.05 ≈ many vanilla trades (was 0.2 = too punchy)
        MerchantRecipe recipe =
                new MerchantRecipe(new ItemStack(result, amount), 0, 4, true, 5, 0.05f);
        recipe.addIngredient(new ItemStack(Material.EMERALD, 1));
        return recipe;
    }

    private static MerchantRecipe barterTrade(
            Material give, int giveAmt, Material result, int resultAmt) {
        MerchantRecipe recipe =
                new MerchantRecipe(new ItemStack(result, resultAmt), 0, 4, true, 5, 0.05f);
        recipe.addIngredient(new ItemStack(give, giveAmt));
        return recipe;
    }

    private void prices(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        AbstractVillager villager = lookAtVillager(player);
        if (villager == null) {
            player.sendMessage("視線先に村人がいません");
            return;
        }
        player.sendMessage("村人取引見積 (" + villager.getUniqueId() + ")");
        List<MerchantRecipe> recipes = villager.getRecipes();
        int shown = 0;
        VillagerBarter barter = new VillagerBarter(pricing);
        for (int i = 0; i < recipes.size(); i++) {
            MerchantRecipe recipe = recipes.get(i);
            if (VillagerBarter.isBarter(recipe)) {
                VillagerBarter.Quote q = barter.priceOf(villager, player, recipe);
                player.sendMessage(
                        "  ["
                                + i
                                + "] BARTER "
                                + q.targetId()
                                + " ← "
                                + VillagerBarter.formatGive(q.give())
                                + " +coin "
                                + pricing.formatMajor(q.coinMinor())
                                + " ("
                                + q.source()
                                + " uses "
                                + q.uses()
                                + "/"
                                + q.maxUses()
                                + (q.soldOut() ? " SOLD_OUT" : "")
                                + ")");
                shown++;
            } else if (VillagerPricing.isEmeraldBuy(recipe)) {
                VillagerPricing.Quote q = pricing.priceOf(villager, player, recipe);
                player.sendMessage(
                        "  ["
                                + i
                                + "] "
                                + q.targetId()
                                + " ×"
                                + recipe.getResult().getAmount()
                                + " = "
                                + pricing.formatMajor(q.amountMinor())
                                + " ("
                                + q.source()
                                + (q.oracleVersion() > 0 ? " v" + q.oracleVersion() : "")
                                + " ×"
                                + String.format(java.util.Locale.ROOT, "%.2f", q.factor())
                                + " uses "
                                + q.uses()
                                + "/"
                                + q.maxUses()
                                + (q.soldOut() ? " SOLD_OUT" : "")
                                + ")");
                shown++;
            }
        }
        if (shown == 0) {
            player.sendMessage("  （対象取引なし）");
        }
    }

    private static AbstractVillager lookAtVillager(Player player) {
        RayTraceResult hit =
                player.getWorld()
                        .rayTraceEntities(
                                player.getEyeLocation(),
                                player.getEyeLocation().getDirection(),
                                5.0,
                                e -> e instanceof AbstractVillager && e != player);
        if (hit == null) {
            return null;
        }
        Entity e = hit.getHitEntity();
        return e instanceof AbstractVillager v ? v : null;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("status", "prices", "quote", "spawn-smoke").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("quote")) {
            return List.of("minecraft:diamond", "minecraft:iron_ingot").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }
}
