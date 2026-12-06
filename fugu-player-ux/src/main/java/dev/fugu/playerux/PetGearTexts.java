package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Player-facing pet gear and RPG UI strings. */
public final class PetGearTexts {
    public static final String HELP_1 = "ペット: /pet で管理ハブ、飼いペットを Shift+右クリック（素手）で装備画面";
    public static final String HELP_2 = "アレイ(アメジストの欠片)/ウーパー(熱帯魚)は Shift+右クリ契約。下ろしは Shift+F。馬系は非対応。";
    public static final String NOT_OWNER = "それはあなたのペットではありません";
    public static final String HORSE_EXCLUDED = "馬系はペット装備・運搬の対象外です";
    public static final String CARRIED = "ペットを抱っこしました（Shift+F で下ろす）";
    public static final String DISMOUNTED = "ペットを下ろしました";
    public static final String SUMMARY_NAME = "ペットの能力サマリー";
    public static final String NO_ARMOR = "防具: なし";
    public static final String NO_WEAPON = "武器: なし";
    public static final String WEAPON_SPECIES = "武器を持てるのは狼・狐・猫・ウーパールーパーだけです";
    public static final String WEAPON_UNUSABLE = "武器: このペットは使えない";
    public static final String COMBAT_OFF = "防具: オフ";
    public static final String WEAPON_OFF = "武器: オフ";
    public static final TextColor CHEST_TITLE_COLOR = TextColor.color(0x3F3F3F);

    private static final Map<String, String> EXACT_MATERIAL_NAMES = Map.ofEntries(
            Map.entry("TURTLE_HELMET", "カメの甲羅"),
            Map.entry("WOLF_ARMOR", "オオカミの鎧"),
            Map.entry("SADDLE", "鞍"),
            Map.entry("MACE", "メイス"),
            Map.entry("TRIDENT", "トライデント"),
            Map.entry("SHIELD", "盾"),
            Map.entry("BOW", "弓"),
            Map.entry("CROSSBOW", "クロスボウ"),
            Map.entry("ELYTRA", "エリトラ"),
            Map.entry("FISHING_ROD", "釣竿"),
            Map.entry("SHEARS", "ハサミ"),
            Map.entry("FLINT_AND_STEEL", "火打石と打ち金"),
            Map.entry("BRUSH", "ブラシ"),
            Map.entry("SPYGLASS", "望遠鏡"),
            Map.entry("TOTEM_OF_UNDYING", "不死のトーテム"),
            Map.entry("CARVED_PUMPKIN", "くり抜かれたカボチャ"),
            Map.entry("BONE", "骨"),
            Map.entry("AMETHYST_SHARD", "アメジストの欠片"),
            Map.entry("TROPICAL_FISH", "熱帯魚"),
            Map.entry("TROPICAL_FISH_BUCKET", "熱帯魚入りバケツ"),
            Map.entry("SWEET_BERRIES", "スイートベリー"),
            Map.entry("GLOW_BERRIES", "ヒカリベリー"),
            Map.entry("COD", "生鱈"),
            Map.entry("SALMON", "生鮭"),
            Map.entry("WHEAT_SEEDS", "小麦の種"));

    private static final List<Map.Entry<String, String>> MATERIAL_PREFIXES = List.of(
            Map.entry("NETHERITE_", "ネザライトの"),
            Map.entry("DIAMOND_", "ダイヤモンドの"),
            Map.entry("GOLDEN_", "金の"),
            Map.entry("IRON_", "鉄の"),
            Map.entry("COPPER_", "銅の"),
            Map.entry("CHAINMAIL_", "チェーンの"),
            Map.entry("LEATHER_", "革の"),
            Map.entry("STONE_", "石の"),
            Map.entry("WOODEN_", "木の"));

    private static final List<Map.Entry<String, String>> MATERIAL_SUFFIXES = List.of(
            Map.entry("_CHESTPLATE", "チェストプレート"),
            Map.entry("_LEGGINGS", "レギンス"),
            Map.entry("_HELMET", "ヘルメット"),
            Map.entry("_BOOTS", "ブーツ"),
            Map.entry("_PICKAXE", "ツルハシ"),
            Map.entry("_SHOVEL", "シャベル"),
            Map.entry("_SWORD", "剣"),
            Map.entry("_SPEAR", "槍"),
            Map.entry("_AXE", "斧"),
            Map.entry("_HOE", "クワ"),
            Map.entry("_HORSE_ARMOR", "馬鎧"));

    private final PetGearSettings settings;

    public PetGearTexts(PetGearSettings settings) {
        this.settings = settings;
    }

    public static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    public Component title(Entity pet) {
        Component name = pet.customName();
        String plainName = name == null
                ? ""
                : PlainTextComponentSerializer.plainText().serialize(name).trim();
        if (plainName.isEmpty()) {
            plainName = PetSpecies.speciesDisplayName(pet.getType());
        }
        return title(plainName);
    }

    public static Component title(String petName) {
        String safeName = petName == null ? "" : petName.trim();
        return Component.text("ペット装備｜" + safeName, CHEST_TITLE_COLOR)
                .decoration(TextDecoration.BOLD, false)
                .decoration(TextDecoration.ITALIC, false);
    }

    public Component helpLine1() {
        return Component.text(HELP_1);
    }

    public Component helpLine2() {
        return Component.text(HELP_2);
    }

    public List<Component> commandHelpLines() {
        return List.of(
                plain("=== ペット管理コマンド (/pet) ===", NamedTextColor.GOLD),
                plain("/pet — ペット管理画面（Companion UI / 54枠ハブ）を開く", NamedTextColor.WHITE),
                plain("/pet classic [on|off] — 非Mod 54枠チェストハブを開く / Companionに戻す", NamedTextColor.GRAY),
                plain("/pet call [名前] — ペットを足元に呼び寄せる（CD 15秒）", NamedTextColor.GRAY),
                plain("/pet revive [名前] — 「魂の結晶」×1で魂控えから蘇生（CD 30秒）", NamedTextColor.GRAY),
                plain("/pet hud [on|off] — Companion同行ミニHUDのON/OFF切替", NamedTextColor.GRAY),
                plain("直接操作: Shift+素手右クリック=装備画面 / Shift+おやつ=給餌 / Shift+F=抱っこ・リュック解除", NamedTextColor.AQUA),
                plain("契約: アレイ=アメジストの欠片 / ウーパー=熱帯魚（バケツ） / 熱帯魚=コンブ・シーピクルス・名札 を Shift+右クリック", NamedTextColor.AQUA));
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
            case WEAPON -> "武器には剣・斧・メイス・槍だけ入ります";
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
                slot == PetGearSlot.WEAPON ? "持てるのは狼・狐・猫・ウーパーだけ" : "受けるダメージを減らす";
        String first =
                switch (slot) {
                    case HEAD -> "入るもの: ヘルメット";
                    case CHEST -> "入るもの: チェストプレート";
                    case LEGS -> "入るもの: レギンス";
                    case WEAPON -> "入るもの: 剣・斧・メイス・槍";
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

    public static String affixSummaryLine(ItemStack piece) {
        String body = PetGearItems.affixBody(piece);
        if (body == null || body.isBlank()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        int atk = PetAffixBody.attackPercent(body);
        int def = PetAffixBody.defensePercent(body);
        int hp = PetAffixBody.healthPercent(body);
        int kb = PetAffixBody.knockbackPercent(body);
        int crit = PetAffixBody.critPercent(body);
        if (atk > 0) parts.add("攻撃+" + atk + "%");
        if (def > 0) parts.add("防御+" + def + "%");
        if (hp > 0) parts.add("HP+" + hp + "%");
        if (kb > 0) parts.add("KB耐性+" + kb + "%");
        if (crit > 0) parts.add("会心+" + crit + "%");
        return parts.isEmpty() ? "" : "[付加] " + String.join(" / ", parts);
    }

    public static String itemDisplayName(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                String plain = PlainTextComponentSerializer.plainText().serialize(meta.displayName()).trim();
                if (!plain.isEmpty()) {
                    return plain;
                }
            }
        }
        return japaneseMaterialName(stack.getType());
    }

    /** Returns a localized Japanese Minecraft item name for pet gear, tools, and common items. */
    public static String japaneseMaterialName(Material material) {
        if (material == null) {
            return "";
        }
        return japaneseMaterialName(material.name());
    }

    public static String japaneseMaterialName(String materialName) {
        if (materialName == null || materialName.isBlank() || materialName.endsWith("AIR")) {
            return "";
        }
        String exact = EXACT_MATERIAL_NAMES.get(materialName);
        if (exact != null) {
            return exact;
        }
        for (var prefix : MATERIAL_PREFIXES) {
            if (materialName.startsWith(prefix.getKey())) {
                String rest = materialName.substring(prefix.getKey().length() - 1);
                for (var suffix : MATERIAL_SUFFIXES) {
                    if (rest.equals(suffix.getKey())) {
                        return prefix.getValue() + suffix.getValue();
                    }
                }
                break;
            }
        }
        return materialName;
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

    public Component tooFar() {
        return plain("ペットが遠すぎます（24m以内で操作してください）", NamedTextColor.RED);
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
