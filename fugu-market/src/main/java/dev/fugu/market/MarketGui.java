package dev.fugu.market;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class MarketGui {
    static final int[] LIST_SLOTS = {10, 11, 12, 13, 14, 19, 20, 21, 22, 23};
    static final int LIST_MENU = 53;
    static final int DETAIL_ICON = 4;
    static final int BUY_10 = 9;
    static final int BUY_100 = 10;
    static final int BUY_1000 = 11;
    static final int BUY_10000 = 12;
    static final int SELL_10 = 14;
    static final int SELL_100 = 15;
    static final int SELL_1000 = 16;
    static final int SELL_10000 = 17;
    static final int BACK = 18;
    static final int BUY_CUSTOM = 19;
    static final int SELL_ALL = 22;
    static final int SELL_CUSTOM = 25;
    static final int CONFIRM_INFO = 11;
    static final int CONFIRM_YES = 13;
    static final int CONFIRM_NO = 15;

    record DetailOrder(MarketBook.Side side, long coins) {}

    private final MarketBroker broker;

    public MarketGui(MarketBroker broker) {
        this.broker = broker;
    }

    public void openList(Player player) {
        Holder holder = new Holder(View.LIST);
        Inventory inventory = Bukkit.createInventory(holder, 54, title(MarketTexts.listTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 54);
        long cap = profitCap(player);
        inventory.setItem(4, item(Material.BOOK, MarketTexts.listHint(), List.of(MarketTexts.help3(), MarketTexts.profitCapStatus(cap))));
        int i = 0;
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            if (i >= LIST_SLOTS.length) {
                break;
            }
            inventory.setItem(LIST_SLOTS[i], instrumentIcon(player, def, cap));
            i++;
        }
        inventory.setItem(
                LIST_MENU,
                item(Material.BARRIER, "/menu へ戻る", List.of("コマンドメニューを開きます")));
        player.openInventory(inventory);
    }

    public void openDetail(Player player, String instrumentId) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        MarketBook.Inst inst = broker.book().instrument(instrumentId);
        if (def == null || inst == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.UNKNOWN));
            return;
        }
        Holder holder = new Holder(View.DETAIL);
        holder.instrumentId = def.id();
        Inventory inventory = Bukkit.createInventory(holder, 27, title(def.name()));
        holder.inventory = inventory;
        fillFrame(inventory, 27);
        long cap = profitCap(player);
        long positionCostMinor = broker.book().positionCost(player.getUniqueId(), def.id());
        long allCoins = Math.max(0L, positionCostMinor / MarketMath.MINOR_PER_COIN);
        inventory.setItem(DETAIL_ICON, instrumentIcon(player, def, cap));
        inventory.setItem(BUY_10, item(Material.LIME_DYE, MarketTexts.buy(1_000L), List.of("左: 10 / Shift: 100")));
        inventory.setItem(BUY_100, item(Material.LIME_DYE, MarketTexts.buy(10_000L), List.of("左: 100 / Shift: 1,000")));
        inventory.setItem(BUY_1000, item(Material.LIME_CONCRETE, MarketTexts.buy(100_000L), List.of("左: 1,000 / Shift: 10,000")));
        inventory.setItem(BUY_10000, item(Material.EMERALD_BLOCK, MarketTexts.buy(1_000_000L), List.of("10,000 コイン分を買う")));
        inventory.setItem(SELL_10, item(Material.RED_DYE, MarketTexts.sell(1_000L), List.of("左: 10 / Shift: 100")));
        inventory.setItem(SELL_100, item(Material.RED_DYE, MarketTexts.sell(10_000L), List.of("左: 100 / Shift: 1,000")));
        inventory.setItem(SELL_1000, item(Material.RED_CONCRETE, MarketTexts.sell(100_000L), List.of("左: 1,000 / Shift: 10,000")));
        inventory.setItem(SELL_10000, item(Material.REDSTONE_BLOCK, MarketTexts.sell(1_000_000L), List.of("10,000 コイン分を売る")));
        inventory.setItem(BUY_CUSTOM, item(Material.OAK_SIGN, MarketTexts.buyCustom(), List.of("チャットに整数", "cancel で戻る")));
        inventory.setItem(
                SELL_ALL,
                item(
                        Material.GOLD_INGOT,
                        "全額売却",
                        allCoins > 0L
                                ? List.of("持ち分 " + MarketMath.formatMinor(positionCostMinor) + " を全額売却")
                                : List.of("現在の持ち分はありません")));
        inventory.setItem(SELL_CUSTOM, item(Material.OAK_SIGN, MarketTexts.sellCustom(), List.of("チャットに整数", "cancel で戻る")));
        inventory.setItem(BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
        player.openInventory(inventory);
    }

    public void openConfirm(Player player, String instrumentId, MarketBook.Side side, long coins) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        MarketBook.Inst inst = broker.book().instrument(instrumentId);
        if (def == null || inst == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.UNKNOWN));
            return;
        }
        long amountMinor;
        try {
            amountMinor = MarketMath.coinsToMinor(coins);
        } catch (ArithmeticException ex) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.AMOUNT));
            return;
        }
        long notional =
                side == MarketBook.Side.BUY
                        ? amountMinor
                        : previewProceeds(player, inst, amountMinor);
        long fee = notional <= 0 ? 0L : MarketMath.feeMinor(notional, broker.rules().feeBps());
        Holder holder = new Holder(View.CONFIRM);
        holder.instrumentId = def.id();
        holder.side = side;
        holder.coins = coins;
        holder.generation = inst.generation;
        Inventory inventory = Bukkit.createInventory(holder, 27, title(MarketTexts.confirmTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 27);
        String action =
                side == MarketBook.Side.BUY ? MarketTexts.confirmBuy(amountMinor) : MarketTexts.confirmSell(amountMinor);
        List<String> lore = new ArrayList<>();
        lore.add(MarketTexts.playPrice(MarketMath.unitMinor(broker.rules().baseUnitMinor(), inst.index)));
        lore.add(MarketTexts.feeLine(fee));
        lore.add(MarketTexts.feeDestination());
        if (side == MarketBook.Side.SELL) {
            lore.add(MarketTexts.profitCapStatus(profitCap(player)));
        }
        inventory.setItem(CONFIRM_INFO, item(Material.PAPER, action, lore));
        inventory.setItem(CONFIRM_YES, item(Material.LIME_WOOL, MarketTexts.confirmYes(), List.of()));
        inventory.setItem(CONFIRM_NO, item(Material.RED_WOOL, MarketTexts.confirmNo(), List.of()));
        player.openInventory(inventory);
    }

    private long previewProceeds(Player player, MarketBook.Inst inst, long amountMinor) {
        MarketBook.Pos pos = broker.book().positions.get(MarketBook.key(player.getUniqueId(), inst.id));
        if (pos == null || pos.costMinor < amountMinor || inst.index <= 0) {
            return 0L;
        }
        long unit = MarketMath.unitMinor(broker.rules().baseUnitMinor(), inst.index);
        try {
            return MarketMath.proceedsMinor(pos.costMinor, pos.unitsScaled, amountMinor, unit);
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    static DetailOrder resolveDetailOrder(int slot, boolean shiftClick, long positionCostMinor) {
        return switch (slot) {
            case BUY_10 -> new DetailOrder(MarketBook.Side.BUY, shiftClick ? 100L : 10L);
            case BUY_100 -> new DetailOrder(MarketBook.Side.BUY, shiftClick ? 1_000L : 100L);
            case BUY_1000 -> new DetailOrder(MarketBook.Side.BUY, shiftClick ? 10_000L : 1_000L);
            case BUY_10000 -> new DetailOrder(MarketBook.Side.BUY, 10_000L);
            case SELL_10 -> new DetailOrder(MarketBook.Side.SELL, shiftClick ? 100L : 10L);
            case SELL_100 -> new DetailOrder(MarketBook.Side.SELL, shiftClick ? 1_000L : 100L);
            case SELL_1000 -> new DetailOrder(MarketBook.Side.SELL, shiftClick ? 10_000L : 1_000L);
            case SELL_10000 -> new DetailOrder(MarketBook.Side.SELL, 10_000L);
            case SELL_ALL -> {
                long coins = Math.max(0L, positionCostMinor / MarketMath.MINOR_PER_COIN);
                yield coins > 0L ? new DetailOrder(MarketBook.Side.SELL, coins) : null;
            }
            default -> null;
        };
    }

    private long profitCap(Player player) {
        return broker.profitCapMinor(player.getUniqueId(), System.currentTimeMillis());
    }

    private ItemStack instrumentIcon(Player player, MarketCatalog.Def def, long profitCapMinor) {
        MarketBook.Inst inst = broker.book().instrument(def.id());
        List<String> lore = new ArrayList<>();
        long unit = inst == null ? 0L : MarketMath.unitMinor(broker.rules().baseUnitMinor(), inst.index);
        lore.add(MarketTexts.playPrice(unit));
        if (def.kind() == MarketCatalog.Kind.FICTION) {
            lore.add(MarketTexts.fiction());
        } else if (inst != null && inst.admin) {
            lore.add(MarketTexts.adminLabel());
            lore.add(MarketTexts.official(inst.officialText));
        } else {
            lore.add(MarketTexts.official(inst == null ? "" : inst.officialText));
            lore.add(def.kind() == MarketCatalog.Kind.FX_BOJ ? MarketTexts.creditBoj() : MarketTexts.creditEcb());
            lore.add(MarketTexts.notRealFx());
        }
        if (inst != null) {
            lore.add(MarketTexts.change(broker.book().changeLabel(inst)));
            lore.add(MarketTexts.chart(Sparkline.of(inst.history)));
            MarketBook.Refuse gate = broker.book().tradable(inst, System.currentTimeMillis(), broker.rules());
            if (gate == MarketBook.Refuse.STALE) {
                lore.add(MarketTexts.waiting());
            } else if (gate == MarketBook.Refuse.BAND) {
                lore.add(MarketTexts.bandHalt(inst.bandHaltUntilMs));
            } else if (gate == MarketBook.Refuse.HALTED) {
                lore.add(MarketTexts.halted());
            }
        } else {
            lore.add(MarketTexts.waiting());
        }
        lore.add(MarketTexts.profitCapStatus(profitCapMinor));
        lore.add(MarketTexts.position(broker.book().positionCost(player.getUniqueId(), def.id())));
        lore.add(MarketTexts.listHint());
        return item(icon(def.id()), def.name(), lore);
    }

    static Material icon(String id) {
        return switch (id) {
            case "USDJPY" -> Material.GOLD_INGOT;
            case "EURJPY" -> Material.EMERALD;
            case "FUGU" -> Material.COD;
            case "SAKURA" -> Material.MINECART;
            case "NEON" -> Material.REDSTONE;
            case "MOCHI" -> Material.WHEAT;
            case "YAMA" -> Material.IRON_INGOT;
            case "TSUKI" -> Material.POTION;
            case "KAZE" -> Material.FEATHER;
            case "HOSHI" -> Material.SPYGLASS;
            default -> Material.PAPER;
        };
    }

    private static void fillFrame(Inventory inventory, int size) {
        ItemStack pane = item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
        for (int slot = 0; slot < size; slot++) {
            inventory.setItem(slot, pane);
        }
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(line(name, NamedTextColor.WHITE));
        List<Component> lines = new ArrayList<>();
        for (String row : lore) {
            lines.add(line(row, NamedTextColor.GRAY));
        }
        meta.lore(lines);
        stack.setItemMeta(meta);
        return stack;
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static Component title(String text) {
        return Component.text(text, NamedTextColor.GOLD).decoration(TextDecoration.BOLD, false);
    }

    enum View {
        LIST,
        DETAIL,
        CONFIRM
    }

    static final class Holder implements InventoryHolder {
        final View view;
        String instrumentId;
        MarketBook.Side side;
        long coins;
        long generation;
        Inventory inventory;

        Holder(View view) {
            this.view = view;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
