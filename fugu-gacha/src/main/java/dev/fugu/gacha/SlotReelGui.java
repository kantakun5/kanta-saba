package dev.fugu.gacha;

import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** 3-reel slot GUI — result fixed server-side first; animation is presentation only. */
public final class SlotReelGui {
    public static final Component TITLE =
            Component.text("スロット", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final int SLOT_REEL_1 = 11;
    static final int SLOT_REEL_2 = 13;
    static final int SLOT_REEL_3 = 15;

    private final JavaPlugin plugin;

    public SlotReelGui(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player, SlotMath.SpinResult result, Runnable onComplete) {
        Holder holder = new Holder(player.getUniqueId(), onComplete);
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        holder.phase = Phase.SPINNING;
        fillSpinning(inv);
        player.openInventory(inv);
        startStaggeredReveal(player, holder, result);
    }

    private void startStaggeredReveal(Player player, Holder holder, SlotMath.SpinResult result) {
        AtomicInteger tick = new AtomicInteger();
        boolean peka = result.peka();
        int reel1Stop = peka ? 36 : 12;
        int reel2Stop = peka ? 64 : 26;
        int reel3Stop = peka ? 96 : 36;
        int pulse = peka ? 3 : 2;
        BukkitTask task =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    if (holder.phase != Phase.SPINNING) {
                                        cancelTasks(holder);
                                        return;
                                    }
                                    try {
                                        int t = tick.getAndIncrement();
                                        if (t % pulse == 0) {
                                            if (!holder.reel1Stopped) {
                                                holder.inventory.setItem(
                                                        SLOT_REEL_1, spinItem(pekaSpinSymbol(result, t)));
                                            }
                                            if (!holder.reel2Stopped) {
                                                holder.inventory.setItem(
                                                        SLOT_REEL_2, spinItem(pekaSpinSymbol(result, t + 1)));
                                            }
                                            if (!holder.reel3Stopped) {
                                                holder.inventory.setItem(
                                                        SLOT_REEL_3, spinItem(pekaSpinSymbol(result, t + 2)));
                                            }
                                            if (player.isOnline()) {
                                                GachaFx.tickSpin(player);
                                            }
                                        }
                                        if (peka && t == 4 && player.isOnline()) {
                                            player.playSound(
                                                    player.getLocation(),
                                                    Sound.BLOCK_AMETHYST_BLOCK_RESONATE,
                                                    0.5f,
                                                    1.7f);
                                            player.playSound(
                                                    player.getLocation(),
                                                    Sound.BLOCK_NOTE_BLOCK_CHIME,
                                                    0.35f,
                                                    1.5f);
                                        }
                                        if (t == reel1Stop && !holder.reel1Stopped) {
                                            holder.reel1Stopped = true;
                                            paintReel(holder.inventory, SLOT_REEL_1, result, 0);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 0);
                                            }
                                        }
                                        if (t == reel2Stop && !holder.reel2Stopped) {
                                            holder.reel2Stopped = true;
                                            paintReel(holder.inventory, SLOT_REEL_2, result, 1);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 1);
                                            }
                                        }
                                        if (t == reel3Stop || t > reel3Stop + 20) {
                                            holder.reel3Stopped = true;
                                            paintReel(holder.inventory, SLOT_REEL_3, result, 2);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 2);
                                            }
                                            finishReveal(player, holder, result);
                                            cancelTasks(holder);
                                        }
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .warning("slot reel tick failed: " + ex.getMessage());
                                        finishReveal(player, holder, result);
                                        cancelTasks(holder);
                                    }
                                },
                                0L,
                                1L);
        holder.spinTask = task;
    }

    private void finishReveal(Player player, Holder holder, SlotMath.SpinResult result) {
        holder.phase = Phase.REVEALED;
        holder.inventory.setItem(
                4,
                labeled(
                        result.coinWin() ? Material.GOLD_INGOT : Material.GRAY_DYE,
                        result.coinWin() ? "当たり!" : (result.hasTicketBonus() ? "おまけ" : "はずれ"),
                        result.coinWin() ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                        result.visualLine(),
                        result.coinWin()
                                ? "配当 ×" + result.profitMultiplier()
                                : result.hasTicketBonus() ? "おまけチケット×" + SlotMath.TICKET_PAYOUT : "賭け金没収"));
        if (holder.onComplete != null) {
            holder.onComplete.run();
            holder.onComplete = null;
        }
    }

    private static void paintReel(Inventory inv, int slot, SlotMath.SpinResult result, int index) {
        inv.setItem(slot, SlotMachineVisuals.reelItem(result, index, true));
    }

    private static void fillSpinning(Inventory inv) {
        inv.clear();
        inv.setItem(SLOT_REEL_1, spinItem(SlotMath.Symbol.APPLE));
        inv.setItem(SLOT_REEL_2, spinItem(SlotMath.Symbol.BELL));
        inv.setItem(SLOT_REEL_3, spinItem(SlotMath.Symbol.TOTEM));
    }

    private static SlotMath.Symbol randomSymbol() {
        SlotMath.Symbol[] values = SlotMath.Symbol.values();
        return values[ThreadLocalRandom.current().nextInt(values.length)];
    }

    private static SlotMath.Symbol pekaSpinSymbol(SlotMath.SpinResult result, int tick) {
        if (!result.peka()) {
            return randomSymbol();
        }
        if (tick % 3 == 0) {
            return SlotMath.Symbol.TOTEM;
        }
        if (tick % 5 == 0) {
            return SlotMath.Symbol.GOLD;
        }
        return randomSymbol();
    }

    private static ItemStack spinItem(SlotMath.Symbol symbol) {
        if (ThreadLocalRandom.current().nextInt(4) == 0) {
            return SlotMachineVisuals.ticketItem(
                    SlotMath.randomChestTicket(ThreadLocalRandom.current()), false);
        }
        return SlotMachineVisuals.symbolItem(symbol, false);
    }

    private static ItemStack labeled(Material material, String name, NamedTextColor color, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.BOLD, true));
        if (lore.length > 0) {
            meta.lore(
                    Arrays.stream(lore)
                            .map(
                                    line ->
                                            Component.text(line, NamedTextColor.GRAY)
                                                    .decoration(TextDecoration.ITALIC, false))
                            .toList());
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private static void cancelTasks(Holder holder) {
        if (holder.spinTask != null) {
            holder.spinTask.cancel();
            holder.spinTask = null;
        }
    }

    enum Phase {
        SPINNING,
        REVEALED
    }

    public static final class Holder implements InventoryHolder {
        final java.util.UUID playerId;
        Inventory inventory;
        Phase phase = Phase.SPINNING;
        BukkitTask spinTask;
        Runnable onComplete;
        boolean reel1Stopped;
        boolean reel2Stopped;
        boolean reel3Stopped;

        Holder(java.util.UUID playerId, Runnable onComplete) {
            this.playerId = playerId;
            this.onComplete = onComplete;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
