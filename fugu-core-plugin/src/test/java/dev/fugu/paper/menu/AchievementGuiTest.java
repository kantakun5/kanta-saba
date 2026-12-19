package dev.fugu.paper.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.util.List;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class AchievementGuiTest {
    @Test
    void categoriesAppendGuideAfterExistingOrder() throws Exception {
        Field field = AchievementGui.class.getDeclaredField("CATEGORIES");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> categories = (List<String>) field.get(null);
        assertEquals(
                List.of("story", "adventure", "nether", "end", "husbandry", "guide"), categories);
    }

    @Test
    void guideCategoryUsesCompassIcon() {
        assertEquals(Material.COMPASS, AchievementGui.icon("guide"));
        assertEquals(Material.WHEAT, AchievementGui.icon("husbandry"));
        assertEquals(Material.BOOK, AchievementGui.icon("unknown"));
    }
}
