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

    @Test
    void bojParseSeriesReturnsChronologicalNonNullObservations() {
        String json =
                "{\"STATUS\":200,\"RESULTSET\":[{\"SERIES_CODE\":\"FXERD04\",\"VALUES\":{"
                        + "\"SURVEY_DATES\":[20261008,20261006,20261007,20261009],"
                        + "\"VALUES\":[null,158.12,159.7,160.05]}}]}";
        var series = BojFx.parseSeries(json);
        assertEquals(3, series.size());
        assertEquals("2026-10-06", series.get(0).observationDate());
        assertEquals("158.12", series.get(0).token());
        assertEquals("2026-10-07", series.get(1).observationDate());
        assertEquals("2026-10-09", series.get(2).observationDate());
        assertEquals("160.05", series.get(2).token());
    }

    @Test
    void ecbParseHistoryXmlSortsAscendingAndSupportsEurUsdParityAndDoubleQuotes() {
        String xml =
                "<Cube><Cube time=\"2026-10-09\">"
                        + "<Cube currency=\"USD\" rate=\"0.9850\"/>"
                        + "<Cube rate=\"177.34\" currency=\"JPY\"/>"
                        + "</Cube><Cube time='2026-10-07'>"
                        + "<Cube currency='USD' rate='1.0845'/>"
                        + "<Cube currency='JPY' rate='175.10'/>"
                        + "</Cube></Cube>";
        var jpy = EcbFx.parseHistoryXml(xml, "JPY");
        var usd = EcbFx.parseHistoryXml(xml, "USD");
        assertEquals(2, jpy.size());
        assertEquals("2026-10-07", jpy.get(0).observationDate());
        assertEquals("175.10", jpy.get(0).token());
        assertEquals("2026-10-09", jpy.get(1).observationDate());
        assertEquals("177.34", jpy.get(1).token());

        assertEquals(2, usd.size());
        assertEquals("2026-10-07", usd.get(0).observationDate());
        assertEquals(10_845L, usd.get(0).rateScaled());
        assertEquals("2026-10-09", usd.get(1).observationDate());
        assertEquals("0.9850", usd.get(1).token());
        assertEquals(9_850L, usd.get(1).rateScaled());

        // Out-of-bounds EURUSD (< 0.5 or > 5.0) is rejected
        assertEquals(0, EcbFx.parseHistoryXml("<Cube time='2026-10-09'><Cube currency='USD' rate='0.49'/></Cube>", "USD").size());
        assertEquals(0, EcbFx.parseHistoryXml("<Cube time='2026-10-09'><Cube currency='USD' rate='5.01'/></Cube>", "USD").size());
    }

    @Test
    void frankfurterParsesBothJpyAndUsdFromSinglePayload() {
        String json = "{\"amount\":1.0,\"base\":\"EUR\",\"date\":\"2026-10-09\",\"rates\":{\"JPY\":177.34,\"USD\":1.0925}}";
        FxPrint jpy = EcbFx.parseFrankfurter(json, "JPY");
        FxPrint usd = EcbFx.parseFrankfurter(json, "USD");
        assertEquals("177.34", jpy.token());
        assertEquals("1.0925", usd.token());
        assertEquals(10_925L, usd.rateScaled());
    }
}
