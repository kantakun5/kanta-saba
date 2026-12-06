package dev.fugu.paper.claim;

import dev.fugu.paper.ticket.GachaTicketItems;
import dev.fugu.paper.ticket.GachaTicketRarity;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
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
        if (parsed == null) {
            return Optional.empty();
        }
        if (parsed.itemB64() != null && !parsed.itemB64().isBlank()) {
            ItemStack stack = deserializeItemB64(parsed.itemB64());
            if (stack == null) {
                return Optional.empty();
            }
            int serializedAmount = Math.max(1, stack.getAmount());
            int desiredCount =
                    resolveDeserializedCount(
                            serializedAmount, parsed.countSpecified(), parsed.count());
            stack.setAmount(Math.min(desiredCount, Math.max(1, stack.getMaxStackSize())));
            return Optional.of(stack);
        }
        Optional<ItemStack> templateOpt = createTemplateStack(parsed);
        if (templateOpt.isEmpty()) {
            return Optional.empty();
        }
        ItemStack template = templateOpt.get();
        int desiredCount = Math.max(1, parsed.count());
        template.setAmount(Math.min(desiredCount, Math.max(1, template.getMaxStackSize())));
        return Optional.of(template);
    }

    public static List<ItemStack> toItemStacks(Parsed parsed) {
        if (parsed == null) {
            return List.of();
        }
        if (parsed.itemB64() != null && !parsed.itemB64().isBlank()) {
            ItemStack stack = deserializeItemB64(parsed.itemB64());
            if (stack == null) {
                return List.of();
            }
            int serializedAmount = Math.max(1, stack.getAmount());
            int desiredCount =
                    resolveDeserializedCount(
                            serializedAmount, parsed.countSpecified(), parsed.count());
            return splitToStacks(stack, desiredCount);
        }
        Optional<ItemStack> templateOpt = createTemplateStack(parsed);
        if (templateOpt.isEmpty()) {
            return List.of();
        }
        return splitToStacks(templateOpt.get(), Math.max(1, parsed.count()));
    }

    static int resolveDeserializedCount(
            int serializedAmount, boolean countSpecified, int parsedCount) {
        int safeSerialized = Math.max(1, serializedAmount);
        if (countSpecified && !(parsedCount == 1 && safeSerialized > 1)) {
            return Math.max(1, parsedCount);
        }
        return safeSerialized;
    }

    static List<Integer> splitStackCounts(int totalCount, int maxStackSize) {
        if (totalCount <= 0) {
            return List.of();
        }
        int step = Math.max(1, maxStackSize);
        ArrayList<Integer> counts = new ArrayList<>();
        int remaining = totalCount;
        while (remaining > 0) {
            int part = Math.min(remaining, step);
            counts.add(part);
            remaining -= part;
        }
        return List.copyOf(counts);
    }

    private static ItemStack deserializeItemB64(String itemB64) {
        try {
            byte[] bytes = Base64.getDecoder().decode(itemB64);
            ItemStack stack = ItemStack.deserializeBytes(bytes);
            if (stack != null && !stack.getType().isAir()) {
                return stack;
            }
        } catch (RuntimeException ignored) {
            // malformed custom payload; fall through to null
        }
        return null;
    }

    private static Optional<ItemStack> createTemplateStack(Parsed parsed) {
        Optional<GachaTicketRarity> ticket = parsed.gachaTicket();
        if (ticket.isPresent()) {
            return Optional.of(GachaTicketItems.create(ticket.get(), 1));
        }
        return parsed.material().map(m -> new ItemStack(m, 1));
    }

    private static List<ItemStack> splitToStacks(ItemStack template, int totalCount) {
        int maxStack = Math.max(1, template.getMaxStackSize());
        List<Integer> counts = splitStackCounts(totalCount, maxStack);
        if (counts.isEmpty()) {
            return List.of();
        }
        ArrayList<ItemStack> stacks = new ArrayList<>(counts.size());
        for (int amount : counts) {
            ItemStack copy = template.clone();
            copy.setAmount(amount);
            stacks.add(copy);
        }
        return List.copyOf(stacks);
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
