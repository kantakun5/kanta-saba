package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-287: 生活職ガイドフックは ACCEPTED のときのみ呼ばれる（Bukkit 未起動の単体テストでは
 * AdventureGuideSignals の配送先が無いためソース契約で固定する）。
 */
class AdventureGuideHookSourceContractTest {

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
    void lifeHookFiresOnlyOnAcceptedInBothEntryPoints() throws Exception {
        String code =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/life/activity/LifeActivityService.java"),
                        StandardCharsets.UTF_8);
        assertEquals(1, count(code, "AdventureGuideSteps.CH3_LIFE"));
        assertTrue(
                code.contains(
                        "AdventureGuideSignals.markStep(event.playerId(), AdventureGuideSteps.CH3_LIFE)"),
                "CH3_LIFE は event.playerId() を UUID 版へ直接渡す");
        assertTrue(
                !code.contains("Bukkit.getPlayer(event.playerId())"),
                "CH3_LIFE はオンライン確認で取りこぼしてはならない");
        assertEquals(2, count(code, "result.status() == ActivityRecordStatus.ACCEPTED"));
        assertEquals(2, count(code, "markGuideLifeStep(event);"));
        int guard = code.indexOf("result.status() == ActivityRecordStatus.ACCEPTED");
        int call = code.indexOf("markGuideLifeStep(event);", guard);
        assertTrue(guard >= 0 && call > guard, "ACCEPTED 判定後にのみ markStep する");
    }
}
