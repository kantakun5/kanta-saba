package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class FxParseTest {
    @Test
    void bojKeepsTheLatestNumberAndSkipsNulls() {
        String json =
                "{\"STATUS\":200,\"RESULTSET\":[{\"SERIES_CODE\":\"FXERD04\",\"VALUES\":{"
                        + "\"SURVEY_DATES\":[20261006,20261007,20261008],"
                        + "\"VALUES\":[158.12,159.7,null]}}]}";
        FxPrint print = BojFx.parse(json);
        assertEquals("159.7", print.token());
        assertEquals(1_597_000L, print.rateScaled());
        assertEquals("2026-10-07", print.observationDate());
        assertEquals(BojFx.tokyo1700(20261007), print.quotedAtMs());
    }

    @Test
    void bojRejectsAFailedStatus() {
        assertNull(BojFx.parse("{\"STATUS\":400,\"RESULTSET\":[]}"));
    }

    @Test
    void ecbUsesTheJpySeriesOnly() {
        String xml =
                "<Cube time='2026-10-08'><Cube currency='JPY' rate='176.10'/></Cube>"
                        + "<Cube time='2026-10-09'>"
                        + "<Cube currency='USD' rate='1.1206'/>"
                        + "<Cube currency='JPY' rate='177.34'/>"
                        + "</Cube>";
        FxPrint print = EcbFx.parseDailyXml(xml);
        assertEquals("177.34", print.token());
        assertEquals(1_773_400L, print.rateScaled());
        assertEquals(EcbFx.berlin1600(LocalDate.parse("2026-10-09")), print.quotedAtMs());
    }

    @Test
    void frankfurterFallbackReadsTheEcbShapedJson() {
        FxPrint print =
                EcbFx.parseFrankfurter(
                        "{\"amount\":1.0,\"base\":\"EUR\",\"date\":\"2026-10-09\",\"rates\":{\"JPY\":177.34}}");
        assertEquals("177.34", print.token());
        assertEquals("2026-10-09", print.observationDate());
    }

    @Test
    void bojRejectsZeroNegativeExtremeAndMalformedValues() {
        String header = "{\"STATUS\":200,\"RESULTSET\":[{\"SERIES_CODE\":\"FXERD04\",\"VALUES\":{";
        assertNull(BojFx.parse(header + "\"SURVEY_DATES\":[20261007],\"VALUES\":[0]}}]}"));
        assertNull(BojFx.parse(header + "\"SURVEY_DATES\":[20261007],\"VALUES\":[-158.12]}}]}"));
        assertNull(BojFx.parse(header + "\"SURVEY_DATES\":[20261007],\"VALUES\":[0.5]}}]}"));
        assertNull(BojFx.parse(header + "\"SURVEY_DATES\":[20261007],\"VALUES\":[99999]}}]}"));
        assertNull(BojFx.parse(header + "\"SURVEY_DATES\":[20261007],\"VALUES\":[\"NaN\"]}}]}"));
        assertNull(BojFx.parse(header + "\"SURVEY_DATES\":[20261345],\"VALUES\":[158.12]}}]}"));
    }

    @Test
    void ecbAndFrankfurterRejectInvalidExtremeAndMalformedRates() {
        assertNull(EcbFx.parseDailyXml("<Cube time='2026-10-09'><Cube currency='JPY' rate='NaN'/></Cube>"));
        assertNull(EcbFx.parseDailyXml("<Cube time='2026-10-09'><Cube currency='JPY' rate='0'/></Cube>"));
        assertNull(EcbFx.parseDailyXml("<Cube time='2026-10-09'><Cube currency='JPY' rate='-10'/></Cube>"));
        assertNull(EcbFx.parseDailyXml("<Cube time='2026-10-09'><Cube currency='JPY' rate='0.5'/></Cube>"));
        assertNull(EcbFx.parseDailyXml("<Cube time='2026-10-09'><Cube currency='JPY' rate='10001'/></Cube>"));
        assertNull(EcbFx.parseDailyXml("<Cube time='not-a-date'><Cube currency='JPY' rate='177.34'/></Cube>"));
        assertNull(
                EcbFx.parseFrankfurter(
                        "{\"amount\":1.0,\"base\":\"EUR\",\"date\":\"2026-10-09\",\"rates\":{\"JPY\":0}}"));
        assertNull(
                EcbFx.parseFrankfurter(
                        "{\"amount\":1.0,\"base\":\"EUR\",\"date\":\"2026-10-09\",\"rates\":{\"JPY\":999999}}"));
    }
}
