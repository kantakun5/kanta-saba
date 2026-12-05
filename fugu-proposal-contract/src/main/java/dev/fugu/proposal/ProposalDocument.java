package dev.fugu.proposal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Signed economy proposal document (S10). No commands/SQL/URLs allowed in fields. */
public final class ProposalDocument {
    public static final int SCHEMA_VERSION = 1;

    public record Observation(String metric, double value, double confidence) {}

    public record PriceProposal(
            String targetType, String targetId, double current, double proposed, String risk) {}

    public record CatalogPrice(String targetId, double price, long version) {}

    static final List<String> PREFERRED_TARGETS =
            List.of(
                    "minecraft:diamond",
                    "minecraft:iron_ingot",
                    "minecraft:coal",
                    "minecraft:oak_log",
                    "minecraft:bread",
                    "minecraft:ender_pearl");

    private final int schemaVersion;
    private final String proposalId;
    private final String deploymentId;
    private final long createdEpochSec;
    private final long expiresEpochSec;
    private final String analysisPeriod;
    private final List<Observation> observations;
    private final List<PriceProposal> proposals;
    private final List<String> warnings;
    private final String noChangeReason;
    private final String sig;

    public ProposalDocument(
            int schemaVersion,
            String proposalId,
            String deploymentId,
            long createdEpochSec,
            long expiresEpochSec,
            String analysisPeriod,
            List<Observation> observations,
            List<PriceProposal> proposals,
            List<String> warnings,
            String noChangeReason,
            String sig) {
        this.schemaVersion = schemaVersion;
        this.proposalId = Objects.requireNonNull(proposalId);
        this.deploymentId = Objects.requireNonNull(deploymentId);
        this.createdEpochSec = createdEpochSec;
        this.expiresEpochSec = expiresEpochSec;
        this.analysisPeriod = Objects.requireNonNull(analysisPeriod);
        this.observations = List.copyOf(observations);
        this.proposals = List.copyOf(proposals);
        this.warnings = List.copyOf(warnings);
        this.noChangeReason = noChangeReason == null ? "" : noChangeReason;
        this.sig = sig == null ? "" : sig;
    }

    public int schemaVersion() {
        return schemaVersion;
    }

    public String proposalId() {
        return proposalId;
    }

    public String deploymentId() {
        return deploymentId;
    }

    public long createdEpochSec() {
        return createdEpochSec;
    }

    public long expiresEpochSec() {
        return expiresEpochSec;
    }

    public String analysisPeriod() {
        return analysisPeriod;
    }

    public List<Observation> observations() {
        return observations;
    }

    public List<PriceProposal> proposals() {
        return proposals;
    }

    public List<String> warnings() {
        return warnings;
    }

    public String noChangeReason() {
        return noChangeReason;
    }

    public String sig() {
        return sig;
    }

    public ProposalDocument withSig(String newSig) {
        return new ProposalDocument(
                schemaVersion,
                proposalId,
                deploymentId,
                createdEpochSec,
                expiresEpochSec,
                analysisPeriod,
                observations,
                proposals,
                warnings,
                noChangeReason,
                newSig);
    }

    /** Canonical bytes used for HMAC (excludes sig). */
    public byte[] signingPayload() {
        StringBuilder sb = new StringBuilder(512);
        sb.append("v=").append(schemaVersion).append('\n');
        sb.append("id=").append(proposalId).append('\n');
        sb.append("dep=").append(deploymentId).append('\n');
        sb.append("c=").append(createdEpochSec).append('\n');
        sb.append("e=").append(expiresEpochSec).append('\n');
        sb.append("period=").append(analysisPeriod).append('\n');
        for (Observation o : observations) {
            sb.append("obs=")
                    .append(o.metric())
                    .append(',')
                    .append(o.value())
                    .append(',')
                    .append(o.confidence())
                    .append('\n');
        }
        for (PriceProposal p : proposals) {
            sb.append("prop=")
                    .append(p.targetType())
                    .append(',')
                    .append(p.targetId())
                    .append(',')
                    .append(p.current())
                    .append(',')
                    .append(p.proposed())
                    .append(',')
                    .append(p.risk())
                    .append('\n');
        }
        for (String w : warnings) {
            sb.append("warn=").append(w).append('\n');
        }
        sb.append("nochg=").append(noChangeReason).append('\n');
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"schemaVersion\":").append(schemaVersion);
        sb.append(",\"proposalId\":\"").append(escape(proposalId)).append('"');
        sb.append(",\"deploymentId\":\"").append(escape(deploymentId)).append('"');
        sb.append(",\"createdEpochSec\":").append(createdEpochSec);
        sb.append(",\"expiresEpochSec\":").append(expiresEpochSec);
        sb.append(",\"analysisPeriod\":\"").append(escape(analysisPeriod)).append('"');
        sb.append(",\"observations\":[");
        for (int i = 0; i < observations.size(); i++) {
            Observation o = observations.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"metric\":\"")
                    .append(escape(o.metric()))
                    .append("\",\"value\":")
                    .append(o.value())
                    .append(",\"confidence\":")
                    .append(o.confidence())
                    .append('}');
        }
        sb.append("],\"proposals\":[");
        for (int i = 0; i < proposals.size(); i++) {
            PriceProposal p = proposals.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"targetType\":\"")
                    .append(escape(p.targetType()))
                    .append("\",\"targetId\":\"")
                    .append(escape(p.targetId()))
                    .append("\",\"current\":")
                    .append(p.current())
                    .append(",\"proposed\":")
                    .append(p.proposed())
                    .append(",\"risk\":\"")
                    .append(escape(p.risk()))
                    .append("\"}");
        }
        sb.append("],\"warnings\":[");
        for (int i = 0; i < warnings.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(escape(warnings.get(i))).append('"');
        }
        sb.append("],\"noChangeReason\":\"")
                .append(escape(noChangeReason))
                .append("\",\"sig\":\"")
                .append(escape(sig))
                .append("\"}");
        return sb.toString();
    }

    public static ProposalDocument fixtureSigned(String secret, String deploymentId, long nowSec) {
        return fromAggregateSigned(
                secret,
                deploymentId,
                nowSec,
                0.41,
                12,
                1_000_000L,
                "fixture-day",
                List.of("fixture-analysis-no-kimi"));
    }

    public static ProposalDocument fromAggregateSigned(
            String secret,
            String deploymentId,
            long nowSec,
            double gini,
            int playerCount,
            long totalSupplyMinor,
            String analysisPeriod,
            List<String> warnings) {
        return fromAggregateSigned(
                secret,
                deploymentId,
                nowSec,
                gini,
                playerCount,
                totalSupplyMinor,
                0L,
                0L,
                analysisPeriod,
                warnings);
    }

    /**
     * Deterministic (non-Kimi) proposal from anonymous aggregate metrics.
     * Uses live catalog prices when present. Operator bias: item prices up; jobs untouched.
     */
    public static ProposalDocument fromAggregateSigned(
            String secret,
            String deploymentId,
            long nowSec,
            double gini,
            int playerCount,
            long totalSupplyMinor,
            long sourceVolumeMinor,
            long sinkVolumeMinor,
            String analysisPeriod,
            List<String> warnings) {
        return fromAggregateSigned(
                secret,
                deploymentId,
                nowSec,
                gini,
                playerCount,
                totalSupplyMinor,
                sourceVolumeMinor,
                sinkVolumeMinor,
                1.0,
                List.of(),
                analysisPeriod,
                warnings);
    }

    public static ProposalDocument fromAggregateSigned(
            String secret,
            String deploymentId,
            long nowSec,
            double gini,
            int playerCount,
            long totalSupplyMinor,
            long sourceVolumeMinor,
            long sinkVolumeMinor,
            double basketIndex,
            List<CatalogPrice> catalog,
            String analysisPeriod,
            List<String> warnings) {
        return fromAggregateSigned(
                secret,
                deploymentId,
                nowSec,
                gini,
                playerCount,
                totalSupplyMinor,
                sourceVolumeMinor,
                sinkVolumeMinor,
                basketIndex,
                catalog,
                null,
                PriceTradeRules.COMMON_MIN_TRADES,
                PriceTradeRules.COMMON_MIN_QTY,
                analysisPeriod,
                warnings);
    }

    /**
     * Same heuristic as the catalog overload. When {@code tradeActivity} is non-null, an item is
     * skipped unless it meets {@link PriceTradeRules} (trades and quantity; holdings do not count).
     * A missing id is zero trades. The diamond/iron stand-in is used only when activity is unknown.
     * Values are {@code [trades, quantity]}.
     */
    public static ProposalDocument fromAggregateSigned(
            String secret,
            String deploymentId,
            long nowSec,
            double gini,
            int playerCount,
            long totalSupplyMinor,
            long sourceVolumeMinor,
            long sinkVolumeMinor,
            double basketIndex,
            List<CatalogPrice> catalog,
            Map<String, long[]> tradeActivity,
            int commonMinTrades,
            long commonMinQty,
            String analysisPeriod,
            List<String> warnings) {
        List<CatalogPrice> live = catalog == null ? List.of() : catalog;
        if (tradeActivity != null) {
            live = eligible(live, tradeActivity, commonMinTrades, commonMinQty);
        }
        List<CatalogPrice> picked = pickTargets(live);
        if (picked.isEmpty() && tradeActivity == null) {
            picked =
                    List.of(
                            new CatalogPrice("minecraft:diamond", 100.0, 0),
                            new CatalogPrice("minecraft:iron_ingot", 10.0, 0));
        }
        boolean inflate =
                sourceVolumeMinor > 0
                        && (sinkVolumeMinor <= 0 || sourceVolumeMinor >= sinkVolumeMinor * 2L);
        boolean trim =
                mildTrimSignal(sourceVolumeMinor, sinkVolumeMinor, totalSupplyMinor, playerCount);
        double up;
        if (ProposalSchemaValidator.bootstrapActive()) {
            up = gini > 0.45 ? 0.22 : (gini < 0.30 ? 0.10 : 0.15);
        } else if (inflate) {
            up = gini > 0.45 ? 0.025 : 0.02;
        } else {
            up = 0.015;
        }
        List<PriceProposal> props = new ArrayList<>();
        boolean bootstrap = ProposalSchemaValidator.bootstrapActive();
        for (CatalogPrice item : picked) {
            if (!Double.isFinite(item.price())
                    || item.price() <= 0.0
                    || item.price() > ProposalSchemaValidator.MAX_PRICE) {
                continue;
            }
            double candidate = item.price() * (1.0 + up);
            if (!bootstrap && trim && "minecraft:iron_ingot".equals(item.targetId())) {
                candidate = item.price() * 0.99;
            }
            Double rounded;
            if (bootstrap) {
                double r = round2(candidate);
                rounded = Double.isFinite(r) && r > 0.0 && r <= ProposalSchemaValidator.MAX_PRICE ? r : null;
            } else {
                rounded = roundInsideGuardrail(item.price(), candidate);
            }
            if (rounded == null) {
                continue;
            }
            props.add(
                    new PriceProposal(
                            "price",
                            item.targetId(),
                            item.price(),
                            rounded,
                            gini > 0.5 ? "medium" : "low"));
        }
        double imbalance =
                sinkVolumeMinor <= 0
                        ? (sourceVolumeMinor > 0 ? 99.0 : 0.0)
                        : (double) sourceVolumeMinor / (double) sinkVolumeMinor;
        List<Observation> obs =
                List.of(
                        new Observation("gini", round4(gini), 0.85),
                        new Observation("player_count", playerCount, 1.0),
                        new Observation("total_supply_minor", totalSupplyMinor, 1.0),
                        new Observation("source_volume_minor", sourceVolumeMinor, 1.0),
                        new Observation("sink_volume_minor", sinkVolumeMinor, 1.0),
                        new Observation("imbalance_ratio", round4(imbalance), 0.8),
                        new Observation("basket_index", round4(basketIndex), 0.7));
        String noChange = props.isEmpty() ? (tradeActivity != null ? "few-trades" : "empty-catalog") : "";
        ProposalDocument unsigned =
                new ProposalDocument(
                        SCHEMA_VERSION,
                        UUID.randomUUID().toString(),
                        deploymentId,
                        nowSec,
                        nowSec + 3600,
                        analysisPeriod,
                        obs,
                        props,
                        warnings,
                        noChange,
                        "");
        return ProposalSigner.sign(unsigned, secret);
    }

    private static List<CatalogPrice> eligible(
            List<CatalogPrice> catalog, Map<String, long[]> activity, int commonMinTrades, long commonMinQty) {
        List<CatalogPrice> out = new ArrayList<>();
        for (CatalogPrice item : catalog) {
            if (item == null || item.targetId() == null) {
                continue;
            }
            long[] row = activity.get(item.targetId());
            long trades = row == null || row.length < 1 ? 0L : row[0];
            long qty = row == null || row.length < 2 ? 0L : row[1];
            if (PriceTradeRules.enough(item.price(), trades, qty, commonMinTrades, commonMinQty)) {
                out.add(item);
            }
        }
        return out;
    }

    static List<CatalogPrice> pickTargets(List<CatalogPrice> catalog) {
        if (catalog == null || catalog.isEmpty()) {
            return List.of();
        }
        Map<String, CatalogPrice> byId = new LinkedHashMap<>();
        for (CatalogPrice p : catalog) {
            if (p != null && p.targetId() != null && p.price() > 0 && Double.isFinite(p.price())) {
                byId.put(p.targetId(), p);
            }
        }
        List<CatalogPrice> out = new ArrayList<>();
        for (String id : PREFERRED_TARGETS) {
            CatalogPrice p = byId.get(id);
            if (p != null) {
                out.add(p);
            }
            if (out.size() >= 4) {
                return List.copyOf(out);
            }
        }
        if (out.isEmpty()) {
            int n = 0;
            for (CatalogPrice p : byId.values()) {
                out.add(p);
                if (++n >= 2) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    /** Parse compact catalog array: [{"id":"minecraft:diamond","p":100.0,"v":1},...] */
    public static List<CatalogPrice> parseCatalog(String json) {
        List<CatalogPrice> out = new ArrayList<>();
        if (json == null) {
            return out;
        }
        int cat = json.indexOf("\"catalog\":");
        if (cat < 0) {
            return out;
        }
        int start = json.indexOf('[', cat);
        int end = json.indexOf(']', start);
        if (start < 0 || end < 0 || end <= start) {
            return out;
        }
        String block = json.substring(start, end + 1);
        int idx = 0;
        while (true) {
            int idAt = block.indexOf("\"id\":\"", idx);
            if (idAt < 0) {
                break;
            }
            int is = idAt + "\"id\":\"".length();
            int ie = block.indexOf('"', is);
            if (ie < 0) {
                break;
            }
            String id = block.substring(is, ie);
            double price = numAfter(block, ie, "\"p\":", 0);
            long version = (long) numAfter(block, ie, "\"v\":", 0);
            if (price > 0 && Double.isFinite(price)) {
                out.add(new CatalogPrice(id, price, version));
            }
            idx = ie + 1;
        }
        return out;
    }

    /** SOURCE clearly outruns SINK and per-player supply is high — allow one small staple trim. */
    static boolean mildTrimSignal(
            long sourceVolumeMinor, long sinkVolumeMinor, long totalSupplyMinor, int playerCount) {
        if (sourceVolumeMinor <= 0 || sinkVolumeMinor <= 0) {
            return false;
        }
        if (sourceVolumeMinor < sinkVolumeMinor * 2L) {
            return false;
        }
        if (playerCount <= 0) {
            return false;
        }
        long avgSupply = totalSupplyMinor / playerCount;
        return avgSupply >= 150_000L;
    }

    /**
     * Sign a schema-validated analysis draft (Kimi or other). Call {@link ProposalSchemaValidator}
     * first.
     */
    public static ProposalDocument fromAnalysisSigned(
            String secret,
            String deploymentId,
            long nowSec,
            String analysisPeriod,
            List<Observation> observations,
            List<PriceProposal> proposals,
            List<String> warnings,
            String noChangeReason) {
        ProposalDocument unsigned =
                new ProposalDocument(
                        SCHEMA_VERSION,
                        UUID.randomUUID().toString(),
                        deploymentId,
                        nowSec,
                        nowSec + 3600,
                        analysisPeriod,
                        observations,
                        proposals,
                        warnings,
                        noChangeReason == null ? "" : noChangeReason,
                        "");
        return ProposalSigner.sign(unsigned, secret);
    }

    /** Parse Kimi/analysis JSON (may omit proposalId/sig/deployment). */
    public static ProposalDocument parseAnalysisJson(String json) {
        String period = str(json, "analysisPeriod");
        String noChg = str(json, "noChangeReason");
        if (noChg == null) {
            noChg = "";
        }
        return new ProposalDocument(
                SCHEMA_VERSION,
                "",
                "",
                0,
                0,
                period == null ? "" : period,
                parseObservations(json),
                parseProposals(json),
                parseWarnings(json),
                noChg,
                "");
    }

    public static ProposalDocument parseJson(String json) {
        int schema = (int) num(json, "schemaVersion", SCHEMA_VERSION);
        String id = str(json, "proposalId");
        String dep = str(json, "deploymentId");
        long created = (long) num(json, "createdEpochSec", 0);
        long exp = (long) num(json, "expiresEpochSec", 0);
        String period = str(json, "analysisPeriod");
        String sig = str(json, "sig");
        String noChg = str(json, "noChangeReason");
        if (noChg == null) {
            noChg = "";
        }
        List<Observation> obs = parseObservations(json);
        List<PriceProposal> props = parseProposals(json);
        List<String> warnings = parseWarnings(json);
        return new ProposalDocument(
                schema,
                id == null ? "" : id,
                dep == null ? "" : dep,
                created,
                exp,
                period == null ? "" : period,
                obs,
                props,
                warnings,
                noChg,
                sig == null ? "" : sig);
    }

    private static List<Observation> parseObservations(String json) {
        List<Observation> out = new ArrayList<>();
        int idx = 0;
        while (true) {
            int m = json.indexOf("\"metric\":\"", idx);
            if (m < 0) {
                break;
            }
            int ms = m + "\"metric\":\"".length();
            int me = json.indexOf('"', ms);
            if (me < 0) {
                break;
            }
            String metric = json.substring(ms, me);
            double value = numAfter(json, me, "\"value\":", 0);
            double conf = numAfter(json, me, "\"confidence\":", 0);
            out.add(new Observation(metric, value, conf));
            idx = me + 1;
        }
        return out;
    }

    private static List<PriceProposal> parseProposals(String json) {
        List<PriceProposal> out = new ArrayList<>();
        int idx = 0;
        while (true) {
            int t = json.indexOf("\"targetId\":\"", idx);
            if (t < 0) {
                break;
            }
            int ts = t + "\"targetId\":\"".length();
            int te = json.indexOf('"', ts);
            if (te < 0) {
                break;
            }
            String targetId = json.substring(ts, te);
            // look backwards a bit for targetType
            int typeIdx = json.lastIndexOf("\"targetType\":\"", t);
            String targetType = "price";
            if (typeIdx >= 0 && t - typeIdx < 80) {
                int as = typeIdx + "\"targetType\":\"".length();
                int ae = json.indexOf('"', as);
                if (ae > as) {
                    targetType = json.substring(as, ae);
                }
            }
            double current = numAfter(json, te, "\"current\":", 0);
            double proposed = numAfter(json, te, "\"proposed\":", 0);
            String risk = strAfter(json, te, "\"risk\":\"");
            if (risk == null) {
                risk = "low";
            }
            out.add(new PriceProposal(targetType, targetId, current, proposed, risk));
            idx = te + 1;
        }
        return out;
    }

    private static List<String> parseWarnings(String json) {
        List<String> out = new ArrayList<>();
        int w = json.indexOf("\"warnings\":[");
        if (w < 0) {
            return out;
        }
        int i = w + "\"warnings\":[".length();
        while (i < json.length() && json.charAt(i) != ']') {
            if (json.charAt(i) == '"') {
                int s = i + 1;
                int e = json.indexOf('"', s);
                if (e < 0) {
                    break;
                }
                out.add(json.substring(s, e));
                i = e + 1;
            } else {
                i++;
            }
        }
        return out;
    }

    private static double numAfter(String json, int from, String key, double def) {
        int i = json.indexOf(key, from);
        if (i < 0 || i - from > 120) {
            return def;
        }
        int start = i + key.length();
        int end = start;
        while (end < json.length() && isJsonNumberChar(json.charAt(end))) {
            end++;
        }
        try {
            return Double.parseDouble(json.substring(start, end));
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private static String strAfter(String json, int from, String key) {
        int i = json.indexOf(key, from);
        if (i < 0 || i - from > 160) {
            return null;
        }
        int start = i + key.length();
        int end = json.indexOf('"', start);
        return end < 0 ? null : json.substring(start, end);
    }

    /**
     * Rounds {@code candidate} to 0.01 inside the ±3% guardrail relative to {@code live}. Returns
     * {@code null} when inputs are non-finite/non-positive/out-of-range, when rounding produces no
     * price change, or when the rounded price still exceeds ±3%.
     */
    public static Double roundInsideGuardrail(double live, double candidate) {
        if (!Double.isFinite(live)
                || !Double.isFinite(candidate)
                || live <= 0.0
                || candidate <= 0.0
                || live > ProposalSchemaValidator.MAX_PRICE
                || candidate > ProposalSchemaValidator.MAX_PRICE) {
            return null;
        }
        double rounded;
        if (candidate > live) {
            double maxAllowed = live * (1.0 + ProposalSchemaValidator.MAX_PRICE_DELTA_RATIO);
            double clamped = Math.min(candidate, maxAllowed);
            rounded = Math.floor(clamped * 100.0 + 1e-9) / 100.0;
        } else if (candidate < live) {
            double minAllowed = live * (1.0 - ProposalSchemaValidator.MAX_PRICE_DELTA_RATIO);
            double clamped = Math.max(candidate, minAllowed);
            rounded = Math.ceil(clamped * 100.0 - 1e-9) / 100.0;
        } else {
            return null;
        }
        if (!Double.isFinite(rounded) || rounded <= 0.0 || rounded > ProposalSchemaValidator.MAX_PRICE) {
            return null;
        }
        if (Math.abs(rounded - live) < 1e-9) {
            return null;
        }
        if (Math.abs(rounded - live) / live > ProposalSchemaValidator.MAX_PRICE_DELTA_RATIO + 1e-9) {
            return null;
        }
        return rounded;
    }

    public static double round2(double v) {
        if (!Double.isFinite(v) || Math.abs(v) > ProposalSchemaValidator.MAX_PRICE) {
            return Double.NaN;
        }
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round4(double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        if (Math.abs(v) > 1e12) {
            return v;
        }
        return Math.round(v * 10000.0) / 10000.0;
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String str(String json, String key) {
        String needle = "\"" + key + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int start = i + needle.length();
        int end = json.indexOf('"', start);
        return end < 0 ? null : json.substring(start, end);
    }

    private static double num(String json, String key, double def) {
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) {
            return def;
        }
        int start = i + needle.length();
        int end = start;
        while (end < json.length() && isJsonNumberChar(json.charAt(end))) {
            end++;
        }
        try {
            return Double.parseDouble(json.substring(start, end));
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private static boolean isJsonNumberChar(char ch) {
        return Character.isDigit(ch)
                || ch == '.'
                || ch == '-'
                || ch == '+'
                || ch == 'e'
                || ch == 'E';
    }

    public static final class ProposalSigner {
        private ProposalSigner() {}

        public static ProposalDocument sign(ProposalDocument doc, String secret) {
            return doc.withSig(hmacHex(secret, doc.signingPayload()));
        }

        public static boolean verify(ProposalDocument doc, String secret) {
            if (doc.sig() == null || doc.sig().isBlank()) {
                return false;
            }
            String expect = hmacHex(secret, doc.signingPayload());
            return MessageDigest.isEqual(
                    expect.getBytes(StandardCharsets.UTF_8),
                    doc.sig().getBytes(StandardCharsets.UTF_8));
        }

        static String hmacHex(String secret, byte[] payload) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                return HexFormat.of().formatHex(mac.doFinal(payload));
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }
    }
}
