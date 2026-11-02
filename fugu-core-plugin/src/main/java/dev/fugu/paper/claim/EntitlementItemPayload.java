package dev.fugu.paper.claim;

import dev.fugu.paper.ticket.GachaTicketItems;
import dev.fugu.paper.ticket.GachaTicketRarity;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** Entitlement payload parser: {"id":"minecraft:diamond"|"fugu:gacha_ticket_common","count":1}. */
public final class EntitlementItemPayload {
    public record Parsed(String materialKey, int count, String itemB64) {
        public Parsed(String materialKey, int count) {
            this(materialKey, count, null);
        }

        public Optional<GachaTicketRarity> gachaTicket() {
            return GachaTicketRarity.fromItemId(materialKey);
        }

        public Optional<Material> material() {
            if (gachaTicket().isPresent()) {
                return Optional.of(Material.PAPER);
            }
            String key = materialKey.contains(":")
                    ? materialKey.substring(materialKey.indexOf(':') + 1)
                    : materialKey;
            Material material = Material.matchMaterial(key.toUpperCase(Locale.ROOT));
            if (material == null) {
                material = Material.matchMaterial(materialKey);
            }
            if (material == null || !material.isItem()) {
                return Optional.empty();
            }
            return Optional.of(material);
        }
    }

    private EntitlementItemPayload() {}

    public static Optional<Parsed> parse(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return Optional.empty();
        }
        String id = extractString(payloadJson, "id");
        if (id == null) {
            return Optional.empty();
        }
        int count = extractInt(payloadJson, "count", 1);
        if (count < 1) {
            return Optional.empty();
        }
        String itemB64 = extractString(payloadJson, "item_b64");
        return Optional.of(new Parsed(id, count, itemB64));
    }

    public static Optional<ItemStack> toItemStack(Parsed parsed) {
        if (parsed.itemB64() != null && !parsed.itemB64().isBlank()) {
            try {
                byte[] bytes = Base64.getDecoder().decode(parsed.itemB64());
                ItemStack stack = ItemStack.deserializeBytes(bytes);
                if (stack != null && !stack.getType().isAir()) {
                    stack.setAmount(Math.max(1, parsed.count()));
                    return Optional.of(stack);
                }
            } catch (RuntimeException ignored) {
                // malformed custom payload; fall through to empty
            }
            return Optional.empty();
        }
        Optional<GachaTicketRarity> ticket = parsed.gachaTicket();
        if (ticket.isPresent()) {
            return Optional.of(GachaTicketItems.create(ticket.get(), parsed.count()));
        }
        return parsed.material().map(m -> new ItemStack(m, parsed.count()));
    }

    static String extractString(String json, String field) {
        String needle = "\"" + field + "\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int colon = json.indexOf(':', i + needle.length());
        if (colon < 0) {
            return null;
        }
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) {
            return null;
        }
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) {
            return null;
        }
        return json.substring(q1 + 1, q2);
    }

    static int extractInt(String json, String field, int defaultValue) {
        String needle = "\"" + field + "\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return defaultValue;
        }
        int colon = json.indexOf(':', i + needle.length());
        if (colon < 0) {
            return defaultValue;
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == start) {
            return defaultValue;
        }
        return Integer.parseInt(json.substring(start, end));
    }
}
