package dev.fugu.playerux;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.entity.Entity;

/**
 * Player-facing pet gear strings. Wording is from {@code docs/design/PET-GEAR-COPY.md}.
 * A few refusal lines for full inventories and a second viewer are not in that file.
 */
public final class PetGearTexts {
    public static final String HELP_1 = "ペット: 飼いならしたペットを Shift+右クリック（素手）で装備画面";
    public static final String HELP_2 = "抱っこと下ろしは装備画面のボタンから。下ろしは Shift+F。馬系は非対応。";
    public static final String HELP_3 = "スニーク＋素手右クリックで装備・強化画面、/pet upgrade で周囲 12m のペットを直接強化できます。";
    public static final String NOT_OWNER = "それはあなたのペットではありません";
    public static final String HORSE_EXCLUDED = "馬系はペット装備・運搬の対象外です";
    public static final String CARRIED = "ペットを抱っこしました（Shift+F で下ろす）";
    public static final String DISMOUNTED = "ペットを下ろしました";
    public static final String SUMMARY_NAME = "ペットの効果";
    public static final String NO_ARMOR = "防具: なし";
    public static final String NO_WEAPON = "武器: なし";
    public static final String WEAPON_SPECIES = "武器を持てるのは狼・狐・猫だけです";
    public static final String WEAPON_UNUSABLE = "武器: このペットは使えない";
    public static final String COMBAT_OFF = "防具: オフ";
    public static final String WEAPON_OFF = "武器: オフ";

    private final PetGearSettings settings;

    public PetGearTexts(PetGearSettings settings) {
        this.settings = settings;
    }

    public static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    public Component title(Entity pet) {
        Component name = pet.customName();
        if (name == null) {
            name = Component.translatable(pet.getType().translationKey());
        }
        return Component.text("ペット装備 \u2014 ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(name.color(NamedTextColor.GOLD)
                        .decoration(TextDecoration.BOLD, true)
                        .decoration(TextDecoration.ITALIC, false));
    }

    public Component helpLine1() {
        return Component.text(HELP_1);
    }

    public Component helpLine2() {
        return Component.text(HELP_2);
    }

    public Component helpLine3() {
        return Component.text(HELP_3);
    }

    public Component notOwner() {
        return plain(NOT_OWNER, NamedTextColor.RED);
    }

    public Component horseExcluded() {
        return plain(HORSE_EXCLUDED, NamedTextColor.RED);
    }

    public Component carried() {
        return plain(CARRIED, NamedTextColor.WHITE);
    }

    public Component dismounted() {
        return plain(DISMOUNTED, NamedTextColor.WHITE);
    }

    public Component rejected(PetGearSlot slot) {
        return plain(rejectedText(slot), NamedTextColor.RED);
    }

    public Component weaponSpecies() {
        return plain(WEAPON_SPECIES, NamedTextColor.RED);
    }

    public static String rejectedText(PetGearSlot slot) {
        return switch (slot) {
            case HEAD -> "頭にはヘルメットだけ入ります";
            case CHEST -> "胴にはチェストプレートだけ入ります";
            case LEGS -> "脚にはレギンスだけ入ります";
            case WEAPON -> "武器には剣と斧だけ入ります";
        };
    }

    public static String placeholderName(PetGearSlot slot) {
        return switch (slot) {
            case HEAD -> "頭の枠";
            case CHEST -> "胴の枠";
            case LEGS -> "脚の枠";
            case WEAPON -> "武器の枠";
        };
    }

    public static List<String> placeholderLore(PetGearSlot slot) {
        String second =
                slot == PetGearSlot.WEAPON ? "持てるのは狼・狐・猫だけ" : "受けるダメージを減らす";
        String first =
                switch (slot) {
                    case HEAD -> "入るもの: ヘルメット";
                    case CHEST -> "入るもの: チェストプレート";
                    case LEGS -> "入るもの: レギンス";
                    case WEAPON -> "入るもの: 剣・斧";
                };
        return List.of(first, second);
    }

    public static String armorPieceLine(double points, double toughness) {
        return "防具点 " + PetNumbers.format(points) + "、強靭 " + PetNumbers.format(toughness);
    }

    public static String weaponPieceLine(double bonus) {
        return "ペットの与ダメ +" + PetNumbers.format(bonus);
    }

    public static String weaponPieceLine(double bonus, boolean situational) {
        String line = weaponPieceLine(bonus);
        if (!situational) {
            return line;
        }
        return line + "（相手で増える）";
    }

    public String armorEffectLine(double points, double toughness) {
        return "防具: 防具点 " + PetNumbers.format(points) + "、強靭 " + PetNumbers.format(toughness);
    }

    public static String weaponEffectLine(double bonus) {
        return "武器: ペットの与ダメ +" + PetNumbers.format(bonus);
    }

    public List<String> effectLines(
            boolean hasArmor,
            double armorPoints,
            double toughness,
            boolean hasWeapon,
            boolean weaponUsable,
            double weaponBonus) {
        if (!settings.enabled()) {
            return List.of(COMBAT_OFF, WEAPON_OFF);
        }
        String armor = hasArmor ? armorEffectLine(armorPoints, toughness) : NO_ARMOR;
        String weapon;
        if (!hasWeapon) {
            weapon = NO_WEAPON;
        } else if (!weaponUsable) {
            weapon = WEAPON_UNUSABLE;
        } else {
            weapon = weaponEffectLine(weaponBonus);
        }
        return List.of(armor, weapon);
    }

    public Component died(Entity pet, int count) {
        Component name = pet.customName();
        if (name == null) {
            name = Component.translatable(pet.getType().translationKey());
        }
        return name.color(NamedTextColor.YELLOW)
                .decoration(TextDecoration.ITALIC, false)
                .append(plain(deathSuffix(count), NamedTextColor.YELLOW));
    }

    public static String deathSuffix(int count) {
        return " が倒れた。装備 " + count + " 個を足元に落とした";
    }

    public Component playersOnly() {
        return plain("プレイヤー専用コマンドです", NamedTextColor.RED);
    }

    public Component noPermission() {
        return plain("権限がありません (fugu.pet.use)", NamedTextColor.RED);
    }

    public Component alreadyOpen() {
        return plain("そのペットの装備画面はすでに開いています", NamedTextColor.RED);
    }

    public Component inventoryFull() {
        return plain("持ち物がいっぱいです", NamedTextColor.RED);
    }

    public Component slotFull() {
        return plain("その枠はふさがっています", NamedTextColor.RED);
    }

    public Component petGone() {
        return plain("そのペットはもういません", NamedTextColor.RED);
    }

    public Component carryFailed() {
        return plain("抱っこできませんでした", NamedTextColor.RED);
    }

    public Component handsFull() {
        return plain("すでに何かを抱っこしています", NamedTextColor.RED);
    }

    public Component unreadable() {
        return plain("装備データを読めませんでした", NamedTextColor.RED);
    }

    public Component saveFailed() {
        return plain("装備を保存できませんでした", NamedTextColor.RED);
    }
}
