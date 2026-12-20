package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.TropicalFish;
import org.bukkit.entity.Wolf;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * {@code /pet} command: opens Companion terminal or 54-slot Hub GUI, and provides
 * {@code classic}, {@code call}, {@code revive}, {@code hud}, {@code help}, and {@code admin} subcommands.
 */
public final class PetCommand implements CommandExecutor, TabCompleter {
    private static final String DEMO_TAG = "fugu_pet_demo";

    private final PetGearTexts texts;
    private final PetRpgService rpgService;
    private final PetHubGui hubGui;
    private final PetCompanionBridge bridge;
    private final PetGearKeys keys;
    private final Set<UUID> trackedDemoIds = ConcurrentHashMap.newKeySet();

    public PetCommand(PetGearTexts texts) {
        this(texts, null, null, null, null);
    }

    public PetCommand(
            PetGearTexts texts,
            PetRpgService rpgService,
            PetHubGui hubGui,
            PetCompanionBridge bridge,
            PetGearKeys keys) {
        this.texts = texts;
        this.rpgService = rpgService;
        this.hubGui = hubGui;
        this.bridge = bridge;
        this.keys = keys;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && "admin".equalsIgnoreCase(args[0])) {
            return handleAdmin(sender, args);
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(texts.playersOnly());
            return true;
        }
        if (rpgService == null || hubGui == null) {
            player.sendMessage(texts.helpLine1());
            player.sendMessage(texts.helpLine2());
            return true;
        }
        if (args.length == 0) {
            if (bridge != null && bridge.isCompanionCapable(player)) {
                bridge.openTerminal(player, null, null);
            } else {
                hubGui.open(player);
            }
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "classic" -> handleClassic(player, args);
            case "companion" -> handleCompanion(player);
            case "call" -> handleCall(player, args);
            case "revive" -> handleRevive(player, args);
            case "hud" -> handleHud(player, args);
            case "help", "?" -> {
                for (Component line : texts.commandHelpLines()) {
                    player.sendMessage(line);
                }
            }
            default -> {
                for (Component line : texts.commandHelpLines()) {
                    player.sendMessage(line);
                }
            }
        }
        return true;
    }

    private boolean isLedgerBlocked() {
        return rpgService != null && !rpgService.isLedgerWritable();
    }

    private void sendLedgerBlocked(Player player) {
        player.sendMessage(
                PetGearTexts.plain(PetRpgService.LEDGER_BLOCKED_MESSAGE, NamedTextColor.RED));
    }

    private void handleClassic(Player player, String[] args) {
        if (args.length >= 2 && "off".equalsIgnoreCase(args[1])) {
            handleCompanion(player);
            return;
        }
        if (isLedgerBlocked()) {
            sendLedgerBlocked(player);
            hubGui.open(player);
            return;
        }
        boolean wasClassic = rpgService.registry().isClassicPreferred(player.getUniqueId());
        if (!rpgService.registry().setClassicPreferredWithResult(player.getUniqueId(), true)) {
            sendLedgerBlocked(player);
            hubGui.open(player);
            return;
        }
        if (bridge != null) {
            bridge.closeTerminal(player);
        }
        hubGui.open(player);
        if (!wasClassic) {
            player.sendMessage(PetGearTexts.plain(
                    "チェストUIモードに切り替えました（Companionに戻すには画面内ボタンか /pet classic off）",
                    NamedTextColor.GRAY));
        }
    }

    private void handleCompanion(Player player) {
        if (isLedgerBlocked()) {
            sendLedgerBlocked(player);
            return;
        }
        if (!rpgService.registry().setClassicPreferredWithResult(player.getUniqueId(), false)) {
            sendLedgerBlocked(player);
            return;
        }
        if (bridge != null && bridge.isCompanionCapable(player)) {
            bridge.openTerminal(player, null, null);
        } else {
            player.sendMessage(PetGearTexts.plain(
                    "Companion Mod が検出されないためチェストハブを開きます",
                    NamedTextColor.YELLOW));
            hubGui.open(player);
        }
    }

    private void handleCall(Player player, String[] args) {
        List<PetRecord> alive = rpgService.registry().petsOf(player.getUniqueId()).stream()
                .filter(p -> !p.inSoul() && !p.archived())
                .toList();
        if (alive.isEmpty()) {
            player.sendMessage(PetGearTexts.plain("呼び寄せできる活動中のペットがいません", NamedTextColor.RED));
            return;
        }
        String query = args.length >= 2 ? joinArgs(args, 1) : "";
        PetRecord target = matchPet(alive, query);
        if (target == null) {
            player.sendMessage(PetGearTexts.plain("「" + query + "」に一致する活動中ペットが見つかりません", NamedTextColor.RED));
            return;
        }
        var res = rpgService.callPet(player, target.petId());
        player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.AQUA : NamedTextColor.RED));
        if (bridge != null) {
            bridge.notifyOwnerUpdated(player.getUniqueId());
            bridge.pushHudNow(player);
        }
    }

    private void handleRevive(Player player, String[] args) {
        List<PetRecord> soul = rpgService.registry().petsOf(player.getUniqueId()).stream()
                .filter(PetRecord::inSoul)
                .toList();
        if (soul.isEmpty()) {
            player.sendMessage(PetGearTexts.plain("魂の控えに待機しているペットがいません", NamedTextColor.YELLOW));
            return;
        }
        String query = args.length >= 2 ? joinArgs(args, 1) : "";
        PetRecord target = matchPet(soul, query);
        if (target == null) {
            player.sendMessage(PetGearTexts.plain("「" + query + "」に一致する魂控えペットが見つかりません", NamedTextColor.RED));
            return;
        }
        var res = rpgService.revivePet(player, target.petId());
        player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
        if (bridge != null) {
            bridge.notifyOwnerUpdated(player.getUniqueId());
            bridge.pushHudNow(player);
        }
    }

    private void handleHud(Player player, String[] args) {
        if (isLedgerBlocked()) {
            sendLedgerBlocked(player);
            return;
        }
        boolean target;
        if (args.length >= 2 && "on".equalsIgnoreCase(args[1])) {
            target = true;
        } else if (args.length >= 2 && "off".equalsIgnoreCase(args[1])) {
            target = false;
        } else {
            target = !rpgService.registry().isHudEnabled(player.getUniqueId());
        }
        // §8.5: explicit applied-and-saved result (never the current value as success).
        boolean applied = rpgService.registry().setHudEnabledWithResult(player.getUniqueId(), target);
        if (!applied) {
            sendLedgerBlocked(player);
            return;
        }
        player.sendMessage(PetGearTexts.plain(
                target ? "同行ペットミニHUDを ON にしました" : "同行ペットミニHUDを OFF にしました",
                NamedTextColor.AQUA));
        if (bridge != null) {
            bridge.pushHudNow(player);
            bridge.notifyOwnerUpdated(player.getUniqueId());
        }
    }

    private boolean handleAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.pet.admin")) {
            sender.sendMessage(PetGearTexts.plain("権限がありません (fugu.pet.admin)", NamedTextColor.RED));
            return true;
        }
        if (rpgService == null || keys == null) {
            sender.sendMessage(PetGearTexts.plain("Pet RPG サービスが初期化されていません", NamedTextColor.RED));
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(PetGearTexts.plain(
                    "/pet admin shard [player] [amount] | /pet admin xp <amount> | demo | demo-backpacks | clear-demo",
                    NamedTextColor.YELLOW));
            return true;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        if ("shard".equals(action)) {
            Player target = null;
            int amount = 1;
            if (args.length >= 3) {
                Integer asNum = tryParseInt(args[2]);
                if (asNum != null && args.length == 3 && sender instanceof Player self) {
                    target = self;
                    amount = Math.max(1, Math.min(64, asNum));
                } else {
                    target = Bukkit.getPlayerExact(args[2]);
                    if (target == null) {
                        sender.sendMessage(PetGearTexts.plain("プレイヤーが見つかりません: " + args[2], NamedTextColor.RED));
                        return true;
                    }
                    if (args.length >= 4) {
                        Integer amt = tryParseInt(args[3]);
                        if (amt == null || amt <= 0) {
                            sender.sendMessage(PetGearTexts.plain("数量は 1〜64 の整数で指定してください", NamedTextColor.RED));
                            return true;
                        }
                        amount = Math.min(64, amt);
                    }
                }
            } else if (sender instanceof Player self) {
                target = self;
            } else {
                sender.sendMessage(PetGearTexts.plain("/pet admin shard <player> [amount]", NamedTextColor.RED));
                return true;
            }
            ItemStack shard = PetReviveShard.create(keys.reviveShard, amount);
            HashMap<Integer, ItemStack> leftover = target.getInventory().addItem(shard);
            for (ItemStack extra : leftover.values()) {
                target.getWorld().dropItemNaturally(target.getLocation(), extra);
            }
            sender.sendMessage(PetGearTexts.plain(
                    target.getName() + " に「魂の結晶」×" + amount + " を付与しました",
                    NamedTextColor.AQUA));
            if (bridge != null) {
                bridge.notifyOwnerUpdated(target.getUniqueId());
            }
            return true;
        }
        if ("xp".equals(action)) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(texts.playersOnly());
                return true;
            }
            if (args.length < 3) {
                sender.sendMessage(PetGearTexts.plain("/pet admin xp <amount>", NamedTextColor.YELLOW));
                return true;
            }
            Integer xp = tryParseInt(args[2]);
            if (xp == null || xp <= 0 || xp > 100_000) {
                sender.sendMessage(PetGearTexts.plain("XP量は 1〜100000 の整数で指定してください", NamedTextColor.RED));
                return true;
            }
            var res = rpgService.grantAdminBondXp(player, xp);
            player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GOLD : NamedTextColor.RED));
            if (bridge != null) {
                bridge.pushHudNow(player);
            }
            return true;
        }
        if ("demo".equals(action)) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(texts.playersOnly());
                return true;
            }
            setupDemo(player);
            return true;
        }
        if ("demo-backpacks".equals(action)) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(texts.playersOnly());
                return true;
            }
            setupDemoBackpacks(player);
            return true;
        }
        if ("demo-b201".equals(action)) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(texts.playersOnly());
                return true;
            }
            setupDemoB201(player);
            return true;
        }
        if ("emote".equals(action)) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(texts.playersOnly());
                return true;
            }
            String phaseArg = args.length >= 3 ? args[2].trim().toUpperCase(Locale.ROOT) : "WASHIWASHI";
            String phase =
                    switch (phaseArg) {
                        case "SOFT" -> PetEmoteWireCodec.PHASE_SOFT;
                        case "CLIMAX" -> PetEmoteWireCodec.PHASE_CLIMAX;
                        default -> PetEmoteWireCodec.PHASE_WASHIWASHI;
                    };
            int durMs = args.length >= 4 && tryParseInt(args[3]) != null ? tryParseInt(args[3]) : 4_000;
            String speciesFilter = args.length >= 5 ? args[4].trim().toUpperCase(Locale.ROOT) : "";
            triggerNearestAdminEmote(player, phase, durMs, speciesFilter);
            return true;
        }
        if ("clear-demo".equals(action)) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(texts.playersOnly());
                return true;
            }
            if (isLedgerBlocked()) {
                sendLedgerBlocked(player);
                return true;
            }
            int removed = clearDemo(player);
            if (removed < 0) {
                player.sendMessage(PetGearTexts.plain(PetRpgService.LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                return true;
            }
            player.sendMessage(PetGearTexts.plain(
                    "デモペット・魂記録・結晶を削除しました（" + removed + " 件）",
                    NamedTextColor.AQUA));
            return true;
        }
        sender.sendMessage(PetGearTexts.plain(
                "/pet admin shard [player] [amount] | /pet admin xp <amount> | demo | demo-backpacks | clear-demo",
                NamedTextColor.YELLOW));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            List<String> base = new ArrayList<>(List.of("classic", "call", "revive", "hud", "help"));
            if (sender.hasPermission("fugu.pet.admin")) {
                base.add("admin");
            }
            return prefixMatch(base, args[0]);
        }
        if (args.length == 2) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if ("hud".equals(sub) || "classic".equals(sub)) {
                return prefixMatch(List.of("on", "off"), args[1]);
            }
            if ("admin".equals(sub) && sender.hasPermission("fugu.pet.admin")) {
                return prefixMatch(List.of("shard", "xp", "demo", "demo-backpacks", "demo-b201", "emote", "clear-demo"), args[1]);
            }
            if ("call".equals(sub) && sender instanceof Player p && rpgService != null) {
                List<String> names = rpgService.registry().petsOf(p.getUniqueId()).stream()
                        .filter(r -> !r.inSoul() && !r.archived())
                        .map(PetRecord::name)
                        .toList();
                return prefixMatch(names, args[1]);
            }
            if ("revive".equals(sub) && sender instanceof Player p && rpgService != null) {
                List<String> names = rpgService.registry().petsOf(p.getUniqueId()).stream()
                        .filter(PetRecord::inSoul)
                        .map(PetRecord::name)
                        .toList();
                return prefixMatch(names, args[1]);
            }
            return out;
        }
        if (args.length == 3 && "admin".equalsIgnoreCase(args[0]) && sender.hasPermission("fugu.pet.admin")) {
            if ("shard".equalsIgnoreCase(args[1])) {
                List<String> candidates = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) {
                    candidates.add(p.getName());
                }
                candidates.add("1");
                candidates.add("5");
                return prefixMatch(candidates, args[2]);
            }
            if ("xp".equalsIgnoreCase(args[1])) {
                return prefixMatch(List.of("50", "200", "1000"), args[2]);
            }
        }
        return out;
    }

    private void setupDemo(Player player) {
        if (isLedgerBlocked()) {
            sendLedgerBlocked(player);
            return;
        }
        clearDemo(player);
        UUID ownerId = player.getUniqueId();
        if (!rpgService.registry().setClassicPreferredWithResult(ownerId, false)) {
            // §8.5: do not proceed on a merely-intended setting; the save result must be confirmed.
            sendLedgerBlocked(player);
            return;
        }
        Location base = player.getLocation();
        World world = base.getWorld();
        if (world == null) {
            player.sendMessage(PetGearTexts.plain("ワールドを取得できませんでした", NamedTextColor.RED));
            return;
        }

        // 1. Owned Wolf "ポチ" (Bond Lv 12, Diamond Helmet + Iron Chestplate + Diamond Sword with B-160 affixes)
        Location wolfLoc = base.clone().add(1.5d, 0.0d, 0.5d);
        Wolf wolf = world.spawn(wolfLoc, Wolf.class, w -> {
            w.setTamed(true);
            w.setOwner(player);
            w.setRemoveWhenFarAway(false);
            w.customName(Component.text("ポチ"));
            w.setCustomNameVisible(true);
            w.addScoreboardTag(DEMO_TAG);
        });
        PetRecord pochi = registerDemoRecord(wolf, ownerId, "ポチ", 12, 120, false);
        ItemStack helmet = withAffixBody(new ItemStack(Material.DIAMOND_HELMET), "defense=8,health=6");
        ItemStack chest = new ItemStack(Material.IRON_CHESTPLATE);
        ItemStack sword = withAffixBody(new ItemStack(Material.DIAMOND_SWORD), "attack=10,crit=15");
        ItemStack[] wolfGear = new ItemStack[] {helmet, chest, null, sword};
        rpgService.gearStore().write(wolf, wolfGear);
        rpgService.syncEntityAttributes(wolf, pochi, wolfGear);
        setFullHealth(wolf, pochi);
        rpgService.visuals().syncWolfWeapon(wolf, sword);

        // 2. Contracted Allay "ルナ" (Bond Lv 8)
        Location allayLoc = base.clone().add(-1.5d, 0.5d, 0.5d);
        Allay allay = world.spawn(allayLoc, Allay.class, a -> {
            a.getPersistentDataContainer().set(keys.petOwner, PersistentDataType.STRING, ownerId.toString());
            a.setCanDuplicate(false);
            a.setRemoveWhenFarAway(false);
            a.customName(Component.text("ルナ"));
            a.setCustomNameVisible(true);
            a.addScoreboardTag(DEMO_TAG);
        });
        PetRecord luna = registerDemoRecord(allay, ownerId, "ルナ", 8, 60, false);
        rpgService.syncEntityAttributes(allay, luna, new ItemStack[PetGearSlot.values().length]);
        setFullHealth(allay, luna);

        // 3. SOUL Cat "ミケ" (Bond Lv 6, Golden Helmet in soulGear)
        UUID mikeId = UUID.randomUUID();
        Map<String, String> mikeApp = new LinkedHashMap<>();
        mikeApp.put("catType", "minecraft:calico");
        mikeApp.put("collarColor", "ORANGE");
        mikeApp.put("demo", "true");
        PetRecord mike = new PetRecord(
                mikeId,
                ownerId,
                EntityType.CAT,
                "ミケ",
                6,
                30,
                PetBehaviorMode.DEFENSIVE,
                true,
                false,
                false,
                0.0d,
                15.0d,
                world.getName(),
                base.getX(),
                base.getY(),
                base.getZ(),
                0L,
                System.currentTimeMillis(),
                System.currentTimeMillis(),
                mikeApp,
                PetRecord.emptyGearBase64());
        mike.setSoulGearItems(new ItemStack[] {new ItemStack(Material.GOLDEN_HELMET), null, null, null});
        rpgService.registry().putPet(mike);
        trackedDemoIds.add(mikeId);

        // 4. 3 valid PDC 魂の結晶 marked as demo shards
        ItemStack shards = PetReviveShard.create(keys.reviveShard, 3);
        ItemMeta shardMeta = shards.getItemMeta();
        if (shardMeta != null) {
            shardMeta.getPersistentDataContainer().set(demoShardKey(), PersistentDataType.BYTE, (byte) 1);
            shards.setItemMeta(shardMeta);
        }
        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(shards);
        for (ItemStack extra : leftover.values()) {
            world.dropItemNaturally(base, extra);
        }

        if (!rpgService.registry().saveSyncWithResult()) {
            player.sendMessage(PetGearTexts.plain(PetRpgService.LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return;
        }
        if (bridge != null) {
            bridge.notifyOwnerUpdated(ownerId);
            bridge.pushHudNow(player);
        }
        player.sendMessage(PetGearTexts.plain(
                "ペット検証デモを配置しました（ポチ Lv12 / ルナ Lv8 / 魂控え ミケ Lv6 / 魂の結晶×3）",
                NamedTextColor.GOLD));
    }

    private void setupDemoBackpacks(Player player) {
        if (isLedgerBlocked()) {
            sendLedgerBlocked(player);
            return;
        }
        setupDemo(player);
        UUID ownerId = player.getUniqueId();
        Location base = player.getLocation();
        World world = base.getWorld();
        if (world == null) {
            return;
        }

        // 5. Contracted Axolotl "ウパ" (LUCY, Bond Lv 10, XP 80)
        Location axoLoc = base.clone().add(2.0d, 0.0d, -1.0d);
        Axolotl axo = world.spawn(axoLoc, Axolotl.class, a -> {
            a.getPersistentDataContainer().set(keys.petOwner, PersistentDataType.STRING, ownerId.toString());
            a.setVariant(Axolotl.Variant.LUCY);
            a.setRemoveWhenFarAway(false);
            a.customName(Component.text("ウパ"));
            a.setCustomNameVisible(true);
            a.addScoreboardTag(DEMO_TAG);
        });
        PetRecord upa = registerDemoRecord(axo, ownerId, "ウパ", 10, 80, false);
        rpgService.syncEntityAttributes(axo, upa, new ItemStack[PetGearSlot.values().length]);
        setFullHealth(axo, upa);

        // 6. Contracted TropicalFish "ニモ" (ORANGE/WHITE STRIPEY, Bond Lv 7, XP 40)
        Location fishLoc = base.clone().add(-2.0d, 0.5d, -1.0d);
        TropicalFish fish = world.spawn(fishLoc, TropicalFish.class, f -> {
            f.getPersistentDataContainer().set(keys.petOwner, PersistentDataType.STRING, ownerId.toString());
            f.setBodyColor(DyeColor.ORANGE);
            f.setPatternColor(DyeColor.WHITE);
            f.setPattern(TropicalFish.Pattern.STRIPEY);
            f.setRemoveWhenFarAway(false);
            f.customName(Component.text("ニモ"));
            f.setCustomNameVisible(true);
            f.addScoreboardTag(DEMO_TAG);
        });
        PetRecord nimo = registerDemoRecord(fish, ownerId, "ニモ", 7, 40, false);
        rpgService.syncEntityAttributes(fish, nimo, new ItemStack[PetGearSlot.values().length]);
        setFullHealth(fish, nimo);

        if (!rpgService.registry().saveSyncWithResult()) {
            player.sendMessage(PetGearTexts.plain(PetRpgService.LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return;
        }
        if (bridge != null) {
            bridge.notifyOwnerUpdated(ownerId);
            bridge.pushHudNow(player);
        }
        player.sendMessage(PetGearTexts.plain(
                "水棲バックパック検証ペットを追加配置しました（ウパ Lv10 / ニモ Lv7）",
                NamedTextColor.AQUA));
    }

    private void setupDemoB201(Player player) {
        if (isLedgerBlocked()) {
            sendLedgerBlocked(player);
            return;
        }
        setupDemo(player);
        UUID ownerId = player.getUniqueId();
        long now = System.currentTimeMillis();
        for (PetRecord rec : rpgService.registry().petsOf(ownerId)) {
            if ("ポチ".equals(rec.name()) && !rec.inSoul()) {
                rec.setAwakeningStars(3);
                rec.setBondLevel(32);
                rec.setBondXp(180);
                rec.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
                rec.selectBuildNode(PetBuildCatalog.BuildNode.STR_T1_A);
                rec.selectBuildNode(PetBuildCatalog.BuildNode.STR_T2_B);
                rec.selectBuildNode(PetBuildCatalog.BuildNode.STR_T3_A);
                rec.selectBuildNode(PetBuildCatalog.BuildNode.STR_T4_A);
                rec.addOwnedAccessory(PetBuildCatalog.Accessory.FANG_COLLAR);
                rec.addOwnedAccessory(PetBuildCatalog.Accessory.FLUFFY_RIBBON);
                rec.addOwnedAccessory(PetBuildCatalog.Accessory.CROWN_EMBLEM);
                rec.equipAccessory(PetBuildCatalog.Accessory.FANG_COLLAR);
                rec.equipAccessory(PetBuildCatalog.Accessory.FLUFFY_RIBBON);
                rec.setHappyUntilMs(now + 300_000L);
                Entity live = Bukkit.getEntity(rec.petId());
                if (live instanceof LivingEntity living && living.isValid() && !living.isDead()) {
                    rpgService.syncEntityAttributes(living, rec, rpgService.gearStore().read(living));
                    setFullHealth(living, rec);
                }
            }
        }
        if (!rpgService.registry().saveSyncWithResult()) {
            player.sendMessage(PetGearTexts.plain(PetRpgService.LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return;
        }
        if (bridge != null) {
            bridge.notifyOwnerUpdated(ownerId);
            bridge.pushHudNow(player);
        }
        player.sendMessage(PetGearTexts.plain(
                "B-201 検証デモを配置しました（ポチ ★3 Lv.32 猛攻ビルド+アクセ2枠+ご機嫌）",
                NamedTextColor.GOLD));
    }

    private void triggerNearestAdminEmote(Player player, String phase, int durationMs, String speciesFilter) {
        if (bridge == null) {
            return;
        }
        LivingEntity nearest = null;
        double bestDistSq = Double.MAX_VALUE;
        boolean filterSpecies = speciesFilter != null && !speciesFilter.isBlank();
        if (!filterSpecies) {
            for (PetRecord rec : rpgService.registry().petsOf(player.getUniqueId())) {
                if (rec.inSoul()) {
                    continue;
                }
                Entity entity = Bukkit.getEntity(rec.petId());
                if (entity instanceof LivingEntity living && living.isValid() && !living.isDead()
                        && living.getWorld().equals(player.getWorld())) {
                    double d2 = living.getLocation().distanceSquared(player.getLocation());
                    if (d2 < bestDistSq) {
                        bestDistSq = d2;
                        nearest = living;
                    }
                }
            }
        }
        if (nearest == null) {
            for (Entity entity : player.getNearbyEntities(20.0d, 10.0d, 20.0d)) {
                if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                    continue;
                }
                if (!PettableAnimals.isSupportedAnimal(living.getType())) {
                    continue;
                }
                if (filterSpecies && !living.getType().name().equalsIgnoreCase(speciesFilter)) {
                    continue;
                }
                double d2 = living.getLocation().distanceSquared(player.getLocation());
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    nearest = living;
                }
            }
        }
        if (nearest == null) {
            player.sendMessage(PetGearTexts.plain("近くにペット・どうぶつが見つかりません", NamedTextColor.RED));
            return;
        }
        double prog = PetEmoteWireCodec.PHASE_CLIMAX.equals(phase) ? 1.0d
                : (PetEmoteWireCodec.PHASE_WASHIWASHI.equals(phase) ? 0.78d : 0.35d);
        bridge.triggerAdminEmote(player, nearest, phase, prog, durationMs);
        player.sendMessage(PetGearTexts.plain("エモート再生: " + phase + " (" + durationMs + "ms)", NamedTextColor.LIGHT_PURPLE));
    }

    private int clearDemo(Player player) {
        if (isLedgerBlocked()) {
            return 0;
        }
        UUID ownerId = player.getUniqueId();
        if (!rpgService.registry().setClassicPreferredWithResult(ownerId, false)) {
            // §8.5 L413: the confirmed-save result gates the cleanup — never proceed on a
            // discarded/assumed success when the preference write was refused or failed.
            player.sendMessage(PetGearTexts.plain(PetRpgService.LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return 0;
        }
        Set<UUID> removedUniqueIds = new HashSet<>();
        Set<UUID> toRemoveIds = new HashSet<>();

        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : List.copyOf(world.getEntities())) {
                boolean taggedDemo = entity.getScoreboardTags().contains(DEMO_TAG);
                UUID resolvedOwner = rpgService.resolveOwner(entity);
                if (taggedDemo && (ownerId.equals(resolvedOwner) || resolvedOwner == null)) {
                    toRemoveIds.add(entity.getUniqueId());
                    removeDemoEntity(entity);
                    removedUniqueIds.add(entity.getUniqueId());
                }
            }
        }

        for (PetRecord rec : rpgService.registry().petsOf(ownerId)) {
            boolean demoMarked = "true".equalsIgnoreCase(rec.appearance().get("demo"));
            boolean tracked = trackedDemoIds.contains(rec.petId());
            boolean soulMike = rec.inSoul() && "ミケ".equals(rec.name()) && (demoMarked || tracked);
            if (demoMarked || tracked || soulMike || toRemoveIds.contains(rec.petId())) {
                Entity live = Bukkit.getEntity(rec.petId());
                if (live != null) {
                    removeDemoEntity(live);
                }
                rpgService.registry().removePet(rec.petId());
                trackedDemoIds.remove(rec.petId());
                removedUniqueIds.add(rec.petId());
            }
        }
        for (UUID id : toRemoveIds) {
            rpgService.registry().removePet(id);
            trackedDemoIds.remove(id);
        }

        NamespacedKey dKey = demoShardKey();
        for (int i = 0; i < player.getInventory().getSize(); i++) {
            ItemStack item = player.getInventory().getItem(i);
            if (item != null
                    && PetReviveShard.isShard(item, keys.reviveShard)
                    && item.hasItemMeta()
                    && item.getItemMeta().getPersistentDataContainer().has(dKey, PersistentDataType.BYTE)) {
                player.getInventory().setItem(i, null);
            }
        }

        if (!rpgService.registry().saveSyncWithResult()) {
            // Ledger removal was not confirmed (store is held); caller must not report success.
            return -1;
        }
        if (bridge != null) {
            bridge.notifyOwnerUpdated(ownerId);
            bridge.pushHudNow(player);
        }
        return removedUniqueIds.size();
    }

    private PetRecord registerDemoRecord(
            LivingEntity entity, UUID ownerId, String name, int level, int xp, boolean inSoul) {
        Location loc = entity.getLocation();
        Map<String, String> app = new LinkedHashMap<>(PetRecord.captureAppearance(entity));
        app.put("demo", "true");
        PetRecord rec = rpgService.ensureRegistered(entity, ownerId);
        if (rec == null) {
            rec = PetRecord.createNew(
                    entity.getUniqueId(),
                    ownerId,
                    entity.getType(),
                    name,
                    loc.getWorld() != null ? loc.getWorld().getName() : "world",
                    loc.getX(),
                    loc.getY(),
                    loc.getZ(),
                    entity.getHealth(),
                    20.0d,
                    app);
            entity.getPersistentDataContainer().set(keys.petId, PersistentDataType.STRING, entity.getUniqueId().toString());
            rpgService.registry().putPet(rec);
        } else {
            rec.replaceAppearance(app);
        }
        rec.setName(name);
        rec.setBondLevel(level);
        rec.setBondXp(xp);
        rec.setInSoul(inSoul);
        trackedDemoIds.add(entity.getUniqueId());
        return rec;
    }

    private void removeDemoEntity(Entity entity) {
        UUID id = entity.getUniqueId();
        if (rpgService.visuals().isInBackpack(entity)) {
            rpgService.visuals().stopBackpackByPet(id);
        }
        if (entity instanceof Wolf) {
            rpgService.visuals().removeWolfDisplay(id);
        }
        rpgService.gearStore().clear(entity);
        entity.remove();
    }

    private NamespacedKey demoShardKey() {
        return new NamespacedKey(rpgService.plugin(), "pet_demo_shard");
    }

    private static ItemStack withAffixBody(ItemStack stack, String body) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.getPersistentDataContainer().set(PetAffixBody.KEY, PersistentDataType.STRING, body);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static void setFullHealth(LivingEntity living, PetRecord rec) {
        var inst = living.getAttribute(Attribute.MAX_HEALTH);
        double max = inst == null ? 20.0d : Math.max(1.0d, inst.getValue());
        living.setHealth(max);
        rec.setLastMaxHp(max);
        rec.setLastHp(max);
    }

    private static PetRecord matchPet(List<PetRecord> list, String query) {
        if (query == null || query.isBlank()) {
            return list.isEmpty() ? null : list.get(0);
        }
        String q = query.trim().toLowerCase(Locale.ROOT);
        for (PetRecord r : list) {
            if (r.name().equalsIgnoreCase(q)) {
                return r;
            }
        }
        for (PetRecord r : list) {
            if (r.name().toLowerCase(Locale.ROOT).contains(q)) {
                return r;
            }
        }
        return null;
    }

    private static String joinArgs(String[] args, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) sb.append(' ');
            sb.append(args[i]);
        }
        return sb.toString();
    }

    private static Integer tryParseInt(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static List<String> prefixMatch(List<String> candidates, String prefix) {
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c != null && c.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(c);
            }
        }
        return out;
    }
}
