package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;

class AchievementRewardCommandTest {
    @Test
    void categoriesAppendGuideAfterExistingOrder() throws Exception {
        Field field = AchievementRewardCommand.class.getDeclaredField("CATEGORIES");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> categories = (List<String>) field.get(null);
        assertEquals(
                List.of("story", "adventure", "nether", "end", "husbandry", "guide"), categories);
    }
}
