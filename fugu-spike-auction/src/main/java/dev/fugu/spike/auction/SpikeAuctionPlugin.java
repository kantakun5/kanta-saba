package dev.fugu.spike.auction;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.jar.JarFile;
import me.elaineqheart.auctionHouse.data.persistentStorage.ItemStackConverter;
import me.elaineqheart.auctionHouse.data.persistentStorage.local.data.JsonNoteStorage;
import me.elaineqheart.auctionHouse.data.ram.AuctionHouseStorage;
import me.elaineqheart.auctionHouse.data.ram.ItemNote;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

/**
 * B-055 smoke helper: scans product Event types, dumps listing id/item/qty/price, optional seed.
 * Does not post to Fugu Core (Bridge is out of scope).
 */
public final class SpikeAuctionPlugin extends JavaPlugin implements Listener {
    static final UUID SEED_NOTE_ID = UUID.fromString("00000000-0000-4000-8000-00000000a055");
    private static final int LIMIT = 32;
    private final Deque<String> recent = new ArrayDeque<>();

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("FuguSpikeAuction enabled — scanning AH events / listings");
        Bukkit.getScheduler().runTask(this, this::runProbe);
    }

    private void runProbe() {
        JsonObject dump = new JsonObject();
        dump.addProperty("phase", "boot-probe");
        dump.addProperty("capturedAtEpochMs", System.currentTimeMillis());
        dump.add("plugins", pluginStatus());
        JsonArray events = scanProductEvents();
        dump.add("productEventClasses", events);
        dump.addProperty("cancellableProductEvents", events.size());
        push("eventScan cancellableProductEvents=" + events.size());

        Plugin ah = Bukkit.getPluginManager().getPlugin("AuctionHouse");
        Plugin lost = Bukkit.getPluginManager().getPlugin("LostAuction");
        dump.addProperty("auctionHouseEnabled", ah != null && ah.isEnabled());
        dump.addProperty("lostAuctionEnabled", lost != null && lost.isEnabled());

        if (ah != null && ah.isEnabled()) {
            try {
                seedAuctionHouseIfEmpty();
                JsonArray listings = dumpAuctionHouse();
                dump.add("listings", listings);
                push("auctionHouse listings=" + listings.size());
            } catch (RuntimeException ex) {
                dump.addProperty("auctionHouseDumpError", String.valueOf(ex));
                getLogger().warning("AuctionHouse dump failed: " + ex);
            }
        }
        if (lost != null && lost.isEnabled()) {
            try {
                dump.add("lostAuction", dumpLostAuction(lost));
            } catch (RuntimeException ex) {
                dump.addProperty("lostAuctionDumpError", String.valueOf(ex));
                getLogger().warning("LostAuction dump failed: " + ex);
            }
        }
        dump.add("vaultWithdrawProbe", vaultWithdrawProbe());
        writeDump(dump);

        Path autostop = getDataFolder().toPath().resolve("autostop");
        if (Files.exists(autostop)) {
            getLogger().info("autostop present — scheduling /stop in 8s");
            Bukkit.getScheduler()
                    .runTaskLater(
                            this,
                            () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "stop"),
                            20L * 8);
        }
    }

    private JsonObject pluginStatus() {
        JsonObject o = new JsonObject();
        for (String name : List.of("AuctionHouse", "LostAuction", "Vault", "FuguCore", "FuguSpikeAuction")) {
            Plugin p = Bukkit.getPluginManager().getPlugin(name);
            o.addProperty(name, p == null ? "ABSENT" : (p.isEnabled() ? "ENABLED" : "DISABLED"));
        }
        return o;
    }

    private JsonArray scanProductEvents() {
        JsonArray out = new JsonArray();
        for (Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            String name = plugin.getName();
            if (!name.equals("AuctionHouse") && !name.equals("LostAuction")) {
                continue;
            }
            ClassLoader cl = plugin.getClass().getClassLoader();
            String base = plugin.getClass().getPackageName();
            for (String className : candidateEventClassNames(plugin, base)) {
                try {
                    Class<?> clazz = Class.forName(className, false, cl);
                    if (Event.class.isAssignableFrom(clazz) && clazz.getName().startsWith(base)) {
                        JsonObject row = new JsonObject();
                        row.addProperty("plugin", name);
                        row.addProperty("class", clazz.getName());
                        row.addProperty("cancellable", Cancellable.class.isAssignableFrom(clazz));
                        out.add(row);
                        push("productEvent "
                                + clazz.getName()
                                + " cancellable="
                                + Cancellable.class.isAssignableFrom(clazz));
                    }
                } catch (ClassNotFoundException ignored) {
                    // candidate list is heuristic
                }
            }
        }
        return out;
    }

    private List<String> candidateEventClassNames(Plugin plugin, String base) {
        List<String> names = new ArrayList<>();
        try {
            URI uri = plugin.getClass().getProtectionDomain().getCodeSource().getLocation().toURI();
            Path jarPath = Path.of(uri);
            try (JarFile jar = new JarFile(jarPath.toFile())) {
                String prefix = base.replace('.', '/') + "/";
                jar.stream()
                        .map(java.util.jar.JarEntry::getName)
                        .filter(n -> n.startsWith(prefix) && n.endsWith(".class") && !n.contains("$"))
                        .filter(n -> n.toLowerCase(Locale.ROOT).contains("event"))
                        .map(n -> n.replace('/', '.').substring(0, n.length() - 6))
                        .forEach(names::add);
            }
        } catch (Exception ex) {
            getLogger().warning("event jar scan skipped: " + ex.getMessage());
        }
        return names;
    }

    private void seedAuctionHouseIfEmpty() {
        List<ItemNote> existing = AuctionHouseStorage.getAll();
        if (existing != null && !existing.isEmpty()) {
            push("seed skipped; listings already " + existing.size());
            return;
        }
        ItemStack dirt = new ItemStack(Material.DIRT, 4);
        String encoded = ItemStackConverter.encode(dirt);
        String dateCreated =
                java.text.DateFormat.getDateTimeInstance(
                                java.text.DateFormat.DEFAULT, java.text.DateFormat.DEFAULT, Locale.US)
                        .format(new java.util.Date());
        String json =
                "{"
                        + "\"playerName\":\"fugu-spike\","
                        + "\"playerUUID\":\"00000000-0000-4000-8000-000000000001\","
                        + "\"price\":10.0,"
                        + "\"dateCreated\":\""
                        + dateCreated
                        + "\","
                        + "\"itemData\":\""
                        + encoded
                        + "\","
                        + "\"isSold\":false,"
                        + "\"partiallySoldAmountLeft\":0,"
                        + "\"noteID\":\""
                        + SEED_NOTE_ID
                        + "\","
                        + "\"auctionTime\":172800,"
                        + "\"itemName\":\"Dirt\","
                        + "\"isBIDAuction\":false,"
                        + "\"bidHistory\":[],"
                        + "\"claimedPlayers\":[]"
                        + "}";
        ItemNote note = JsonNoteStorage.getGson().fromJson(json, ItemNote.class);
        if (note == null || note.getNoteID() == null) {
            throw new IllegalStateException("Gson ItemNote seed produced null noteID");
        }
        JsonNoteStorage.createNote(note);
        push("seeded AuctionHouse noteID=" + note.getNoteID());
        getLogger().info("Seeded listing noteID=" + note.getNoteID() + " item=DIRTx4 price=10.0");
    }

    private JsonArray dumpAuctionHouse() {
        JsonArray listings = new JsonArray();
        List<ItemNote> all = AuctionHouseStorage.getAll();
        if (all == null) {
            return listings;
        }
        for (ItemNote note : all) {
            if (note == null) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("noteID", String.valueOf(note.getNoteID()));
            ItemStack item = note.getItem();
            row.addProperty("item", item == null ? "?" : item.getType().name());
            row.addProperty("amount", item == null ? -1 : item.getAmount());
            row.addProperty("currentAmount", note.getCurrentAmount());
            row.addProperty("price", note.getPrice());
            row.addProperty("bidAuction", note.isBIDAuction());
            listings.add(row);
            String line =
                    "listing noteID="
                            + note.getNoteID()
                            + " item="
                            + (item == null ? "?" : item.getType().name())
                            + "x"
                            + (item == null ? "?" : item.getAmount())
                            + " price="
                            + note.getPrice();
            getLogger().info(line);
            push(line);
        }
        return listings;
    }

    private JsonObject dumpLostAuction(Plugin lost) {
        JsonObject o = new JsonObject();
        Object manager;
        try {
            Field field = lost.getClass().getDeclaredField("auctionManager");
            field.setAccessible(true);
            manager = field.get(lost);
        } catch (ReflectiveOperationException ex) {
            o.addProperty("error", "no auctionManager field: " + ex);
            return o;
        }
        if (manager == null) {
            o.addProperty("error", "auctionManager is null");
            return o;
        }
        o.addProperty("managerClass", manager.getClass().getName());
        try {
            @SuppressWarnings("unchecked")
            Collection<Object> auctions =
                    (Collection<Object>) manager.getClass().getMethod("listAuctions").invoke(manager);
            JsonArray arr = new JsonArray();
            if (auctions != null) {
                for (Object auction : auctions) {
                    JsonObject row = new JsonObject();
                    Object id = auction.getClass().getField("id").get(auction);
                    Object item = auction.getClass().getField("item").get(auction);
                    Object qty = auction.getClass().getField("quantity").get(auction);
                    Object price = auction.getClass().getField("startingPrice").get(auction);
                    row.addProperty("id", String.valueOf(id));
                    row.addProperty(
                            "item", item instanceof ItemStack stack ? stack.getType().name() : String.valueOf(item));
                    row.addProperty("quantity", String.valueOf(qty));
                    row.addProperty("startingPrice", String.valueOf(price));
                    arr.add(row);
                    push("lost listing id=" + id + " item=" + row.get("item") + " qty=" + qty + " price=" + price);
                }
            }
            o.add("listings", arr);
        } catch (ReflectiveOperationException ex) {
            o.addProperty("listError", String.valueOf(ex));
        }
        return o;
    }

    private JsonObject vaultWithdrawProbe() {
        JsonObject o = new JsonObject();
        RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            o.addProperty("economy", "NONE");
            return o;
        }
        Economy eco = rsp.getProvider();
        o.addProperty("economy", eco.getName());
        OfflinePlayer[] cached = Bukkit.getOfflinePlayers();
        if (cached.length == 0) {
            o.addProperty("withdraw", "SKIP_NO_OFFLINE_PLAYER");
            return o;
        }
        OfflinePlayer sample = cached[0];
        double before = eco.getBalance(sample);
        EconomyResponse resp = eco.withdrawPlayer(sample, 0.01d);
        double after = eco.getBalance(sample);
        o.addProperty("player", sample.getName() == null ? sample.getUniqueId().toString() : sample.getName());
        o.addProperty("before", before);
        o.addProperty("after", after);
        o.addProperty("responseType", resp.type == null ? "?" : resp.type.name());
        o.addProperty("errorMessage", resp.errorMessage);
        o.addProperty("balanceUnchanged", before == after);
        String line =
                "vaultWithdrawProbe player="
                        + o.get("player").getAsString()
                        + " before="
                        + before
                        + " after="
                        + after
                        + " type="
                        + o.get("responseType").getAsString()
                        + " msg="
                        + resp.errorMessage;
        getLogger().info(line);
        push(line);
        return o;
    }

    private void writeDump(JsonObject dump) {
        try {
            Path dir = getDataFolder().toPath();
            Files.createDirectories(dir);
            Path file = dir.resolve("dump.json");
            Files.writeString(file, dump.toString(), StandardCharsets.UTF_8);
            getLogger().info("Wrote " + file.toAbsolutePath());
        } catch (IOException ex) {
            getLogger().warning("Failed to write dump.json: " + ex.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onChat(AsyncPlayerChatEvent event) {
        String msg = event.getMessage();
        boolean numeric = msg != null && !msg.isEmpty() && msg.chars().allMatch(Character::isDigit);
        String line =
                "chat player="
                        + event.getPlayer().getName()
                        + " numeric="
                        + numeric
                        + " cancelled="
                        + event.isCancelled()
                        + " msg="
                        + msg;
        getLogger().info(line);
        push(line);
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!command.getName().equalsIgnoreCase("fuguah")) {
            return false;
        }
        if (recent.isEmpty()) {
            sender.sendMessage("まだ trace 無し");
            return true;
        }
        sender.sendMessage("直近 AH spike traces:");
        for (String line : recent) {
            sender.sendMessage(line);
        }
        return true;
    }

    private void push(String line) {
        recent.addLast(line);
        while (recent.size() > LIMIT) {
            recent.removeFirst();
        }
    }
}
