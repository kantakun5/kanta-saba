package dev.fugu.gacha;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Place / sit / spin loop for world slot cabinets. */
public final class SlotMachineManager {
    final JavaPlugin plugin;
    private final SlotService slotService;
    private final SlotMachineStore store;
    final SlotSitBridge sitBridge;
    private final SlotCompanionHud companionHud;
    private final Map<UUID, Live> byId = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> occupantToMachine = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> betIndexByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastBetChangeMs = new ConcurrentHashMap<>();
    private BukkitTask ticker;
    private long tick;

    static final class Live {
        final SlotMachineStore.Record record;
        final SlotMachineVisuals visuals;
        UUID occupant;
        UUID spinner;
        boolean spinning;
        long sitAtMs;

        Live(SlotMachineStore.Record record, SlotMachineVisuals visuals) {
            this.record = record;
            this.visuals = visuals;
        }

        World world() {
            return SlotMachineStore.resolveWorld(record);
        }

        Block seatBlock() {
            World world = world();
            if (world == null) {
                return null;
            }
            return world.getBlockAt(record.seatX(), record.seatY(), record.seatZ());
        }

        BlockFace facing() {
            return SlotMachineStore.facingOf(record);
        }

        Location machineMin() {
            Block seat = seatBlock();
            if (seat == null) {
                return null;
            }
            return seat.getRelative(facing()).getLocation();
        }
    }

    public SlotMachineManager(JavaPlugin plugin, SlotService slotService, SlotMachineStore store) {
        this.plugin = plugin;
        this.slotService = slotService;
        this.store = store;
        this.sitBridge = new SlotSitBridge(plugin);
        this.companionHud = new SlotCompanionHud(plugin);
    }

    public void start() {
        for (SlotMachineStore.Record record : store.all()) {
            spawnLive(record);
        }
        ticker =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    tick++;
                                    for (Live live : byId.values()) {
                                        live.visuals.tickIdle(tick);
                                    }
                                    if (tick % 12 == 0) {
                                        paintOccupants();
                                    }
                                },
                                20L,
                                4L);
        bindGSitEvents();
        companionHud.start();
    }

    void onChunkLoad(org.bukkit.Chunk chunk) {
        for (Live live : byId.values()) {
            if (!chunk.getWorld().getUID().equals(live.record.worldId())) {
                continue;
            }
            int cx = live.record.seatX() >> 4;
            int cz = live.record.seatZ() >> 4;
            if (chunk.getX() == cx && chunk.getZ() == cz) {
                if (live.visuals.hitbox() == null || !live.visuals.hitbox().isValid()) {
                    live.visuals.spawn();
                }
            }
        }
    }

    public void shutdown() {
        if (ticker != null) {
            ticker.cancel();
            ticker = null;
        }
        for (UUID playerId : occupantToMachine.keySet()) {
            Player seated = Bukkit.getPlayer(playerId);
            if (seated != null) {
                companionHud.hide(seated);
            }
        }
        companionHud.stop();
        for (Live live : byId.values()) {
            live.visuals.despawn();
        }
        byId.clear();
        occupantToMachine.clear();
        sitBridge.shutdown();
    }

    public void place(Player player) {
        Block base = findPlaceBase(player);
        if (base == null) {
            player.sendMessage("§c床の上に立って実行するか、置きたい床ブロックを見てください");
            return;
        }
        if (SlotPlace.isLiquid(base.getType())) {
            player.sendMessage("§c水・溶岩の上には置けません");
            return;
        }
        BlockFace facing = SlotMachineLayout.horizontalYaw(player.getLocation().getYaw());
        Block seat = base.getRelative(BlockFace.UP);
        if (!SlotPlace.isReplaceable(seat.getType())) {
            player.sendMessage("§c椅子の位置が塞がっています（" + seat.getType().name() + "）");
            return;
        }
        Block machine = seat.getRelative(facing);
        if (!SlotPlace.isReplaceable(machine.getType())) {
            player.sendMessage("§c筐体の位置が塞がっています（" + machine.getType().name() + "） 向きを変えてみてください");
            return;
        }
        if (liveByBlock(seat) != null || liveByBlock(machine) != null) {
            player.sendMessage("§cそこにはすでにスロット台があります");
            return;
        }
        List<SlotMachineStore.PlacedBlock> placed = new ArrayList<>();
        applySeatStairs(seat, facing);
        placed.add(blockOf(seat));
        machine.setType(Material.JUKEBOX, false);
        placed.add(blockOf(machine));
        Block left = machine.getRelative(SlotMachineLayout.leftOf(facing));
        Block right = machine.getRelative(SlotMachineLayout.leftOf(facing).getOppositeFace());
        if (SlotPlace.isReplaceable(left.getType())) {
            left.setType(Material.NOTE_BLOCK, false);
            placed.add(blockOf(left));
        }
        if (SlotPlace.isReplaceable(right.getType())) {
            right.setType(Material.NOTE_BLOCK, false);
            placed.add(blockOf(right));
        }
        Block screen = machine.getRelative(BlockFace.UP);
        if (screen.getType() == Material.REDSTONE_LAMP || SlotPlace.isReplaceable(screen.getType())) {
            screen.setType(Material.AIR, false);
        }
        UUID id = UUID.randomUUID();
        SlotMachineStore.Record record =
                new SlotMachineStore.Record(
                        id,
                        seat.getWorld().getUID(),
                        seat.getWorld().getName(),
                        seat.getX(),
                        seat.getY(),
                        seat.getZ(),
                        facing.name(),
                        List.copyOf(placed));
        store.put(record);
        if (!spawnLive(record)) {
            player.sendMessage("§c台は置いたけど見た目のスポーンに失敗した。ログを確認して /slot remove で消せる");
            return;
        }
        SlotFx.sitWelcome(player, machine.getLocation().add(0.5, 1.2, 0.5));
        player.sendMessage("§6スロット台を設置した。椅子に座って右クリックでスピン！");
    }

    private Block findPlaceBase(Player player) {
        Block looked = lookBlock(player);
        Block fromLook = solidBaseFrom(looked);
        if (fromLook != null) {
            return fromLook;
        }
        Block feet = player.getLocation().getBlock();
        Block under = solidBaseFrom(feet);
        if (under != null) {
            return under;
        }
        return solidBaseFrom(feet.getRelative(BlockFace.DOWN));
    }

    private static Block lookBlock(Player player) {
        try {
            var hit = player.rayTraceBlocks(24.0, org.bukkit.FluidCollisionMode.NEVER);
            if (hit != null && hit.getHitBlock() != null) {
                return hit.getHitBlock();
            }
        } catch (RuntimeException ignored) {
            // older API surface
        }
        return player.getTargetBlockExact(24);
    }

    private static Block solidBaseFrom(Block start) {
        Block cursor = start;
        for (int i = 0; i < 5 && cursor != null; i++) {
            Material type = cursor.getType();
            if (SlotPlace.isBase(type)) {
                return cursor;
            }
            if (!SlotPlace.isReplaceable(type) && !SlotPlace.isLiquid(type)) {
                return null;
            }
            cursor = cursor.getRelative(BlockFace.DOWN);
        }
        return null;
    }

    public void removeNearest(Player player) {
        Live live = nearest(player, 8);
        if (live == null) {
            player.sendMessage("§c近くにスロット台がありません");
            return;
        }
        remove(live);
        player.sendMessage("§7スロット台を撤去した");
    }

    public boolean isProtected(Block block) {
        return liveByBlock(block) != null;
    }

    /** Pure read (B-243a Wave 1b-2): backing store for QoL queries. */
    public SlotMachineStore store() {
        return store;
    }

    /**
     * Pure coordinate comparison (B-243a section 1.4 row 6, no world access): the seat cell,
     * every recorded cabinet block, the seat support cell ({@code seat y-1}), and the 3D screen
     * space above the cabinet ({@code machine y+1}, plus the cell above any recorded JUKEBOX
     * block).
     */
    public boolean isProtectedOrSupport(UUID worldId, int x, int y, int z) {
        if (worldId == null || store == null) {
            return false;
        }
        for (SlotMachineStore.Record record : store.all()) {
            if (record == null || !worldId.equals(record.worldId())) {
                continue;
            }
            if (x == record.seatX() && y == record.seatY() && z == record.seatZ()) {
                return true;
            }
            if (x == record.seatX() && y == record.seatY() - 1 && z == record.seatZ()) {
                return true;
            }
            BlockFace facing = SlotMachineStore.facingOf(record);
            int machineX = record.seatX() + facing.getModX();
            int machineZ = record.seatZ() + facing.getModZ();
            if (x == machineX && y == record.seatY() + 1 && z == machineZ) {
                return true;
            }
            if (record.blocks() != null) {
                for (SlotMachineStore.PlacedBlock block : record.blocks()) {
                    if (block == null) {
                        continue;
                    }
                    if (block.x() == x && block.y() == y && block.z() == z) {
                        return true;
                    }
                    if ("JUKEBOX".equals(block.material())
                            && block.x() == x
                            && block.y() + 1 == y
                            && block.z() == z) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Pure read (B-243a Wave 1b-2): whether the entity carries the slot-machine PDC tag naming
     * a machine present in the store. Reads the entity PDC only; never mutates manager state.
     */
    public boolean isSlotMachineEntity(Entity entity) {
        if (entity == null || store == null) {
            return false;
        }
        String id;
        try {
            id =
                    entity.getPersistentDataContainer()
                            .get(
                                    new org.bukkit.NamespacedKey("fugugacha", "slot_machine"),
                                    org.bukkit.persistence.PersistentDataType.STRING);
        } catch (RuntimeException ex) {
            return false;
        }
        if (id == null || id.isBlank()) {
            return false;
        }
        UUID machineId;
        try {
            machineId = UUID.fromString(id.trim());
        } catch (RuntimeException ex) {
            return false;
        }
        for (SlotMachineStore.Record record : store.all()) {
            if (machineId.equals(record.id())) {
                return true;
            }
        }
        return false;
    }

    public Live liveByBlock(Block block) {
        if (block == null) {
            return null;
        }
        for (Live live : byId.values()) {
            if (!block.getWorld().getUID().equals(live.record.worldId())) {
                continue;
            }
            if (block.getX() == live.record.seatX()
                    && block.getY() == live.record.seatY()
                    && block.getZ() == live.record.seatZ()) {
                return live;
            }
            for (SlotMachineStore.PlacedBlock placed : live.record.blocks()) {
                if (placed.x() == block.getX() && placed.y() == block.getY() && placed.z() == block.getZ()) {
                    return live;
                }
            }
        }
        return null;
    }

    public Live liveByEntity(Entity entity) {
        if (entity == null) {
            return null;
        }
        String id =
                entity.getPersistentDataContainer()
                        .get(new org.bukkit.NamespacedKey(plugin, "slot_machine"), org.bukkit.persistence.PersistentDataType.STRING);
        if (id == null) {
            return null;
        }
        try {
            return byId.get(UUID.fromString(id));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public Live liveByPlayer(Player player) {
        UUID machineId = occupantToMachine.get(player.getUniqueId());
        return machineId == null ? null : byId.get(machineId);
    }

    public int machineCount() {
        return byId.size();
    }

    /** Occupant first; if GSit sat them without occupy, resolve from the seat under them. */
    public Live liveForSeated(Player player) {
        Live occupied = liveByPlayer(player);
        if (occupied != null) {
            return occupied;
        }
        if (!sitBridge.isSitting(player)) {
            return null;
        }
        Block feet = player.getLocation().getBlock();
        for (int dy = 0; dy >= -2; dy--) {
            Live found = liveByBlock(feet.getRelative(0, dy, 0));
            if (found != null) {
                return found;
            }
        }
        Location loc = player.getLocation();
        Live closest = null;
        double best = 2.6 * 2.6;
        for (Live candidate : byId.values()) {
            Block seat = candidate.seatBlock();
            if (seat == null || loc.getWorld() == null || !seat.getWorld().equals(loc.getWorld())) {
                continue;
            }
            double distance = seat.getLocation().add(0.5, 0.5, 0.5).distanceSquared(loc);
            if (distance < best) {
                best = distance;
                closest = candidate;
            }
        }
        return closest;
    }

    public boolean handleRightClick(Player player, Live live, boolean spinIfSeated) {
        if (live == null) {
            return false;
        }
        if (live.occupant == null || !live.occupant.equals(player.getUniqueId())) {
            return trySit(player, live);
        }
        if (!spinIfSeated) {
            return true;
        }
        if (System.currentTimeMillis() - live.sitAtMs < 400L) {
            return true;
        }
        requestSpin(player, live);
        return true;
    }

    public boolean handleLeftClick(Player player, Live live) {
        if (live == null) {
            return false;
        }
        if (live.occupant == null || !live.occupant.equals(player.getUniqueId())) {
            if (!claimIfSeated(player, live)) {
                return false;
            }
        }
        if (live.spinning) {
            return true;
        }
        long now = System.currentTimeMillis();
        Long last = lastBetChangeMs.get(player.getUniqueId());
        if (last != null && now - last < 150L) {
            return true;
        }
        lastBetChangeMs.put(player.getUniqueId(), now);
        int dir = player.isSneaking() ? -1 : 1;
        long[] presets = SlotBets.presets(plugin.getConfig());
        int next =
                SlotBets.cycle(
                        betIndexByPlayer.getOrDefault(player.getUniqueId(), 0), dir, presets.length);
        betIndexByPlayer.put(player.getUniqueId(), next);
        SlotFx.betChange(player, live.visuals.center());
        paintStatus(live, player, presets[next]);
        pushOddsHud(player);
        ActionBarOutbox.show("FuguGacha", player,
                Component.text(
                        "賭け金 " + BlackjackMath.formatMinor(presets[next], slotService.scale()),
                        NamedTextColor.GOLD));
        return true;
    }

    public boolean trySit(Player player, Live live) {
        if (live.occupant != null && !live.occupant.equals(player.getUniqueId())) {
            Player other = Bukkit.getPlayer(live.occupant);
            player.sendMessage("§cこの台は " + (other == null ? "使用中" : other.getName()) + " が座っています");
            return true;
        }
        if (live.spinning && live.spinner != null && !live.spinner.equals(player.getUniqueId())) {
            player.sendMessage("§cスピンの精算中です");
            return true;
        }
        Block seat = live.seatBlock();
        if (seat == null) {
            return true;
        }
        float yaw = SlotMachineLayout.yawOf(live.facing());
        if (!sitBridge.sit(player, seat, yaw)) {
            player.sendMessage("§c座れませんでした");
            return true;
        }
        occupy(player, live);
        return true;
    }

    private boolean claimIfSeated(Player player, Live live) {
        if (live.occupant != null && !live.occupant.equals(player.getUniqueId())) {
            return false;
        }
        if (!sitBridge.isSitting(player) && liveByPlayer(player) != live) {
            return false;
        }
        occupy(player, live);
        return player.getUniqueId().equals(live.occupant);
    }

    public void occupy(Player player, Live live) {
        if (player.getUniqueId().equals(live.occupant)) {
            pushOddsHud(player);
            return;
        }
        live.occupant = player.getUniqueId();
        live.sitAtMs = System.currentTimeMillis();
        occupantToMachine.put(player.getUniqueId(), live.record.id());
        long[] presets = SlotBets.presets(plugin.getConfig());
        int index =
                betIndexByPlayer.computeIfAbsent(
                        player.getUniqueId(),
                        id -> SlotBets.indexOf(presets, slotService.defaultStakeMinor()));
        if (index >= presets.length) {
            index = 0;
            betIndexByPlayer.put(player.getUniqueId(), 0);
        }
        paintStatus(live, player, presets[index]);
        pushOddsHud(player);
        SlotFx.sitWelcome(player, live.visuals.center());
        player.sendMessage("§6椅子に座った。§e右クリックでスピン §7/ §e左クリックかFで賭け金変更 §7/ §eスニークで離席");
        player.sendMessage("§7確率は画面の左（Companion HUD）");
    }

    public void vacate(Player player) {
        UUID machineId = occupantToMachine.remove(player.getUniqueId());
        if (machineId == null) {
            return;
        }
        Live live = byId.get(machineId);
        if (live != null && player.getUniqueId().equals(live.occupant)) {
            live.occupant = null;
            if (!live.spinning) {
                live.visuals.setStatus(Component.text("座ってプレイ", NamedTextColor.YELLOW));
            }
        }
        sitBridge.stand(player);
        companionHud.hide(player);
    }

    public void onQuit(Player player) {
        vacate(player);
        sitBridge.onQuit(player.getUniqueId());
        slotService.settle(player.getUniqueId());
    }

    public void onGSit(Block seatBlock, Player player, boolean sittingDown) {
        Live live = liveByBlock(seatBlock);
        if (live == null) {
            return;
        }
        if (sittingDown) {
            if (live.occupant != null && !live.occupant.equals(player.getUniqueId())) {
                return;
            }
            occupy(player, live);
        } else if (player.getUniqueId().equals(live.occupant)) {
            occupantToMachine.remove(player.getUniqueId());
            live.occupant = null;
            if (!live.spinning) {
                live.visuals.setStatus(Component.text("座ってプレイ", NamedTextColor.YELLOW));
            }
            companionHud.hide(player);
        }
    }

    void requestSpin(Player player, Live live) {
        long[] presets = SlotBets.presets(plugin.getConfig());
        int index = betIndexByPlayer.getOrDefault(player.getUniqueId(), 0);
        if (index < 0 || index >= presets.length) {
            index = 0;
        }
        launchSpin(player, live, presets[index]);
    }

    boolean spinTypedAmount(Player player, String amountText) {
        Live live = liveByPlayer(player);
        if (live == null) {
            return false;
        }
        final long stake;
        try {
            stake = BlackjackMath.majorToMinor(amountText, slotService.scale());
        } catch (RuntimeException ex) {
            player.sendMessage("金額が不正: " + amountText);
            return true;
        }
        launchSpin(player, live, stake);
        return true;
    }

    private void launchSpin(Player player, Live live, long stake) {
        if (live.spinning || slotService.isSpinning(player.getUniqueId())) {
            player.sendMessage("§7まだ回っています…");
            return;
        }
        live.spinning = true;
        live.spinner = player.getUniqueId();
        slotService.spinWithShow(
                player,
                stake,
                new SlotService.SpinShow() {
                    @Override
                    public void show(
                            org.bukkit.entity.Player p, SlotMath.SpinResult result, Runnable done) {
                        // Placeholder animation only (B-248): finale FX waits for onSettled.
                        live.visuals.playSpin(
                                p,
                                result,
                                () -> {
                                    live.spinning = false;
                                    live.spinner = null;
                                    done.run();
                                });
                    }

                    @Override
                    public void onSettled(
                            org.bukkit.entity.Player p, SlotMath.SpinResult result) {
                        try {
                            if (result.coinWin()) {
                                SlotFx.win(plugin, p, live.visuals.center(), result);
                            }
                            if (result.hasTicketBonus()) {
                                SlotFx.ticketBonus(plugin, p, live.visuals.center(), result);
                            }
                            paintStatus(live, p, stake);
                        } catch (RuntimeException ex) {
                            plugin.getLogger()
                                    .warning("slot settle fx failed: " + ex.getMessage());
                        }
                    }
                },
                () -> {
                    live.spinning = false;
                    live.spinner = null;
                },
                true);
    }

    private void paintOccupants() {
        for (Live live : byId.values()) {
            if (live.occupant == null || live.spinning) {
                continue;
            }
            Player player = Bukkit.getPlayer(live.occupant);
            if (player == null || !player.isOnline()) {
                live.occupant = null;
                continue;
            }
            long[] presets = SlotBets.presets(plugin.getConfig());
            int index = betIndexByPlayer.getOrDefault(player.getUniqueId(), 0);
            long stake = presets[Math.min(index, presets.length - 1)];
            ActionBarOutbox.show("FuguGacha", player,
                    Component.text("✦ 右クリック:スピン  左クリック:賭け金  ", NamedTextColor.YELLOW)
                            .append(
                                    Component.text(
                                            BlackjackMath.formatMinor(stake, slotService.scale()),
                                            NamedTextColor.GOLD,
                                            TextDecoration.BOLD)));
        }
    }

    private void paintStatus(Live live, Player player, long stakeMinor) {
        live.visuals.setStatus(
                Component.text(
                        player.getName()
                                + "  "
                                + BlackjackMath.formatMinor(stakeMinor, slotService.scale()),
                        NamedTextColor.YELLOW));
    }

    private Live nearest(Player player, double range) {
        Live best = null;
        double bestDist = range * range;
        Location from = player.getLocation();
        for (Live live : byId.values()) {
            Location at = live.machineMin();
            if (at == null || at.getWorld() != from.getWorld()) {
                continue;
            }
            double dist = at.distanceSquared(from);
            if (dist < bestDist) {
                bestDist = dist;
                best = live;
            }
        }
        return best;
    }

    private boolean spawnLive(SlotMachineStore.Record record) {
        World world = SlotMachineStore.resolveWorld(record);
        if (world == null) {
            plugin.getLogger().warning("slot place: world not loaded for " + record.id());
            return false;
        }
        SlotMachineStore.Record repaired = repairCabinet(record);
        Block seat = world.getBlockAt(repaired.seatX(), repaired.seatY(), repaired.seatZ());
        Location machineMin = seat.getRelative(SlotMachineStore.facingOf(repaired)).getLocation();
        try {
            SlotMachineVisuals visuals =
                    new SlotMachineVisuals(plugin, repaired.id(), machineMin, SlotMachineStore.facingOf(repaired));
            visuals.spawn();
            byId.put(repaired.id(), new Live(repaired, visuals));
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "slot visuals spawn failed", ex);
            return false;
        }
    }

    private SlotMachineStore.Record repairCabinet(SlotMachineStore.Record record) {
        World world = SlotMachineStore.resolveWorld(record);
        if (world == null) {
            return record;
        }
        BlockFace facing = SlotMachineStore.facingOf(record);
        Block seat = world.getBlockAt(record.seatX(), record.seatY(), record.seatZ());
        applySeatStairs(seat, facing);
        Block screen = seat.getRelative(facing).getRelative(BlockFace.UP);
        if (screen.getType() == Material.REDSTONE_LAMP) {
            screen.setType(Material.AIR, false);
        }
        List<SlotMachineStore.PlacedBlock> kept = new ArrayList<>();
        boolean droppedLamp = false;
        for (SlotMachineStore.PlacedBlock placed : record.blocks()) {
            if (Material.REDSTONE_LAMP.name().equals(placed.material())) {
                Block block = world.getBlockAt(placed.x(), placed.y(), placed.z());
                if (block.getType() == Material.REDSTONE_LAMP) {
                    block.setType(Material.AIR, false);
                }
                droppedLamp = true;
                continue;
            }
            kept.add(placed);
        }
        if (!droppedLamp) {
            return record;
        }
        SlotMachineStore.Record updated =
                new SlotMachineStore.Record(
                        record.id(),
                        record.worldId(),
                        record.worldName(),
                        record.seatX(),
                        record.seatY(),
                        record.seatZ(),
                        record.facing(),
                        List.copyOf(kept));
        store.put(updated);
        return updated;
    }

    static void applySeatStairs(Block seat, BlockFace machineFacing) {
        if (seat.getType() != Material.DARK_OAK_STAIRS) {
            seat.setType(Material.DARK_OAK_STAIRS, false);
        }
        if (seat.getBlockData() instanceof Stairs stairs) {
            stairs.setFacing(SlotMachineLayout.seatFacing(machineFacing));
            stairs.setHalf(Bisected.Half.BOTTOM);
            stairs.setShape(Stairs.Shape.STRAIGHT);
            seat.setBlockData(stairs, false);
        }
    }

    private void remove(Live live) {
        if (live.occupant != null) {
            Player occupant = Bukkit.getPlayer(live.occupant);
            if (occupant != null) {
                vacate(occupant);
            }
        }
        live.visuals.despawn();
        World world = live.world();
        if (world != null) {
            for (SlotMachineStore.PlacedBlock placed : live.record.blocks()) {
                Block block = world.getBlockAt(placed.x(), placed.y(), placed.z());
                Material expected = SlotMachineStore.materialOf(placed);
                if (block.getType() == expected) {
                    block.setType(Material.AIR, false);
                }
            }
        }
        byId.remove(live.record.id());
        store.remove(live.record.id());
    }

    private void pushOddsHud(Player player) {
        companionHud.show(player, currentStakeMinor(player), slotService.scale());
    }

    private long currentStakeMinor(Player player) {
        long[] presets = SlotBets.presets(plugin.getConfig());
        int index = betIndexByPlayer.getOrDefault(player.getUniqueId(), 0);
        if (index < 0 || index >= presets.length) {
            return presets.length == 0 ? SlotStakeOdds.REFERENCE_STAKE_MINOR : presets[0];
        }
        return presets[index];
    }

    private static SlotMachineStore.PlacedBlock blockOf(Block block) {
        return new SlotMachineStore.PlacedBlock(block.getX(), block.getY(), block.getZ(), block.getType().name());
    }

    private void bindGSitEvents() {
        if (!sitBridge.gsitPresent()) {
            return;
        }
        Listener dummy = new Listener() {};
        bindGSit("dev.geco.gsit.api.event.EntitySitEvent", dummy, true);
        bindGSit("dev.geco.gsit.api.event.EntityStopSitEvent", dummy, false);
    }

    @SuppressWarnings("unchecked")
    private void bindGSit(String className, Listener dummy, boolean sittingDown) {
        try {
            Class<? extends Event> type = (Class<? extends Event>) Class.forName(className);
            plugin.getServer()
                    .getPluginManager()
                    .registerEvent(
                            type,
                            dummy,
                            EventPriority.MONITOR,
                            (listener, event) -> handleGSitEvent(event, sittingDown),
                            plugin,
                            true);
        } catch (ClassNotFoundException ignored) {
            plugin.getLogger().info("Slot: GSit event " + className + " not found");
        }
    }

    private void handleGSitEvent(Event event, boolean sittingDown) {
        try {
            Object seat = event.getClass().getMethod("getSeat").invoke(event);
            Object entity = seat.getClass().getMethod("getEntity").invoke(seat);
            Object block = seat.getClass().getMethod("getBlock").invoke(seat);
            if (entity instanceof Player player && block instanceof Block seatBlock) {
                onGSit(seatBlock, player, sittingDown);
            }
        } catch (ReflectiveOperationException ignored) {
            // GSit API drift — sit still works via our click path
        }
    }
}
