package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/** Display-entity cabinet + 3 spinning reels. Result is already fixed server-side. */
public final class SlotMachineVisuals {
    private final JavaPlugin plugin;
    private final NamespacedKey idKey;
    private final NamespacedKey partKey;
    private final UUID machineId;
    private final Location machineMin;
    private final BlockFace facing;
    private final List<Entity> spawned = new ArrayList<>();
    private final ItemDisplay[] reels = new ItemDisplay[3];
    private TextDisplay status;
    private Interaction hitbox;
    private BukkitTask spinTask;
    private boolean spinning;
    private SlotMath.SpinResult heldResult;

    public SlotMachineVisuals(
            JavaPlugin plugin, UUID machineId, Location machineMin, BlockFace facing) {
        this.plugin = plugin;
        this.machineId = machineId;
        this.machineMin = machineMin.clone();
        this.facing = facing;
        this.idKey = new NamespacedKey(plugin, "slot_machine");
        this.partKey = new NamespacedKey(plugin, "slot_part");
    }

    public Location center() {
        return SlotMachineLayout.at(machineMin, facing, 0, 1.2, 0);
    }

    public Location[] reelLocations() {
        Location[] out = new Location[3];
        for (int i = 0; i < 3; i++) {
            out[i] = SlotMachineLayout.at(machineMin, facing, SlotMachineLayout.reelRight(i), 1.32, 0.08);
        }
        return out;
    }

    public Interaction hitbox() {
        return hitbox;
    }

    public boolean spinning() {
        return spinning;
    }

    public void spawn() {
        despawn();
        World world = machineMin.getWorld();
        if (world == null) {
            return;
        }
        spawnBody(Material.BLACK_CONCRETE, 0, 1.08, 0.42, 1.9f, 2.2f, 0.14f, false);
        spawnBody(Material.GOLD_BLOCK, -0.92, 1.05, 0.12, 0.22f, 2.15f, 0.22f, true);
        spawnBody(Material.GOLD_BLOCK, 0.92, 1.05, 0.12, 0.22f, 2.15f, 0.22f, true);
        spawnBody(Material.REDSTONE_LAMP, 0, 2.18, 0.08, 1.95f, 0.28f, 0.55f, true);
        spawnBody(Material.POLISHED_BLACKSTONE, 0, 0.14, 0.02, 1.95f, 0.28f, 0.72f, false);
        spawnBody(Material.DARK_OAK_PLANKS, 0, 0.52, -0.08, 1.55f, 0.1f, 0.38f, false);
        spawnBody(Material.GLASS, 0, 1.32, -0.22, 1.4f, 0.9f, 0.04f, false);
        spawnBody(Material.SEA_LANTERN, -0.92, 1.9, -0.08, 0.2f, 0.2f, 0.2f, true);
        spawnBody(Material.SEA_LANTERN, 0.92, 1.9, -0.08, 0.2f, 0.2f, 0.2f, true);
        spawnBody(Material.GOLD_BLOCK, 0, 2.45, 0.08, 0.38f, 0.22f, 0.38f, true);

        for (int i = 0; i < 3; i++) {
            final int reelIndex = i;
            Location at = SlotMachineLayout.at(machineMin, facing, SlotMachineLayout.reelRight(i), 1.32, 0.08);
            SlotMath.Symbol symbol = SlotMath.Symbol.values()[i % SlotMath.Symbol.values().length];
            ItemDisplay reel =
                    world.spawn(
                            at,
                            ItemDisplay.class,
                            display -> {
                                tag(display, "reel" + reelIndex);
                                display.setItemStack(symbolItem(symbol, false));
                                display.setBillboard(Display.Billboard.CENTER);
                                display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GUI);
                                display.setViewRange(SlotMachineLayout.VIEW_RANGE);
                                display.setPersistent(false);
                                display.setInvulnerable(true);
                                display.setGravity(false);
                                display.setShadowRadius(0f);
                                display.setBrightness(new Display.Brightness(15, 15));
                                display.setTransformation(itemScale(0.55f));
                            });
            reels[i] = reel;
            spawned.add(reel);
        }
        paintHeldReels();

        Location titleAt = SlotMachineLayout.at(machineMin, facing, 0, 2.22, -0.12);
        TextDisplay title =
                world.spawn(
                        titleAt,
                        TextDisplay.class,
                        display -> {
                            tag(display, "title");
                            display.text(
                                    Component.text("✦ スロット ✦", NamedTextColor.GOLD, TextDecoration.BOLD));
                            display.setBillboard(Display.Billboard.CENTER);
                            display.setAlignment(TextDisplay.TextAlignment.CENTER);
                            display.setViewRange(SlotMachineLayout.VIEW_RANGE);
                            display.setPersistent(false);
                            display.setInvulnerable(true);
                            display.setSeeThrough(true);
                            display.setDefaultBackground(false);
                            display.setBackgroundColor(Color.fromARGB(140, 20, 8, 0));
                            display.setShadowed(true);
                            display.setLineWidth(140);
                            display.setTransformation(itemScale(1.05f));
                        });
        spawned.add(title);

        Location statusAt = SlotMachineLayout.at(machineMin, facing, 0, 0.72, -0.18);
        status =
                world.spawn(
                        statusAt,
                        TextDisplay.class,
                        display -> {
                            tag(display, "status");
                            display.text(Component.text("座ってプレイ", NamedTextColor.YELLOW));
                            display.setBillboard(Display.Billboard.CENTER);
                            display.setAlignment(TextDisplay.TextAlignment.CENTER);
                            display.setViewRange(SlotMachineLayout.VIEW_RANGE);
                            display.setPersistent(false);
                            display.setInvulnerable(true);
                            display.setSeeThrough(true);
                            display.setDefaultBackground(false);
                            display.setBackgroundColor(Color.fromARGB(120, 0, 0, 0));
                            display.setShadowed(true);
                            display.setLineWidth(160);
                            display.setTransformation(itemScale(0.85f));
                        });
        spawned.add(status);

        Location hitAt = SlotMachineLayout.at(machineMin, facing, 0, 1.0, -0.28);
        hitbox =
                world.spawn(
                        hitAt,
                        Interaction.class,
                        interaction -> {
                            tag(interaction, "hit");
                            interaction.setInteractionWidth(1.7f);
                            interaction.setInteractionHeight(2.05f);
                            interaction.setResponsive(true);
                            interaction.setPersistent(false);
                            interaction.setInvulnerable(true);
                        });
        spawned.add(hitbox);
    }

    public void setStatus(Component text) {
        if (status != null && status.isValid()) {
            status.text(text);
        }
    }

    public void tickIdle(long tick) {
        if (spinning) {
            return;
        }
        SlotFx.idle(center(), tick);
        if (tick % 6 == 0) {
            pulseGlow(tick);
        }
    }

    public void playSpin(Player player, SlotMath.SpinResult result, Runnable onComplete) {
        cancelSpin();
        spinning = true;
        AtomicBoolean finished = new AtomicBoolean();
        Runnable finishOnce =
                () -> {
                    if (!finished.compareAndSet(false, true)) {
                        return;
                    }
                    try {
                        applySpinResult(player, result);
                    } catch (RuntimeException ex) {
                        plugin.getLogger().warning("slot finish visuals failed: " + ex.getMessage());
                    } finally {
                        cancelSpin();
                        spinning = false;
                        if (onComplete != null) {
                            onComplete.run();
                        }
                    }
                };
        try {
            SlotFx.spinStart(player, center());
            setStatus(Component.text("✦ SPIN ✦", NamedTextColor.AQUA, TextDecoration.BOLD));
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("slot spin start fx failed: " + ex.getMessage());
        }
        AtomicInteger tick = new AtomicInteger();
        boolean[] stopped = new boolean[3];
        Location[] reelLocs = reelLocations();
        boolean peka = result.peka();
        final int reel1Stop = peka ? 52 : 16;
        final int reel2Stop = peka ? 96 : 30;
        final int reel3Stop = peka ? 148 : 46;
        final int flashAt = peka ? 8 : -1;
        spinTask =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    int t = tick.getAndIncrement();
                                    try {
                                        if (peka && t == flashAt) {
                                            flashCabinet();
                                        }
                                        if (peka) {
                                            SlotFx.spinTick(reelLocs, t, true);
                                            for (int i = 0; i < 3; i++) {
                                                if (!stopped[i]) {
                                                    SlotFx.pekaTick(reelLocs[i], t);
                                                }
                                            }
                                        } else {
                                            SlotFx.spinTick(reelLocs, t, false);
                                        }
                                        boolean flip = !peka || t % 2 == 0;
                                        if (flip) {
                                            for (int i = 0; i < 3; i++) {
                                                if (!stopped[i] && reels[i] != null && reels[i].isValid()) {
                                                    reels[i].setItemStack(spinningItem(result, t, i));
                                                    punch(
                                                            reels[i],
                                                            peka
                                                                    ? 0.58f + (t % 4) * 0.04f
                                                                    : 0.62f + (t % 2) * 0.06f);
                                                }
                                            }
                                        }
                                        if (t == reel1Stop && !stopped[0]) {
                                            stopReel(0, result, stopped);
                                        }
                                        if (t == reel2Stop && !stopped[1]) {
                                            stopReel(1, result, stopped);
                                        }
                                        if (t >= reel3Stop) {
                                            if (!stopped[2]) {
                                                stopReel(2, result, stopped);
                                            }
                                            finishOnce.run();
                                        }
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .warning("slot spin tick failed t=" + t + ": " + ex.getMessage());
                                    }
                                },
                                0L,
                                1L);
    }

    private ItemStack spinningItem(SlotMath.SpinResult result, int tick, int reel) {
        if ((tick + reel) % 4 == 0) {
            return ticketItem(SlotMath.randomChestTicket(new Random(tick * 31L + reel)), true);
        }
        return symbolItem(spinningSymbol(result.peka(), tick, reel), true);
    }

    private SlotMath.Symbol spinningSymbol(boolean peka, int tick, int reel) {
        SlotMath.Symbol[] values = SlotMath.Symbol.values();
        if (peka) {
            if (tick % 4 == 0) {
                return SlotMath.Symbol.TOTEM;
            }
            if (tick % 5 == 0) {
                return SlotMath.Symbol.GOLD;
            }
            return values[(tick / 2 + reel * 2) % values.length];
        }
        return values[(tick + reel * 2) % values.length];
    }

    private void flashCabinet() {
        for (Entity entity : spawned) {
            if (entity instanceof BlockDisplay display && display.isValid()) {
                display.setGlowing(true);
                display.setGlowColorOverride(Color.fromRGB(255, 245, 160));
            }
        }
        SlotFx.pekaFlash(center());
        plugin.getServer().getScheduler().runTaskLater(plugin, this::restoreCabinetGlow, 8L);
    }

    private void restoreCabinetGlow() {
        for (Entity entity : spawned) {
            if (!(entity instanceof BlockDisplay display) || !display.isValid()) {
                continue;
            }
            Material material = display.getBlock().getMaterial();
            boolean keep =
                    material == Material.GOLD_BLOCK
                            || material == Material.SEA_LANTERN
                            || material == Material.REDSTONE_LAMP;
            display.setGlowing(keep);
            if (keep) {
                display.setGlowColorOverride(Color.fromRGB(255, 200, 40));
            }
        }
    }

    public void despawn() {
        cancelSpin();
        spinning = false;
        for (Entity entity : spawned) {
            if (entity != null && entity.isValid()) {
                entity.remove();
            }
        }
        spawned.clear();
        status = null;
        hitbox = null;
        reels[0] = reels[1] = reels[2] = null;
        removeOrphans();
    }

    private void applySpinResult(Player player, SlotMath.SpinResult result) {
        heldResult = result;
        paintHeldReels();
        if (result.hasTicketBonus() && result.coinWin()) {
            setStatus(
                    Component.text("当たり ×" + result.profitMultiplier() + "  おまけチケット", NamedTextColor.GOLD)
                            .decorate(TextDecoration.BOLD));
            glowReels(SlotFx.color(result.bestTicket()));
        } else if (result.hasTicketBonus()) {
            setStatus(
                    Component.text("おまけ " + result.ticketDisplayLine(), NamedTextColor.YELLOW)
                            .decorate(TextDecoration.BOLD));
            glowReels(SlotFx.color(result.bestTicket()));
        } else if (result.coinWin()) {
            setStatus(
                    Component.text("当たり ×" + result.profitMultiplier(), NamedTextColor.GOLD)
                            .decorate(TextDecoration.BOLD));
            glowReels(SlotFx.color(result.reels()[0]));
        } else {
            setStatus(Component.text(result.visualLine(), NamedTextColor.GRAY));
            SlotFx.lose(player, center());
        }
    }

    private void paintHeldReels() {
        if (heldResult == null || heldResult.reels() == null) {
            return;
        }
        for (int i = 0; i < 3; i++) {
            if (reels[i] != null && reels[i].isValid()) {
                reels[i].setItemStack(
                        reelItem(
                                heldResult,
                                i,
                                heldResult.coinWin()
                                        || heldResult.hasTicketBonus()
                                        || heldResult.showsTicket(i)));
            }
        }
    }

    private void glowReels(Color color) {
        for (ItemDisplay reel : reels) {
            if (reel != null && reel.isValid()) {
                reel.setGlowing(true);
                reel.setGlowColorOverride(color);
                punch(reel, 0.85f);
            }
        }
    }

    private void stopReel(int index, SlotMath.SpinResult result, boolean[] stopped) {
        stopped[index] = true;
        if (reels[index] != null && reels[index].isValid()) {
            reels[index].setItemStack(reelItem(result, index, true));
            punch(reels[index], 0.78f);
            reels[index].setGlowing(true);
            reels[index].setGlowColorOverride(
                    result.showsTicket(index)
                            ? SlotFx.color(result.ticketFace(index))
                            : SlotFx.color(result.reels()[index]));
        }
        SlotFx.reelStop(reelLocations()[index], result, index);
    }

    private void pulseGlow(long tick) {
        Color color = Color.fromRGB(255, 180 + (int) (40 * Math.sin(tick * 0.2)), 40);
        for (Entity entity : spawned) {
            if (entity instanceof BlockDisplay display && display.isGlowing()) {
                display.setGlowColorOverride(color);
            }
        }
    }

    private void spawnBody(
            Material material,
            double right,
            double up,
            double forward,
            float sx,
            float sy,
            float sz,
            boolean glow) {
        World world = machineMin.getWorld();
        if (world == null) {
            return;
        }
        Location at = SlotMachineLayout.at(machineMin, facing, right, up, forward);
        BlockDisplay display =
                world.spawn(
                        at,
                        BlockDisplay.class,
                        d -> {
                            tag(d, "body");
                            d.setBlock(material.createBlockData());
                            d.setBillboard(Display.Billboard.FIXED);
                            d.setViewRange(SlotMachineLayout.VIEW_RANGE);
                            d.setPersistent(false);
                            d.setInvulnerable(true);
                            d.setGravity(false);
                            d.setShadowRadius(0f);
                            d.setShadowStrength(0f);
                            if (glow) {
                                d.setGlowing(true);
                                d.setGlowColorOverride(Color.fromRGB(255, 200, 40));
                                d.setBrightness(new Display.Brightness(15, 15));
                            }
                            d.setTransformation(
                                    new Transformation(
                                            new Vector3f(-sx / 2f, -sy / 2f, -sz / 2f),
                                            new AxisAngle4f(),
                                            new Vector3f(sx, sy, sz),
                                            new AxisAngle4f()));
                        });
        spawned.add(display);
    }

    private void tag(Entity entity, String part) {
        entity.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, machineId.toString());
        entity.getPersistentDataContainer().set(partKey, PersistentDataType.STRING, part);
        entity.addScoreboardTag(SlotMachineLayout.TAG);
    }

    private void punch(ItemDisplay display, float scale) {
        display.setInterpolationDelay(0);
        display.setInterpolationDuration(3);
        display.setTransformation(itemScale(scale));
    }

    private static Transformation itemScale(float scale) {
        return new Transformation(
                new Vector3f(0f, 0f, 0f),
                new AxisAngle4f(),
                new Vector3f(scale, scale, scale),
                new AxisAngle4f());
    }

    static ItemStack reelItem(SlotMath.SpinResult result, int index, boolean glint) {
        if (result != null && result.showsTicket(index)) {
            return ticketItem(result.ticketFace(index), glint);
        }
        return symbolItem(result.reels()[index], glint);
    }

    static ItemStack ticketItem(GachaTicketItems.Rarity rarity, boolean glint) {
        ItemStack stack =
                rarity == null
                        ? new ItemStack(Material.PAPER)
                        : GachaTicketItems.create(rarity, 1);
        ItemMeta meta = stack.getItemMeta();
        if (glint) {
            meta.setEnchantmentGlintOverride(true);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    static ItemStack symbolItem(SlotMath.Symbol symbol, boolean glint) {
        ItemStack stack = symbol.icon();
        ItemMeta meta = stack.getItemMeta();
        if (glint || symbol.pekaSymbol()) {
            meta.setEnchantmentGlintOverride(true);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private void cancelSpin() {
        if (spinTask != null) {
            spinTask.cancel();
            spinTask = null;
        }
    }

    private void removeOrphans() {
        World world = machineMin.getWorld();
        if (world == null) {
            return;
        }
        Location at = center();
        for (Entity entity : world.getNearbyEntities(at, 3.5, 3.5, 3.5)) {
            String tagged = entity.getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
            if (machineId.toString().equals(tagged)) {
                entity.remove();
            }
        }
    }
}
