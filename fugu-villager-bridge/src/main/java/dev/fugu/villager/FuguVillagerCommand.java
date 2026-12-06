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
            sender.sendMessage(
                    "/fuguvillager <status|prices|quote|traders|spawn|remove|restock|reload|models|rep|repadd|represet|spawn-smoke>");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> status(sender);
            case "prices" -> prices(sender);
            case "quote" -> quote(sender, args);
            case "traders" -> traders(sender);
            case "spawn" -> spawn(sender, args);
            case "remove" -> remove(sender);
            case "restock" -> restock(sender);
            case "reload" -> reload(sender);
            case "models" -> models(sender);
            case "rep" -> rep(sender, args);
            case "repadd" -> repAdd(sender, args);
            case "represet" -> repReset(sender, args);
            case "spawn-smoke" -> spawnSmoke(sender);
            default -> sender.sendMessage(
                    "/fuguvillager <status|prices|quote|traders|spawn|remove|restock|reload|models|rep|repadd|represet|spawn-smoke>");
        }
        return true;
    }

    private void repReset(CommandSender sender, String[] args) {
        if (!admin(sender)) {
            return;
        }
        if (args.length < 3) {
            sender.sendMessage("使い方: /fuguvillager represet <player> <traderId>");
            return;
        }
        Player target = org.bukkit.Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage("プレイヤーがいません: " + args[1]);
            return;
        }
        TraderDefinition def = plugin.traders().get(args[2]).orElse(null);
        if (def == null) {
            sender.sendMessage("トレーダーがありません: " + args[2]);
            return;
        }
        plugin.traders().reset(target, def.id());
        sender.sendMessage(
                "なじみ度・納品・購入回数をリセットしました "
                        + target.getName()
                        + " / "
                        + def.id());
    }

    private void repAdd(CommandSender sender, String[] args) {
        if (!admin(sender)) {
            return;
        }
        if (args.length < 4) {
            sender.sendMessage("使い方: /fuguvillager repadd <player> <traderId> <points>");
            return;
        }
        Player target = org.bukkit.Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage("プレイヤーがいません: " + args[1]);
            return;
        }
        TraderDefinition def = plugin.traders().get(args[2]).orElse(null);
        if (def == null) {
            sender.sendMessage("トレーダーがありません: " + args[2]);
            return;
        }
        int points;
        try {
            points = Integer.parseInt(args[3]);
        } catch (NumberFormatException ex) {
            sender.sendMessage("ポイントが不正です: " + args[3]);
            return;
        }
        int now = plugin.traders().addReputation(target, def.id(), points);
        sender.sendMessage(
                "なじみ度を追加しました "
                        + target.getName()
                        + " / "
                        + def.id()
                        + " / "
                        + now);
    }

    private void rep(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤー専用");
            return;
        }
        if (args.length >= 2) {
            TraderDefinition def = plugin.traders().get(args[1]).orElse(null);
            if (def == null) {
                player.sendMessage("トレーダーがありません: " + args[1]);
                return;
            }
            player.sendMessage(repLine(player, def));
            return;
        }
        if (plugin.traders().all().isEmpty()) {
            player.sendMessage("固有トレーダーが読み込まれていません");
            return;
        }
        for (TraderDefinition def : plugin.traders().all()) {
            player.sendMessage(repLine(player, def));
        }
    }

    private String repLine(Player player, TraderDefinition def) {
        int tier = plugin.traders().tier(player, def.id());
        int rep = plugin.traders().reputation(player, def.id());
        int next = plugin.traders().progression().nextTierPoints(tier);
        int limit = plugin.traders().purchaseLimit(tier);
        String delivery =
                plugin.traders()
                        .deliveryFor(player, def)
                        .map(offer -> offer.completed() ? "納品済み" : "納品未")
                        .orElse("納品なし");
        return def.id()
                + " / "
                + def.displayName()
                + " / なじみ度 "
                + rep
                + (next > 0 ? "/" + next : " (MAX)")
                + "（"
                + plugin.traders().progression().tierName(tier)
                + "） 割引 "
                + plugin.traders().progression().formatDiscount(tier)
                + " / 本日上限 "
                + limit
                + " / "
                + delivery;
    }

    private void models(CommandSender sender) {
        if (!admin(sender)) {
            return;
        }
        sender.sendMessage(
                "BetterModel available="
                        + plugin.betterModel().available()
                        + " keys="
                        + plugin.betterModel().keys());
    }

    private void traders(CommandSender sender) {
        if (plugin.traders().all().isEmpty()) {
            sender.sendMessage("固有トレーダーが読み込まれていません");
            return;
        }
        sender.sendMessage("固有トレーダー " + plugin.traders().all().size() + "人");
        for (TraderDefinition def : plugin.traders().all()) {
            sender.sendMessage(
                    "  "
                            + def.id()
                            + " / "
                            + def.displayName()
                            + " / "
                            + def.items().size()
                            + "品 / ×"
                            + def.priceMultiplier());
        }
    }

    private void spawn(CommandSender sender, String[] args) {
        if (!admin(sender)) {
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("使い方: /fuguvillager spawn <id> [world] <x> <y> <z>");
            return;
        }
        String id = args[1];
        try {
            if (args.length == 2) {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("座標を指定してください");
                    return;
                }
                Villager villager = plugin.traderSpawn().spawn(player, id);
                sender.sendMessage(
                        "スポーンしました " + id + " uuid=" + villager.getUniqueId());
                return;
            }
            if (args.length == 5 && sender instanceof Player player) {
                Location location = coordinates(player.getWorld(), args, 2);
                Villager villager = plugin.traderSpawn().spawnAt(location, id);
                sender.sendMessage(
                        "スポーンしました " + id + " uuid=" + villager.getUniqueId());
                return;
            }
            if (args.length == 6) {
                var world = org.bukkit.Bukkit.getWorld(args[2]);
                if (world == null) {
                    sender.sendMessage("ワールドがありません: " + args[2]);
                    return;
                }
                Location location = coordinates(world, args, 3);
                Villager villager = plugin.traderSpawn().spawnAt(location, id);
                sender.sendMessage(
                        "スポーンしました " + id + " uuid=" + villager.getUniqueId());
                return;
            }
            sender.sendMessage("使い方: /fuguvillager spawn <id> [world] <x> <y> <z>");
        } catch (IllegalArgumentException ex) {
            sender.sendMessage("スポーンできません: " + ex.getMessage());
        }
    }

    private static Location coordinates(org.bukkit.World world, String[] args, int start) {
        double x = Double.parseDouble(args[start]);
        double y = Double.parseDouble(args[start + 1]);
        double z = Double.parseDouble(args[start + 2]);
        return new Location(world, x, y, z);
    }

    private void remove(CommandSender sender) {
        if (!admin(sender)) {
            return;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤー専用");
            return;
        }
        plugin.traderSpawn().removeLookedAt(player);
    }

    private void restock(CommandSender sender) {
        if (!admin(sender)) {
            return;
        }
        int changed = plugin.traderRestock().restockAll(true);
        sender.sendMessage("固有トレーダーの在庫をリセットしました: " + changed + "人");
    }

    private void reload(CommandSender sender) {
        if (!admin(sender)) {
            return;
        }
        plugin.traders().reload();
        plugin.traderSpawn().rebuildAll();
        sender.sendMessage("traders.yml を再読込しました: " + plugin.traders().all().size() + "人");
    }

    private boolean admin(CommandSender sender) {
        if (sender.hasPermission("fugu.villager.admin") || sender.isOp()) {
            return true;
        }
        sender.sendMessage("permission fugu.villager.admin が必要");
        return false;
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

    private static final List<String> PLAYER_SUBCOMMANDS =
            List.of("status", "prices", "quote", "traders", "rep");
    private static final List<String> ADMIN_SUBCOMMANDS =
            List.of("spawn", "remove", "restock", "reload", "models", "repadd", "represet", "spawn-smoke");

    static boolean isAdminSender(CommandSender sender) {
        return sender != null && (sender.hasPermission("fugu.villager.admin") || sender.isOp());
    }

    static List<String> tabCompleteSubcommands(boolean isAdmin, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> allowed = new java.util.ArrayList<>(PLAYER_SUBCOMMANDS);
        if (isAdmin) {
            allowed.addAll(ADMIN_SUBCOMMANDS);
        }
        return allowed.stream().filter(s -> s.startsWith(lower)).toList();
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        boolean isAdmin = isAdminSender(sender);
        if (args.length == 1) {
            return tabCompleteSubcommands(isAdmin, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("quote")) {
            return List.of("minecraft:diamond", "minecraft:iron_ingot").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("rep")) {
            return plugin.traders().all().stream()
                    .map(TraderDefinition::id)
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (!isAdmin) {
            return List.of();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("spawn")) {
            return plugin.traders().all().stream()
                    .map(TraderDefinition::id)
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("repadd")) {
            return org.bukkit.Bukkit.getOnlinePlayers().stream()
                    .map(org.bukkit.entity.Player::getName)
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("repadd")) {
            return plugin.traders().all().stream()
                    .map(TraderDefinition::id)
                    .filter(s -> s.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("represet")) {
            return org.bukkit.Bukkit.getOnlinePlayers().stream()
                    .map(org.bukkit.entity.Player::getName)
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("represet")) {
            return plugin.traders().all().stream()
                    .map(TraderDefinition::id)
                    .filter(s -> s.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }
}
