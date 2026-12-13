package dev.fugu.lounge.core;

import java.util.Locale;

/** Installed lounge furniture / game station types. */
public enum LoungeType {
    BILLIARDS("billiards", "ビリヤード台"),
    DARTS("darts", "ダーツボード"),
    CARD_TABLE("card_table", "カードテーブル"),
    POKER_TABLE("poker_table", "ポーカーテーブル"),
    ROULETTE_TABLE("roulette_table", "ルーレットテーブル"),
    BLACKJACK_TABLE("blackjack_table", "ブラックジャックテーブル"),
    LIFE_GAME_TABLE("life_game_table", "フグ人生ゲーム卓");

    private final String key;
    private final String displayName;

    LoungeType(String key, String displayName) {
        this.key = key;
        this.displayName = displayName;
    }

    public String key() {
        return key;
    }

    public String displayName() {
        return displayName;
    }

    public static LoungeType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "BILLIARDS", "POOL", "TABLE" -> BILLIARDS;
            case "DARTS", "DART", "DARTBOARD" -> DARTS;
            case "CARD", "CARD_TABLE", "CARDS", "UNO", "TRUMP" -> CARD_TABLE;
            case "POKER", "POKER_TABLE", "HOLDEM" -> POKER_TABLE;
            case "ROULETTE", "ROULETTE_TABLE", "RL", "WHEEL" -> ROULETTE_TABLE;
            case "BLACKJACK", "BLACKJACK_TABLE", "BJ" -> BLACKJACK_TABLE;
            case "LIFE", "LIFEGAME", "LIFE_GAME", "LIFE_GAME_TABLE", "FUGULIFE" -> LIFE_GAME_TABLE;
            default -> null;
        };
    }
}
