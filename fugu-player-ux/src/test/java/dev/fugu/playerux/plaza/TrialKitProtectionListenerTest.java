package dev.fugu.playerux.plaza;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * B-304 Fix-3: 練習キット保護の純判定網羅
 * （ホットバー数字キー／副手スワップ／DROP系／バンドル交差／外部トップ遮断・
 * 自インベントリ通常移動許可・アレイ手渡しのスニーク＋アメジスト限定許可）。
 */
class TrialKitProtectionListenerTest {

    private static final int CURSOR = 0;
    private static final int CURRENT = 1;
    private static final int HOTBAR = 2;
    private static final int OFFHAND = 3;

    private static boolean[] none() {
        return new boolean[4];
    }

    private static boolean[] only(int index) {
        boolean[] flags = new boolean[4];
        flags[index] = true;
        return flags;
    }

    private static boolean block(boolean shiftClick, String clickType, boolean clickedInTop,
            boolean topIsPersonalOwn, String topTypeName,
            boolean[] trial, boolean[] nested, boolean[] direct, boolean[] container) {
        return TrialKitProtectionListener.shouldBlockInventoryClick(
                shiftClick, clickType, clickedInTop, topIsPersonalOwn, topTypeName,
                trial[CURSOR], trial[CURRENT], trial[HOTBAR], trial[OFFHAND],
                nested[CURSOR], nested[CURRENT], nested[HOTBAR], nested[OFFHAND],
                direct[CURSOR], direct[CURRENT], direct[HOTBAR], direct[OFFHAND],
                container[CURSOR], container[CURRENT], container[HOTBAR], container[OFFHAND]);
    }

    /** 自インベントリ（PLAYER トップ）での通常クリックを想定する既定判定。 */
    private static boolean blockInOwnInventory(String clickType, boolean[] trial,
            boolean[] nested, boolean[] direct, boolean[] container) {
        return block(false, clickType, false, true, "PLAYER", trial, nested, direct, container);
    }

    // ------------------------------------------------------------------ personal top

    @Test
    void personalPlayerTopAllowsOnlyCraftingAndPlayerTypes() {
        assertTrue(TrialKitProtectionListener.isPersonalPlayerTopInventory("CRAFTING", true));
        assertTrue(TrialKitProtectionListener.isPersonalPlayerTopInventory("PLAYER", true));
        // エンダーチェストは holder が Player でも外部トップ扱い（型で拒否）。
        assertFalse(TrialKitProtectionListener.isPersonalPlayerTopInventory("ENDER_CHEST", true));
        assertFalse(TrialKitProtectionListener.isPersonalPlayerTopInventory("CHEST", true));
        assertFalse(TrialKitProtectionListener.isPersonalPlayerTopInventory("CHEST", false));
        assertFalse(TrialKitProtectionListener.isPersonalPlayerTopInventory("CRAFTING", false));
        assertFalse(TrialKitProtectionListener.isPersonalPlayerTopInventory("PLAYER", false));
        assertFalse(TrialKitProtectionListener.isPersonalPlayerTopInventory(null, true));
    }

    // ------------------------------------------------------------------ inventory click

    @Test
    void ownInventoryNormalSlotMoveIsAllowed() {
        // 現在スロットの trial 品を拾う（カーソルへ）。
        assertFalse(blockInOwnInventory("LEFT",
                only(CURRENT), none(), only(CURRENT), none()));
        // カーソルの trial 品を空きスロットへ置く。
        assertFalse(blockInOwnInventory("RIGHT",
                only(CURSOR), none(), only(CURSOR), none()));
        // ホットバー数字キーでの自インベントリ内スワップ（容器交差なし）。
        assertFalse(blockInOwnInventory("NUMBER_KEY",
                only(CURRENT), none(), only(CURRENT), none()));
        // 副手スワップでの trial の手持ち↔副手移動（容器なし・自内）。
        assertFalse(blockInOwnInventory("SWAP_OFFHAND",
                only(OFFHAND), none(), only(OFFHAND), none()));
        // trial を含まない通常クリックは常時許可。
        assertFalse(blockInOwnInventory("LEFT", none(), none(), none(), none()));
    }

    @Test
    void hotbarNumberKeyIntoExternalTopIsBlocked() {
        // チェストを開いてホットバー数字キーで trial を送り込む抜け道。
        assertTrue(block(false, "NUMBER_KEY", true, false, "CHEST",
                only(HOTBAR), none(), only(HOTBAR), none()));
        // エンダーチェスト（holder は Player だが型が ENDER_CHEST）も外部扱いで遮断。
        boolean enderIsPersonal = TrialKitProtectionListener
                .isPersonalPlayerTopInventory("ENDER_CHEST", true);
        assertTrue(block(false, "NUMBER_KEY", true, enderIsPersonal, "ENDER_CHEST",
                only(HOTBAR), none(), only(HOTBAR), none()));
        // 加工台トップ（自扱いでも processing 判定）への数字キー搬入も遮断。
        assertTrue(block(false, "NUMBER_KEY", true, true, "WORKBENCH",
                only(HOTBAR), none(), only(HOTBAR), none()));
    }

    @Test
    void swapOffhandIntoExternalTopIsBlocked() {
        assertTrue(block(false, "SWAP_OFFHAND", true, false, "CHEST",
                only(OFFHAND), none(), only(OFFHAND), none()));
        assertTrue(block(false, "SWAP_OFFHAND", true, false, "ENDER_CHEST",
                only(CURSOR), none(), only(CURSOR), none()));
    }

    @Test
    void dropClicksAreBlockedEvenInOwnInventory() {
        for (String clickType : new String[] {"DROP", "CONTROL_DROP",
                "WINDOW_BORDER_LEFT", "WINDOW_BORDER_RIGHT"}) {
            assertTrue(blockInOwnInventory(clickType,
                    only(CURRENT), none(), only(CURRENT), none()), clickType);
            assertTrue(blockInOwnInventory(clickType,
                    only(CURSOR), none(), only(CURSOR), none()), clickType);
        }
    }

    @Test
    void shiftClickAndNestedTrialAreBlockedEvenInOwnInventory() {
        assertTrue(block(true, "SHIFT_LEFT", false, true, "PLAYER",
                only(CURRENT), none(), only(CURRENT), none()));
        // 入れ子容器内 trial を含むスタック（直接タグでない）の移動は常に遮断。
        assertTrue(blockInOwnInventory("LEFT",
                only(CURSOR), only(CURSOR), none(), none()));
        assertTrue(blockInOwnInventory("NUMBER_KEY",
                only(HOTBAR), only(HOTBAR), none(), none()));
        assertTrue(blockInOwnInventory("SWAP_OFFHAND",
                only(OFFHAND), only(OFFHAND), none(), none()));
    }

    @Test
    void trialAndContainerCrossInSameClickIsBlocked() {
        // カーソルの trial をバンドルへ収納（自インベントリ内でも遮断）。
        assertTrue(blockInOwnInventory("RIGHT",
                only(CURSOR), none(), only(CURSOR), only(CURRENT)));
        // 空の容器カーソルで trial スタックをクリックする入替。
        assertTrue(blockInOwnInventory("LEFT",
                only(CURRENT), none(), only(CURRENT), only(CURSOR)));
        // ホットバー側が容器、現在スロットが trial の数字キー入替。
        assertTrue(blockInOwnInventory("NUMBER_KEY",
                only(CURRENT), none(), only(CURRENT), only(HOTBAR)));
        // 副手側が容器、カーソルが trial の F キースワップ。
        assertTrue(blockInOwnInventory("SWAP_OFFHAND",
                only(CURSOR), none(), only(CURSOR), only(OFFHAND)));
    }

    @Test
    void externalAndProcessingTopClicksAreBlocked() {
        // 通常クリックで trial をチェストへ入れる／取る。
        assertTrue(block(false, "LEFT", true, false, "CHEST",
                only(CURSOR), none(), only(CURSOR), none()));
        // かまど・金床等の加工台トップへの搬入。
        assertTrue(block(false, "LEFT", true, false, "FURNACE",
                only(CURSOR), none(), only(CURSOR), none()));
        assertTrue(block(false, "LEFT", true, true, "ANVIL",
                only(CURRENT), none(), only(CURRENT), none()));
    }

    @Test
    void noTrialInvolvedIsNeverBlocked() {
        assertFalse(block(true, "SHIFT_LEFT", true, false, "CHEST",
                none(), none(), none(), none()));
        assertFalse(block(false, "DROP", true, false, "CHEST",
                none(), none(), none(), only(CURRENT)));
    }

    // ------------------------------------------------------------------ allay handoff

    @Test
    void allayHandoffRules() {
        // 非スニーク時はアメジスト欠片でも常に遮断。
        assertTrue(TrialKitProtectionListener.blocksAllayHandoff(
                false, true, "AMETHYST_SHARD", "ALLAY"));
        assertTrue(TrialKitProtectionListener.blocksAllayHandoff(
                false, true, "WOODEN_AXE", "ALLAY"));
        // スニーク＋アメジスト欠片のみ契約へ通す。
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(
                true, true, "AMETHYST_SHARD", "ALLAY"));
        // スニークでも他アイテム（木の斧・フグ等）は遮断。
        assertTrue(TrialKitProtectionListener.blocksAllayHandoff(
                true, true, "WOODEN_AXE", "ALLAY"));
        assertTrue(TrialKitProtectionListener.blocksAllayHandoff(
                true, true, "PUFFERFISH", "ALLAY"));
        assertTrue(TrialKitProtectionListener.blocksAllayHandoff(
                true, true, null, "ALLAY"));
        // 非 trial・アレイ以外は遮断対象外。
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(
                false, false, "WOODEN_AXE", "ALLAY"));
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(
                true, false, "AMETHYST_SHARD", "ALLAY"));
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(
                false, true, "WOODEN_AXE", "WOLF"));
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(
                true, true, "WOODEN_AXE", null));
    }

    @Test
    void allayHandoffThreeArgCompatibilityIsKept() {
        assertTrue(TrialKitProtectionListener.blocksAllayHandoff(false, true, "ALLAY"));
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(true, true, "ALLAY"));
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(false, false, "ALLAY"));
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(false, true, "WOLF"));
    }

    // ------------------------------------------------------------------ throwable

    @Test
    void throwableMaterialsAreBlocked() {
        for (String material : new String[] {"SPLASH_POTION", "LINGERING_POTION",
                "EXPERIENCE_BOTTLE", "ENDER_PEARL", "SNOWBALL", "EGG", "TRIDENT",
                "WIND_CHARGE"}) {
            assertTrue(TrialKitProtectionListener.isBlockedThrowableMaterial(material),
                    material);
        }
        assertFalse(TrialKitProtectionListener.isBlockedThrowableMaterial("WOODEN_PICKAXE"));
        assertFalse(TrialKitProtectionListener.isBlockedThrowableMaterial("GLASS_BOTTLE"));
        assertFalse(TrialKitProtectionListener.isBlockedThrowableMaterial(null));
    }
}
