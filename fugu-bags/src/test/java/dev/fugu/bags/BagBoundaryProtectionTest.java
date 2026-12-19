package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-257 {@code G6-M29-03 / B222-D148} regression tests: new bag operations are refused inside
 * the raid boundary (fail-closed), a stale GUI opened in the normal world cannot mutate the
 * bag after the player moves, a full-inventory withdraw never drops at the player's feet, and
 * the existing safe fallbacks (escrow, close, restore) keep working in the normal world.
 */
class BagBoundaryProtectionTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    // ------------------------------------------------------------------ pure rules

    @Test
    void raidWorldNamesDeniedAndUnknownWorldsFailClosed() {
        assertTrue(BagBoundaryRules.isRaidWorldName("fugu_raid"));
        assertTrue(BagBoundaryRules.isRaidWorldName("FUGU_RAID"));
        assertTrue(BagBoundaryRules.isRaidWorldName(" fugu_raid_instance_1 "));
        assertFalse(BagBoundaryRules.isRaidWorldName("world"));
        assertFalse(BagBoundaryRules.isRaidWorldName(null));

        assertTrue(BagBoundaryRules.shouldDenyNewOperation("fugu_raid"));
        assertTrue(BagBoundaryRules.shouldDenyNewOperation("fugu_raid_session_2"));
        assertFalse(BagBoundaryRules.shouldDenyNewOperation("world"));
        assertFalse(BagBoundaryRules.shouldDenyNewOperation("world_nether"));
        // Fail-closed: a position that cannot be judged denies the new operation.
        assertTrue(BagBoundaryRules.shouldDenyNewOperation((String) null));
        assertTrue(BagBoundaryRules.shouldDenyNewOperation(""));
        assertTrue(BagBoundaryRules.shouldDenyNewOperation("   "));
        assertTrue(BagBoundaryRules.shouldDenyNewOperation((World) null));
        assertTrue(BagBoundaryRules.shouldDenyNewOperation((Player) null));

        FakeWorld unnamed = new FakeWorld(null);
        assertTrue(BagBoundaryRules.shouldDenyNewOperation(unnamed.proxy()));
        FakeWorld raid = new FakeWorld("fugu_raid");
        assertTrue(BagBoundaryRules.shouldDenyNewOperation(raid.proxy()));
        FakePlayer throwing = new FakePlayer(UUID.randomUUID(), new FakeWorld("world"));
        throwing.throwOnGetWorld = true;
        assertTrue(BagBoundaryRules.shouldDenyNewOperation(throwing.proxy()));
    }

    @Test
    void withdrawRequestIsCappedBySlotAndInventoryRoom() {
        // Full inventory: nothing is taken, so nothing can drop at the player's feet.
        assertEquals(0L, BagBoundaryRules.cappedWithdrawRequest(100L, 64L, false, 0L));
        assertEquals(0L, BagBoundaryRules.cappedWithdrawRequest(100L, 64L, true, 0L));
        // Partial room caps a normal click (previously the overflow dropped at the feet).
        assertEquals(10L, BagBoundaryRules.cappedWithdrawRequest(100L, 64L, false, 10L));
        // Normal click takes at most one vanilla stack; shift-click may take the whole slot.
        assertEquals(64L, BagBoundaryRules.cappedWithdrawRequest(100L, 64L, false, 1_000L));
        assertEquals(100L, BagBoundaryRules.cappedWithdrawRequest(100L, 64L, true, 1_000L));
        assertEquals(37L, BagBoundaryRules.cappedWithdrawRequest(100L, 64L, true, 37L));
        // Never more than the slot holds.
        assertEquals(5L, BagBoundaryRules.cappedWithdrawRequest(5L, 64L, false, 64L));
        assertEquals(0L, BagBoundaryRules.cappedWithdrawRequest(0L, 64L, false, 64L));
        assertEquals(0L, BagBoundaryRules.cappedWithdrawRequest(100L, 64L, false, -1L));
    }

    // ------------------------------------------------------------------ service entry points

    @Test
    void openDeniedInRaidAndWhenWorldUnknown(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        long revision = f.bag.revision();

        FakePlayer raidPlayer = new FakePlayer(UUID.randomUUID(), new FakeWorld("fugu_raid"));
        assertFalse(f.service.open(raidPlayer.proxy(), f.shell));
        assertTrue(raidPlayer.messages.stream().anyMatch(m -> m.contains("レイド中")), String.valueOf(raidPlayer.messages));
        assertFalse(f.bag.isOpen());
        assertEquals(revision, f.bag.revision());
        assertEquals(100L, f.bag.slot(0).count());

        FakePlayer unknownPlayer = new FakePlayer(UUID.randomUUID(), new FakeWorld(null));
        assertFalse(f.service.open(unknownPlayer.proxy(), f.shell));
        assertTrue(unknownPlayer.messages.stream().anyMatch(m -> m.contains("レイド中")), String.valueOf(unknownPlayer.messages));
        assertFalse(f.bag.isOpen());

        // Normal world keeps the existing validation behaviour for a non-bag item.
        FakePlayer normalPlayer = new FakePlayer(UUID.randomUUID(), new FakeWorld("world"));
        assertFalse(f.service.open(normalPlayer.proxy(), new FakeStack(Material.DIAMOND, 1)));
        assertTrue(normalPlayer.messages.stream().anyMatch(m -> m.contains("バックパックではありません")), String.valueOf(normalPlayer.messages));
        assertFalse(normalPlayer.messages.stream().anyMatch(m -> m.contains("レイド中")));
    }

    @Test
    void openHeldDeniedInRaidBeforeTouchingInventory(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        FakePlayer raidPlayer = new FakePlayer(UUID.randomUUID(), new FakeWorld("fugu_raid"));
        assertFalse(f.service.openHeld(raidPlayer.proxy()));
        assertTrue(raidPlayer.messages.stream().anyMatch(m -> m.contains("レイド中")), String.valueOf(raidPlayer.messages));
        assertFalse(f.service.openHeld(null));
    }

    @Test
    void guiOpenInventoryRevalidatesBoundaryRightBeforeShowing(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        BagGui gui = new BagGui();
        Inventory top = f.top.proxy();

        FakePlayer raidPlayer = new FakePlayer(UUID.randomUUID(), new FakeWorld("fugu_raid"));
        assertFalse(gui.openInventory(raidPlayer.proxy(), top));
        assertFalse(raidPlayer.openedInventory);
        assertTrue(raidPlayer.messages.stream().anyMatch(m -> m.contains("レイド中")), String.valueOf(raidPlayer.messages));

        FakePlayer normalPlayer = new FakePlayer(UUID.randomUUID(), new FakeWorld("world"));
        normalPlayer.view = f.viewFor(normalPlayer);
        assertTrue(gui.openInventory(normalPlayer.proxy(), top));
        assertTrue(normalPlayer.openedInventory);
    }

    @Test
    void autoDepositDeniedInRaidAndAllowedInNormalWorld(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        FakeStack incoming = new FakeStack(Material.DIAMOND, 64);

        FakePlayer raidPlayer = new FakePlayer(UUID.randomUUID(), new FakeWorld("fugu_raid"));
        raidPlayer.carriedShell = f.shell;
        raidPlayer.view = plainView(raidPlayer);
        long revision = f.bag.revision();
        assertEquals(0L, f.service.autoDeposit(raidPlayer.proxy(), incoming));
        assertEquals(100L, f.bag.slot(0).count());
        assertEquals(revision, f.bag.revision());

        FakePlayer normalPlayer = new FakePlayer(UUID.randomUUID(), new FakeWorld("world"));
        normalPlayer.carriedShell = f.shell;
        normalPlayer.slots[0] = f.shell;
        normalPlayer.view = plainView(normalPlayer);
        assertEquals(64L, f.service.autoDeposit(normalPlayer.proxy(), incoming.clone()));
        assertEquals(164L, f.bag.slot(0).count());
    }

    @Test
    void escrowLockAndUnlockStillWorkAsSafeEvacuationPath(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        // Escrow (death storage) has no player position to judge and must never be gated here.
        f.service.lockEscrow(f.shell);
        assertEquals(BagInstance.Lock.ESCROW, f.bag.lock());
        assertEquals(0L, f.bag.deposit(new FakeStack(Material.DIAMOND, 4)));
        f.service.unlockEscrow(f.shell);
        assertEquals(BagInstance.Lock.NONE, f.bag.lock());
        assertEquals(4L, f.bag.deposit(new FakeStack(Material.DIAMOND, 4)));
        assertEquals(104L, f.bag.slot(0).count());
    }

    // ------------------------------------------------------------------ stale GUI / delayed clicks

    @Test
    void staleGuiClicksInRaidMutateNothingAndNormalWorldConservesCounts(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        BagGuiListener listener = new BagGuiListener(f.service);
        // GUI was opened in the normal world: the session lock is held by this player/top view.
        assertTrue(f.bag.tryLockOpen(f.player.id, f.top.proxy()));
        long revisionAfterOpen = f.bag.revision();

        // --- delayed withdraw click after entering the raid: refused, closed, nothing moved.
        f.player.world.name = "fugu_raid";
        InventoryClickEvent raidWithdraw = f.click(f.top.proxy(), ClickType.LEFT, 0);
        listener.onClick(raidWithdraw);
        assertTrue(raidWithdraw.isCancelled());
        assertEquals(100L, f.bag.slot(0).count());
        assertEquals(revisionAfterOpen, f.bag.revision());
        assertEquals(0L, f.diamondTotal());
        assertTrue(f.player.closed);
        assertEquals(0, f.player.world.dropped);
        assertTrue(f.player.messages.stream().anyMatch(m -> m.contains("レイド中")), String.valueOf(f.player.messages));
        // The close event releases the session lock without touching contents.
        listener.onClose(new InventoryCloseEvent(f.player.view, InventoryCloseEvent.Reason.TELEPORT));
        assertFalse(f.bag.isOpen());

        // --- back in the normal world: reopening and withdrawing conserves every item.
        f.player.world.name = "world";
        f.player.closed = false;
        f.player.messages.clear();
        assertTrue(f.bag.tryLockOpen(f.player.id, f.top.proxy()));
        listener.onClick(f.click(f.top.proxy(), ClickType.LEFT, 0));
        assertEquals(36L, f.bag.slot(0).count());
        assertEquals(64L, f.diamondTotal());
        assertEquals(0, f.player.world.dropped);
        assertFalse(f.player.closed);
        assertFalse(f.player.messages.stream().anyMatch(m -> m.contains("レイド中")));

        // --- depositing back returns exactly the same amount (no loss, no duplication).
        listener.onClick(f.depositClick(1));
        assertEquals(100L, f.bag.slot(0).count());
        assertEquals(0L, f.diamondTotal());
        assertEquals(0, f.player.world.dropped);

        // --- delayed deposit click inside the raid with a stale view: refused, item stays put.
        long revisionBeforeRaidDeposit = f.bag.revision();
        f.player.slots[1] = new FakeStack(Material.DIAMOND, 10);
        f.player.world.name = "fugu_raid";
        f.player.closed = false;
        listener.onClick(f.depositClick(1));
        assertEquals(100L, f.bag.slot(0).count());
        assertEquals(revisionBeforeRaidDeposit, f.bag.revision());
        assertEquals(10, f.player.slots[1].getAmount());
        assertEquals(0, f.player.world.dropped);
        assertTrue(f.player.closed);
    }

    @Test
    void fullInventoryWithdrawTakesNothingAndDropsNothing(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        BagGuiListener listener = new BagGuiListener(f.service);
        assertTrue(f.bag.tryLockOpen(f.player.id, f.top.proxy()));
        for (int i = 0; i < 36; i++) {
            f.player.slots[i] = new FakeStack(Material.STONE, 64);
        }
        InventoryClickEvent click = f.click(f.top.proxy(), ClickType.LEFT, 0);
        listener.onClick(click);
        assertTrue(click.isCancelled());
        assertEquals(100L, f.bag.slot(0).count());
        assertEquals(0L, f.diamondTotal());
        assertEquals(0, f.player.world.dropped);
        assertTrue(f.player.messages.stream().anyMatch(m -> m.contains("空きがありません")), String.valueOf(f.player.messages));
        // The view stays open so the player can free space and retry; nothing was consumed.
        assertFalse(f.player.closed);
        assertTrue(BagBoundaryRules.shouldDenyNewOperation("fugu_raid"));
    }

    @Test
    void enteringRaidWorldClosesStaleBagView(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        BagInteractListener listener = new BagInteractListener(f.service);
        assertTrue(f.bag.tryLockOpen(f.player.id, f.top.proxy()));

        f.player.world.name = "fugu_raid";
        listener.onChangedWorld(new PlayerChangedWorldEvent(f.player.proxy(), f.normalWorldProxy()));
        assertTrue(f.player.closed);
        assertFalse(f.bag.isOpen());
        assertEquals(100L, f.bag.slot(0).count());

        // Moving between normal worlds leaves the view alone.
        assertTrue(f.bag.tryLockOpen(f.player.id, f.top.proxy()));
        f.player.world.name = "world_nether";
        f.player.closed = false;
        listener.onChangedWorld(new PlayerChangedWorldEvent(f.player.proxy(), f.normalWorldProxy()));
        assertFalse(f.player.closed);
        assertTrue(f.bag.isOpen());
    }

    @Test
    void pickupListenerSkipsAutoSuctionInRaidButNotInNormalWorld(@TempDir Path tempDir) {
        Fixture f = new Fixture(tempDir);
        BagPickupListener listener = new BagPickupListener(f.service);
        f.player.carriedShell = f.shell;
        f.player.view = plainView(f.player);

        FakeStack incoming = new FakeStack(Material.DIAMOND, 10);
        FakeItemEntity itemEntity = new FakeItemEntity(incoming);
        var raidEvent = new org.bukkit.event.entity.EntityPickupItemEvent(
                f.player.proxy(), itemEntity.proxy(), 10);
        f.player.world.name = "fugu_raid";
        listener.onPickup(raidEvent);
        assertFalse(raidEvent.isCancelled());
        assertFalse(itemEntity.removed);
        assertEquals(100L, f.bag.slot(0).count());

        FakeStack incoming2 = new FakeStack(Material.DIAMOND, 10);
        FakeItemEntity itemEntity2 = new FakeItemEntity(incoming2);
        var normalEvent = new org.bukkit.event.entity.EntityPickupItemEvent(
                f.player.proxy(), itemEntity2.proxy(), 10);
        f.player.world.name = "world";
        listener.onPickup(normalEvent);
        assertTrue(normalEvent.isCancelled());
        assertTrue(itemEntity2.removed);
        assertEquals(110L, f.bag.slot(0).count());
    }

    // ------------------------------------------------------------------ PlayerFit.give

    @Test
    void giveReturnsLeftoverAndNeverDropsAtFeet() {
        FakeWorld world = new FakeWorld("world");
        FakePlayer player = new FakePlayer(UUID.randomUUID(), world);
        for (int i = 0; i < 36; i++) {
            player.slots[i] = new FakeStack(Material.STONE, 64);
        }
        List<ItemStack> leftover = PlayerFit.give(player.proxy(), new FakeStack(Material.DIAMOND, 64));
        assertEquals(1, leftover.size());
        assertEquals(64, leftover.get(0).getAmount());
        assertEquals(0, world.dropped);

        FakePlayer roomy = new FakePlayer(UUID.randomUUID(), new FakeWorld("world"));
        List<ItemStack> leftover2 = PlayerFit.give(roomy.proxy(), new FakeStack(Material.DIAMOND, 100));
        assertTrue(leftover2.isEmpty());
        assertEquals(64, roomy.slots[0].getAmount());
        assertEquals(36, roomy.slots[1].getAmount());
        assertEquals(0, roomy.world.dropped);
    }

    // ------------------------------------------------------------------ fixture

    private static InventoryView plainView(FakePlayer player) {
        Inventory top = newProxy(Inventory.class, (proxy, method, args) -> switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "plainTop";
            case "getHolder" -> null;
            case "getType" -> InventoryType.CRAFTING;
            default -> defaultReturn(method.getReturnType());
        });
        return newProxy(InventoryView.class, (p, method, args) -> switch (method.getName()) {
            case "equals" -> p == args[0];
            case "hashCode" -> System.identityHashCode(p);
            case "toString" -> "plainView";
            case "getTopInventory" -> top;
            case "getBottomInventory" -> player.inventoryProxy();
            case "getPlayer" -> player.proxy();
            case "getType" -> InventoryType.CRAFTING;
            case "getInventory" -> top;
            case "convertSlot" -> args[0];
            case "getSlotType" -> InventoryType.SlotType.RESULT;
            default -> defaultReturn(method.getReturnType());
        });
    }

    private final class Fixture {
        final BagStore store;
        final BagService service;
        final BagInstance bag;
        final FakeStack shell;
        final FakePlayer player;
        final FakeTop top;
        InventoryView view;

        Fixture(Path dir) {
            store = new BagStore(dir.resolve("bags.yml").toFile(), Logger.getLogger("BagBoundaryTest"));
            service = new BagService(store, new BagGui());
            bag = store.create(BagRarity.COMMON);
            shell = bagShell(bag.id());
            bag.setSlot(0, new FakeStack(Material.DIAMOND, 1), 100L);
            player = new FakePlayer(UUID.randomUUID(), new FakeWorld("world"));
            player.carriedShell = shell;
            player.slots[0] = shell;
            top = new FakeTop(new BagGui.Holder(bag.id(), shell));
            view = viewFor(player);
            player.view = view;
        }

        InventoryView viewFor(FakePlayer p) {
            InventoryView v = newProxy(InventoryView.class, (proxy, method, args) -> switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "fixtureView";
                case "getTopInventory" -> top.proxy();
                case "getBottomInventory" -> p.inventoryProxy();
                case "getPlayer" -> p.proxy();
                case "getType" -> InventoryType.CHEST;
                case "getInventory" -> top.proxy();
                case "convertSlot" -> args[0];
                case "getSlotType" -> InventoryType.SlotType.CONTAINER;
                default -> defaultReturn(method.getReturnType());
            });
            p.view = v;
            return v;
        }

        World normalWorldProxy() {
            return new FakeWorld("world").proxy();
        }

        InventoryClickEvent click(Inventory clicked, ClickType clickType, int slot) {
            return new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, slot, clickType,
                    InventoryAction.PICKUP_ALL) {
                @Override public ItemStack getCurrentItem() {
                    return new FakeStack(Material.DIAMOND, 1);
                }
                @Override public Inventory getClickedInventory() {
                    return clicked;
                }
                @Override public ItemStack getCursor() {
                    return null;
                }
            };
        }

        InventoryClickEvent depositClick(int playerSlot) {
            return new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, playerSlot,
                    ClickType.LEFT, InventoryAction.PICKUP_ALL) {
                @Override public ItemStack getCurrentItem() {
                    return player.slots[playerSlot];
                }
                @Override public Inventory getClickedInventory() {
                    return player.inventoryProxy();
                }
                @Override public ItemStack getCursor() {
                    return null;
                }
            };
        }

        long diamondTotal() {
            long total = 0L;
            for (ItemStack stack : player.slots) {
                if (stack != null && stack.getType() == Material.DIAMOND) {
                    total += stack.getAmount();
                }
            }
            return total;
        }
    }

    private static FakeStack bagShell(UUID bagId) {
        FakeStack shell = new FakeStack(Material.BUNDLE, 1);
        shell.state.pdc.put(BagItems.INSTANCE_KEY, bagId.toString());
        shell.state.pdc.put(BagItems.RARITY_KEY, BagRarity.COMMON.name());
        shell.state.pdc.put(BagItems.GENERATION_KEY, 0);
        return shell;
    }

    // ------------------------------------------------------------------ fakes

    private static final class FakeWorld {
        String name;
        int dropped;
        private final World proxy;

        FakeWorld(String name) {
            this.name = name;
            UUID uid = UUID.randomUUID();
            this.proxy = newProxy(World.class, (p, method, args) -> switch (method.getName()) {
                case "equals" -> p == args[0];
                case "hashCode" -> System.identityHashCode(p);
                case "toString" -> "FakeWorld[" + name + "]";
                case "getName" -> FakeWorld.this.name;
                case "getUID" -> uid;
                case "dropItemNaturally" -> {
                    dropped++;
                    yield null;
                }
                default -> defaultReturn(method.getReturnType());
            });
        }

        World proxy() {
            return proxy;
        }
    }

    private static final class FakePlayer {
        final UUID id;
        final FakeWorld world;
        final ItemStack[] slots = new ItemStack[41];
        final List<String> messages = new ArrayList<>();
        boolean closed;
        boolean openedInventory;
        boolean throwOnGetWorld;
        ItemStack carriedShell;
        InventoryView view;
        private PlayerInventory inventoryProxy;
        private Player proxy;

        FakePlayer(UUID id, FakeWorld world) {
            this.id = id;
            this.world = world;
        }

        Player proxy() {
            if (proxy == null) {
                proxy = newProxy(Player.class, (p, method, args) -> {
                    String name = method.getName();
                    if (name.equals("equals")) return p == args[0];
                    if (name.equals("hashCode")) return System.identityHashCode(p);
                    if (name.equals("toString")) return "FakePlayer";
                    if (name.equals("getWorld") && throwOnGetWorld) throw new IllegalStateException("no world");
                    return switch (name) {
                        case "getUniqueId" -> id;
                        case "getName" -> "tester";
                        case "isOnline" -> true;
                        case "isDead" -> false;
                        case "getWorld" -> world.proxy();
                        case "getInventory" -> inventoryProxy();
                        case "getOpenInventory" -> view;
                        case "getItemOnCursor" -> null;
                        case "getLocation" -> new Location(world.proxy(), 0.5, 64.0, 0.5);
                        case "sendMessage" -> {
                            messages.add(args != null && args.length > 0 ? plainOf(args[0]) : "");
                            yield null;
                        }
                        case "closeInventory" -> {
                            closed = true;
                            yield null;
                        }
                        case "openInventory" -> {
                            openedInventory = true;
                            yield null;
                        }
                        default -> defaultReturn(method.getReturnType());
                    };
                });
            }
            return proxy;
        }

        PlayerInventory inventoryProxy() {
            if (inventoryProxy == null) {
                inventoryProxy = newProxy(PlayerInventory.class, (p, method, args) -> {
                    String name = method.getName();
                    if (name.equals("equals")) return p == args[0];
                    if (name.equals("hashCode")) return System.identityHashCode(p);
                    if (name.equals("toString")) return "FakePlayerInventory";
                    return switch (name) {
                        case "getContents" -> slots.clone();
                        case "getStorageContents" -> Arrays.copyOf(slots, 36);
                        case "getItem" -> slots[(Integer) args[0]];
                        case "setItem" -> {
                            slots[(Integer) args[0]] = (ItemStack) args[1];
                            yield null;
                        }
                        case "getItemInMainHand" -> slots[0];
                        case "getItemInOffHand" -> slots[40];
                        case "getType" -> InventoryType.PLAYER;
                        case "addItem" -> addItem((ItemStack[]) args[0]);
                        default -> defaultReturn(method.getReturnType());
                    };
                });
            }
            return inventoryProxy;
        }

        private Map<Integer, ItemStack> addItem(ItemStack[] stacks) {
            Map<Integer, ItemStack> leftover = new HashMap<>();
            int index = 0;
            for (ItemStack stack : stacks) {
                int remaining = stack.getAmount();
                for (int i = 0; i < 36 && remaining > 0; i++) {
                    ItemStack slot = slots[i];
                    if (slot != null && !BagCurseRules.isAir(slot.getType()) && slot.isSimilar(stack)
                            && slot.getAmount() < 64) {
                        int add = Math.min(64 - slot.getAmount(), remaining);
                        ItemStack merged = slot.clone();
                        merged.setAmount(slot.getAmount() + add);
                        slots[i] = merged;
                        remaining -= add;
                    }
                }
                for (int i = 0; i < 36 && remaining > 0; i++) {
                    if (slots[i] == null || BagCurseRules.isAir(slots[i].getType())) {
                        int add = Math.min(64, remaining);
                        ItemStack placed = stack.clone();
                        placed.setAmount(add);
                        slots[i] = placed;
                        remaining -= add;
                    }
                }
                if (remaining > 0) {
                    ItemStack rest = stack.clone();
                    rest.setAmount(remaining);
                    leftover.put(index, rest);
                }
                index++;
            }
            return leftover;
        }
    }

    private static final class FakeTop {
        private final BagGui.Holder holder;
        private final ItemStack[] contents = new ItemStack[9];
        private Inventory proxy;

        FakeTop(BagGui.Holder holder) {
            this.holder = holder;
        }

        Inventory proxy() {
            if (proxy == null) {
                proxy = newProxy(Inventory.class, (p, method, args) -> {
                    String name = method.getName();
                    if (name.equals("equals")) return p == args[0];
                    if (name.equals("hashCode")) return System.identityHashCode(p);
                    if (name.equals("toString")) return "FakeTop";
                    return switch (name) {
                        case "getHolder" -> holder;
                        case "getType" -> InventoryType.CHEST;
                        case "getSize" -> contents.length;
                        case "clear" -> {
                            Arrays.fill(contents, null);
                            yield null;
                        }
                        case "setItem" -> {
                            contents[(Integer) args[0]] = (ItemStack) args[1];
                            yield null;
                        }
                        case "getItem" -> contents[(Integer) args[0]];
                        case "getContents" -> contents.clone();
                        default -> defaultReturn(method.getReturnType());
                    };
                });
            }
            return proxy;
        }
    }

    private static final class FakeItemEntity {
        private ItemStack stack;
        boolean removed;
        private Item proxy;

        FakeItemEntity(ItemStack stack) {
            this.stack = stack;
        }

        Item proxy() {
            if (proxy == null) {
                proxy = newProxy(Item.class, (p, method, args) -> {
                    String name = method.getName();
                    if (name.equals("equals")) return p == args[0];
                    if (name.equals("hashCode")) return System.identityHashCode(p);
                    if (name.equals("toString")) return "FakeItem";
                    return switch (name) {
                        case "getItemStack" -> stack;
                        case "setItemStack" -> {
                            stack = (ItemStack) args[0];
                            yield null;
                        }
                        case "remove" -> {
                            removed = true;
                            yield null;
                        }
                        default -> defaultReturn(method.getReturnType());
                    };
                });
            }
            return proxy;
        }
    }

    private static final class FakeMetaState {
        final Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        List<Component> lore = new ArrayList<>();
        private ItemMeta proxy;

        FakeMetaState copy() {
            FakeMetaState copy = new FakeMetaState();
            copy.pdc.putAll(this.pdc);
            copy.lore = new ArrayList<>(this.lore);
            return copy;
        }

        ItemMeta proxy() {
            if (proxy == null) {
                proxy = newProxy(ItemMeta.class, (p, method, args) -> {
                    String name = method.getName();
                    if (name.equals("equals")) return p == args[0];
                    if (name.equals("hashCode")) return System.identityHashCode(p);
                    if (name.equals("toString")) return "FakeMeta";
                    return switch (name) {
                        case "getEnchants", "getStoredEnchants" -> Map.of();
                        case "getPersistentDataContainer" -> fakePdc(pdc);
                        case "lore" -> loreAccess(args);
                        case "hasLore" -> lore != null && !lore.isEmpty();
                        case "getCustomModelData" -> 0;
                        default -> defaultReturn(method.getReturnType());
                    };
                });
            }
            return proxy;
        }

        @SuppressWarnings("unchecked")
        private Object loreAccess(Object[] args) {
            if (args == null || args.length == 0) {
                return lore;
            }
            lore = args[0] == null ? new ArrayList<>() : new ArrayList<>((List<Component>) args[0]);
            return null;
        }
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return newProxy(PersistentDataContainer.class, (p, method, args) -> {
            String name = method.getName();
            return switch (name) {
                case "set" -> {
                    store.put((NamespacedKey) args[0], args[2]);
                    yield null;
                }
                case "get" -> {
                    Object value = store.get((NamespacedKey) args[0]);
                    if (value != null && args[1] instanceof PersistentDataType<?, ?> type
                            && !type.getComplexType().isInstance(value)) {
                        throw new IllegalArgumentException("type mismatch");
                    }
                    yield value;
                }
                case "has" -> {
                    Object value = store.get((NamespacedKey) args[0]);
                    yield value != null && (args.length < 2
                            || !(args[1] instanceof PersistentDataType<?, ?> type)
                            || type.getComplexType().isInstance(value));
                }
                case "getKeys" -> Set.copyOf(store.keySet());
                default -> defaultReturn(method.getReturnType());
            };
        });
    }

    private static final class FakeStack extends ItemStack {
        private final Material type;
        private int amount;
        final FakeMetaState state;

        FakeStack(Material type, int amount) {
            this(type, amount, new FakeMetaState());
        }

        private FakeStack(Material type, int amount, FakeMetaState state) {
            this.type = type;
            this.amount = amount;
            this.state = state;
        }

        @Override public Material getType() { return type; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int amount) { this.amount = amount; }
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean hasItemMeta() { return true; }
        @Override public ItemMeta getItemMeta() { return state.proxy(); }
        @Override public boolean setItemMeta(ItemMeta meta) { return meta != null; }
        @Override public boolean isSimilar(ItemStack other) {
            return other != null && other.getType() == type;
        }
        @Override public ItemStack clone() { return new FakeStack(type, amount, state.copy()); }
        @Override public byte[] serializeAsBytes() { return type.name().getBytes(StandardCharsets.UTF_8); }
    }

    private static String plainOf(Object arg) {
        if (arg instanceof Component component) {
            return PLAIN.serialize(component);
        }
        return String.valueOf(arg);
    }

    @SuppressWarnings("unchecked")
    private static <T> T newProxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(
                BagBoundaryProtectionTest.class.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0.0f;
        return null;
    }
}
