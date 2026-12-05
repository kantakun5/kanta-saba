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
    public record Parsed(String materialKey, int count, String itemB64, boolean countSpecified) {
        public Parsed(String materialKey, int count) {
            this(materialKey, count, null, true);
        }

        public Parsed(String materialKey, int count, String itemB64) {
            this(materialKey, count, itemB64, true);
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
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        boolean countSpecified = findFieldColon(payloadJson, "count") >= 0;
        int count;
        if (countSpecified) {
            count = extractInt(payloadJson, "count", -1);
            if (count < 1) {
                return Optional.empty();
            }
        } else {
            count = 1;
        }
        String itemB64 = extractString(payloadJson, "item_b64");
        return Optional.of(new Parsed(id, count, itemB64, countSpecified));
    }

    public static Optional<ItemStack> toItemStack(Parsed parsed) {
        if (parsed.itemB64() != null && !parsed.itemB64().isBlank()) {
            try {
                byte[] bytes = Base64.getDecoder().decode(parsed.itemB64());
                ItemStack stack = ItemStack.deserializeBytes(bytes);
                if (stack != null && !stack.getType().isAir()) {
                    if (parsed.countSpecified()) {
                        stack.setAmount(Math.max(1, parsed.count()));
                    } else if (stack.getAmount() < 1) {
                        stack.setAmount(1);
                    }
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

    private static int findFieldColon(String json, String field) {
        if (json == null || field == null) {
            return -1;
        }
        String needle = "\"" + field + "\"";
        int from = 0;
        while (from < json.length()) {
            int i = json.indexOf(needle, from);
            if (i < 0) {
                return -1;
            }
            int cursor = i + needle.length();
            while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
                cursor++;
            }
            if (cursor < json.length() && json.charAt(cursor) == ':') {
                return cursor;
            }
            from = i + needle.length();
        }
        return -1;
    }

    static String extractString(String json, String field) {
        int colon = findFieldColon(json, field);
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
        int colon = findFieldColon(json, field);
        if (colon < 0) {
            return defaultValue;
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        int end = start;
        if (end < json.length() && json.charAt(end) == '-') {
            end++;
        }
        int digitsStart = end;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == digitsStart) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(json.substring(start, end));
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }
}
