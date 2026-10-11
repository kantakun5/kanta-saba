package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

record RolledAffix(AffixKind kind, int percent) {}

record AffixRecord(Rarity rarity, List<RolledAffix> affixes) {
    AffixRecord {
        if (rarity == null) {
            throw new IllegalArgumentException("rarity");
        }
        affixes = List.copyOf(affixes);
    }

    String encodeBody() {
        StringBuilder builder = new StringBuilder();
        for (RolledAffix affix : affixes) {
            if (!builder.isEmpty()) {
                builder.append(',');
            }
            builder.append(affix.kind().id()).append('=').append(affix.percent());
        }
        return builder.toString();
    }

    static AffixRecord decode(String rarityId, String body) {
        Rarity rarity = Rarity.byId(rarityId);
        if (rarity == null || body == null || body.isBlank()) {
            return null;
        }
        ArrayList<RolledAffix> affixes = new ArrayList<>();
        EnumSet<AffixKind> seen = EnumSet.noneOf(AffixKind.class);
        for (String part : body.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            AffixKind kind = AffixKind.byId(part.substring(0, eq));
            if (kind == null || !seen.add(kind)) {
                continue;
            }
            int percent;
            try {
                percent = Integer.parseInt(part.substring(eq + 1).trim());
            } catch (NumberFormatException ex) {
                continue;
            }
            affixes.add(new RolledAffix(kind, percent));
        }
        if (affixes.isEmpty()) {
            return null;
        }
        return new AffixRecord(rarity, affixes);
    }
}
