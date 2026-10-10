package dev.fugu.api.economy;

import java.util.List;
import java.util.Map;

/** Anonymous economy snapshot for external proposal workers (no player PII). */
public record AnonymousAggregateSnapshot(
        int schemaVersion,
        String deploymentId,
        String currencyId,
        long generatedEpochSec,
        long periodStartEpochSec,
        long periodEndEpochSec,
        int playerCount,
        long totalSupplyMinor,
        double gini,
        long balanceP50Minor,
        long balanceP90Minor,
        long sourceVolumeMinor,
        long sinkVolumeMinor,
        long transferVolumeMinor,
        double basketIndex,
        List<CatalogQuote> catalog,
        Map<String, Long> holdVolumeByReason,
        Map<String, Integer> operationCountByStatus,
        List<ItemFlow> itemFlows,
        List<ItemHolding> itemHoldings) {

    public static final int SCHEMA_VERSION = 4;

    public record CatalogQuote(String targetId, double price, long version) {}

    public record ItemFlow(
            String id, long buyQty, long sellQty, long buyMinor, long sellMinor, long trades) {}

    public record ItemHolding(String id, long players, long bags, long containers, long holders) {}

    public String toJson() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"schemaVersion\":").append(schemaVersion);
        sb.append(",\"deploymentId\":\"").append(esc(deploymentId)).append('"');
        sb.append(",\"currencyId\":\"").append(esc(currencyId)).append('"');
        sb.append(",\"generatedEpochSec\":").append(generatedEpochSec);
        sb.append(",\"periodStartEpochSec\":").append(periodStartEpochSec);
        sb.append(",\"periodEndEpochSec\":").append(periodEndEpochSec);
        sb.append(",\"playerCount\":").append(playerCount);
        sb.append(",\"totalSupplyMinor\":").append(totalSupplyMinor);
        sb.append(",\"gini\":").append(gini);
        sb.append(",\"balanceP50Minor\":").append(balanceP50Minor);
        sb.append(",\"balanceP90Minor\":").append(balanceP90Minor);
        sb.append(",\"sourceVolumeMinor\":").append(sourceVolumeMinor);
        sb.append(",\"sinkVolumeMinor\":").append(sinkVolumeMinor);
        sb.append(",\"transferVolumeMinor\":").append(transferVolumeMinor);
        sb.append(",\"basketIndex\":").append(basketIndex);
        sb.append(",\"catalog\":[");
        if (catalog != null) {
            for (int i = 0; i < catalog.size(); i++) {
                CatalogQuote q = catalog.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                sb.append("{\"id\":\"")
                        .append(esc(q.targetId()))
                        .append("\",\"p\":")
                        .append(q.price())
                        .append(",\"v\":")
                        .append(q.version())
                        .append('}');
            }
        }
        sb.append("],\"holdVolumeByReason\":{");
        boolean first = true;
        for (var e : holdVolumeByReason.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(esc(e.getKey())).append("\":").append(e.getValue());
        }
        sb.append("},\"operationCountByStatus\":{");
        first = true;
        for (var e : operationCountByStatus.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(esc(e.getKey())).append("\":").append(e.getValue());
        }
        sb.append("},\"itemFlows\":[");
        if (itemFlows != null) {
            for (int i = 0; i < itemFlows.size(); i++) {
                ItemFlow f = itemFlows.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                sb.append("{\"id\":\"")
                        .append(esc(f.id()))
                        .append("\",\"buyQty\":")
                        .append(f.buyQty())
                        .append(",\"sellQty\":")
                        .append(f.sellQty())
                        .append(",\"buyMinor\":")
                        .append(f.buyMinor())
                        .append(",\"sellMinor\":")
                        .append(f.sellMinor())
                        .append(",\"trades\":")
                        .append(f.trades())
                        .append('}');
            }
        }
        sb.append("],\"itemHoldings\":[");
        if (itemHoldings != null) {
            for (int i = 0; i < itemHoldings.size(); i++) {
                ItemHolding h = itemHoldings.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                sb.append("{\"id\":\"")
                        .append(esc(h.id()))
                        .append("\",\"players\":")
                        .append(h.players())
                        .append(",\"bags\":")
                        .append(h.bags())
                        .append(",\"containers\":")
                        .append(h.containers())
                        .append(",\"holders\":")
                        .append(h.holders())
                        .append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    /** Chat-safe one-liner (no PII). */
    public String summaryLine() {
        return "players="
                + playerCount
                + " supply="
                + totalSupplyMinor
                + " gini="
                + String.format(java.util.Locale.ROOT, "%.3f", gini)
                + " src="
                + sourceVolumeMinor
                + " sink="
                + sinkVolumeMinor
                + " basket="
                + String.format(java.util.Locale.ROOT, "%.3f", basketIndex)
                + " catalog="
                + (catalog == null ? 0 : catalog.size());
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
