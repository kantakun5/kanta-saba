package dev.fugu.discord.hub.summary;

import dev.fugu.api.summary.LifeKind;

/** Short Japanese lines for summary events. Blank detail falls back to the kind. */
public final class LifeText {
    private LifeText() {}

    public static String line(LifeKind kind, String detail) {
        String clean = ChatLog.clean(detail, 256);
        if (!clean.isEmpty()) {
            return clean;
        }
        if (kind == null) {
            return "出来事があった";
        }
        return switch (kind) {
            case TICKET -> "誰かがレアチケットを手に入れた";
            case GACHA_RARE -> "誰かがガチャでレアを引いた";
            case ACHIEVEMENT -> "誰かが実績を達成した";
            case AUCTION_WON -> "誰かがオークションを落札した";
            case CRAFT_EPIC -> "誰かがエピック以上を作った";
        };
    }

    public static String ticket(String playerName, boolean rareOrAbove) {
        String name = name(playerName);
        return rareOrAbove ? name + "がレアチケットを手に入れた" : name + "がチケットを手に入れた";
    }

    public static String gachaRare(String playerName) {
        return name(playerName) + "がガチャでレアを引いた";
    }

    public static String auctionWon(String playerName) {
        return name(playerName) + "がオークションを落札した";
    }

    public static String craftEpic(String playerName, String rarityName) {
        String rarity = rarityName == null || rarityName.isBlank() ? "エピック" : rarityName.strip();
        return name(playerName) + "が" + rarity + "の装備を作った";
    }

    static String name(String playerName) {
        String clean = ChatLog.clean(playerName, 48);
        return clean.isEmpty() ? "誰か" : clean;
    }
}
