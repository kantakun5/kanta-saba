package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-287: ガイドフックは成功確定点でのみ呼ばれる（Bukkit 未起動の単体テストでは実経路を実行
 * できないため、既存の BossStanceSignals ソース契約テストと同流儀で固定する）。
 */
class AdventureGuideHookSourceContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of(relative), StandardCharsets.UTF_8);
    }

    private static int count(String code, String needle) {
        int n = 0;
        int i = 0;
        while ((i = code.indexOf(needle, i)) >= 0) {
            n++;
            i += needle.length();
        }
        return n;
    }

    @Test
    void combatModeHookIsOnlyAfterActualModeChange() throws Exception {
        String code = read("src/main/java/dev/fugu/combat/CombatModeService.java");
        int changed = code.indexOf("data.mode(targetMode);");
        int hook = code.indexOf("AdventureGuideSteps.CH1_COMBAT_MODE");
        assertTrue(changed >= 0 && hook > changed, "モード実際に変更した後にのみ markStep する");
        assertEquals(1, count(code, "AdventureGuideSteps.CH1_COMBAT_MODE"));
    }

    @Test
    void skillHookIsOnlyAfterSuccessfulExecute() throws Exception {
        String code = read("src/main/java/dev/fugu/combat/SkillService.java");
        int executed = code.indexOf("if (!execute(player, definition, item, stats))");
        int hook = code.indexOf("AdventureGuideSteps.CH4_COMBAT_SKILL");
        assertTrue(executed >= 0 && hook > executed, "execute 成功後にのみ markStep する");
        assertEquals(1, count(code, "AdventureGuideSteps.CH4_COMBAT_SKILL"));
    }
}
