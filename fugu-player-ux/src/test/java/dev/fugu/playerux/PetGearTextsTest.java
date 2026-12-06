package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class PetGearTextsTest {
    @Test
    void japaneseMaterialNamesCoverPetGearToolsAndMiscItems() {
        assertEquals("ダイヤモンドのヘルメット", PetGearTexts.japaneseMaterialName(Material.DIAMOND_HELMET));
        assertEquals("鉄のチェストプレート", PetGearTexts.japaneseMaterialName(Material.IRON_CHESTPLATE));
        assertEquals("ダイヤモンドの剣", PetGearTexts.japaneseMaterialName(Material.DIAMOND_SWORD));
        assertEquals("金のヘルメット", PetGearTexts.japaneseMaterialName(Material.GOLDEN_HELMET));
        assertEquals("ネザライトのレギンス", PetGearTexts.japaneseMaterialName(Material.NETHERITE_LEGGINGS));
        assertEquals("革のブーツ", PetGearTexts.japaneseMaterialName(Material.LEATHER_BOOTS));
        assertEquals("チェーンのチェストプレート", PetGearTexts.japaneseMaterialName(Material.CHAINMAIL_CHESTPLATE));
        assertEquals("銅のヘルメット", PetGearTexts.japaneseMaterialName(Material.COPPER_HELMET));
        assertEquals("木の斧", PetGearTexts.japaneseMaterialName(Material.WOODEN_AXE));
        assertEquals("石のツルハシ", PetGearTexts.japaneseMaterialName(Material.STONE_PICKAXE));
        assertEquals("鉄のシャベル", PetGearTexts.japaneseMaterialName(Material.IRON_SHOVEL));
        assertEquals("ダイヤモンドのクワ", PetGearTexts.japaneseMaterialName(Material.DIAMOND_HOE));
        assertEquals("カメの甲羅", PetGearTexts.japaneseMaterialName(Material.TURTLE_HELMET));
        assertEquals("オオカミの鎧", PetGearTexts.japaneseMaterialName(Material.WOLF_ARMOR));
        assertEquals("メイス", PetGearTexts.japaneseMaterialName(Material.MACE));
        assertEquals("トライデント", PetGearTexts.japaneseMaterialName(Material.TRIDENT));
        assertEquals("鉄の槍", PetGearTexts.japaneseMaterialName(Material.IRON_SPEAR));
        assertEquals("ネザライトの槍", PetGearTexts.japaneseMaterialName(Material.NETHERITE_SPEAR));
        assertEquals("鞍", PetGearTexts.japaneseMaterialName(Material.SADDLE));
        assertEquals("ダイヤモンドの馬鎧", PetGearTexts.japaneseMaterialName(Material.DIAMOND_HORSE_ARMOR));
        assertEquals("", PetGearTexts.japaneseMaterialName(Material.AIR));
        assertEquals("", PetGearTexts.japaneseMaterialName((Material) null));
    }

    @Test
    void chestGuiTitlesUseVanillaCharcoalAndFullWidthSeparator() {
        TextColor expectedCharcoal = TextColor.color(0x3F3F3F);

        Component gearTitle = PetGearTexts.title("ポチ");
        String plainGearTitle = PlainTextComponentSerializer.plainText().serialize(gearTitle);
        assertEquals("ペット装備｜ポチ", plainGearTitle);
        assertTrue(plainGearTitle.contains("ペット装備"));
        assertTrue(plainGearTitle.contains("ポチ"));
        assertFalse(plainGearTitle.contains("—"));
        assertEquals(expectedCharcoal, gearTitle.color());
        assertNotEquals(NamedTextColor.GOLD, gearTitle.color());
        assertEquals(TextDecoration.State.FALSE, gearTitle.decoration(TextDecoration.BOLD));
        assertEquals(TextDecoration.State.FALSE, gearTitle.decoration(TextDecoration.ITALIC));

        String plainHubTitle = PlainTextComponentSerializer.plainText().serialize(PetHubGui.TITLE);
        assertEquals("ペット管理ハブ", plainHubTitle);
        assertEquals(expectedCharcoal, PetHubGui.TITLE.color());
        assertNotEquals(NamedTextColor.GOLD, PetHubGui.TITLE.color());
        assertEquals(TextDecoration.State.FALSE, PetHubGui.TITLE.decoration(TextDecoration.ITALIC));
    }

    @Test
    void hubGuideAndGearSummaryLoreUseCleanPlayerCopy() {
        String armorLine = PetGearGui.armorAffixSummaryLine(10, 8, 12);
        assertTrue(armorLine.contains("防御+10%"));
        assertFalse(armorLine.contains("B-160"));

        String weaponLine = PetGearGui.weaponAffixSummaryLine(15);
        assertTrue(weaponLine.contains("会心 +15%"));
        assertFalse(weaponLine.contains("B-160"));

        List<String> guide = PetHubGui.guideLore().stream()
                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                .toList();
        assertTrue(guide.stream().anyMatch(line -> line.contains("Shift+素手右クリック")));
        assertTrue(guide.stream().anyMatch(line -> line.contains("（バケツ）")));
        assertFalse(guide.stream().anyMatch(line -> line.contains("(バケツ)")));
        assertFalse(guide.stream().anyMatch(line -> line.contains("右クリ:") || line.endsWith("右クリ")));
    }
}
