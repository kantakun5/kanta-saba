package dev.fugu.market;

import java.util.List;
import java.util.Locale;

/** Locked instrument list. Real FX is three names (BOJ USDJPY, ECB EURJPY/EURUSD). The rest are 8 themed fictional companies across 4 sectors. */
public final class MarketCatalog {
    public enum Kind {
        FX_BOJ,
        FX_ECB,
        FICTION
    }

    public enum Signal {
        NONE,
        MOB,
        JOBS,
        TRANSIT,
        COMMERCE,
        ARCANE
    }

    public enum Sector {
        FOOD("食料・水産"),
        INDUSTRY("資源・電機"),
        TRANSIT("交通・運輸"),
        ARCANE("醸造・観測"),
        FX("為替");

        private final String label;

        Sector(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record Def(
            String id,
            String name,
            Kind kind,
            Signal signal,
            int signalSign,
            long baseIndex,
            Sector sector) {
        public Def(String id, String name, Kind kind, Signal signal, int signalSign, long baseIndex) {
            this(id, name, kind, signal, signalSign, baseIndex, kind == Kind.FICTION ? Sector.INDUSTRY : Sector.FX);
        }

        public Def(String id, String name, Kind kind, Signal signal, int signalSign) {
            this(id, name, kind, signal, signalSign, MarketMath.INDEX_SCALE, kind == Kind.FICTION ? Sector.INDUSTRY : Sector.FX);
        }

        public Def(String id, String name, Kind kind, Signal signal, int signalSign, Sector sector) {
            this(id, name, kind, signal, signalSign, MarketMath.INDEX_SCALE, sector);
        }
    }

    // Keep indices 0..9 fixed so existing GUI slot indices (notably FUGU at index 2 / slot 12) remain compatible.
    public static final List<Def> ALL =
            List.of(
                    new Def("USDJPY", "ドル円", Kind.FX_BOJ, Signal.NONE, 0, Sector.FX),
                    new Def("EURJPY", "ユーロ円", Kind.FX_ECB, Signal.NONE, 0, Sector.FX),
                    new Def("FUGU", "ふぐ水産", Kind.FICTION, Signal.MOB, 1, Sector.FOOD),
                    new Def("SAKURA", "さくら鉄道", Kind.FICTION, Signal.TRANSIT, 1, Sector.TRANSIT),
                    new Def("NEON", "ねおん電機", Kind.FICTION, Signal.JOBS, 1, Sector.INDUSTRY),
                    new Def("MOCHI", "もち農場", Kind.FICTION, Signal.MOB, -1, Sector.FOOD),
                    new Def("YAMA", "やま鉱山", Kind.FICTION, Signal.MOB, 1, Sector.INDUSTRY),
                    new Def("TSUKI", "つき醸造", Kind.FICTION, Signal.JOBS, 1, Sector.ARCANE),
                    new Def("KAZE", "かぜ運輸", Kind.FICTION, Signal.COMMERCE, 1, Sector.TRANSIT),
                    new Def("HOSHI", "ほし観測", Kind.FICTION, Signal.ARCANE, 1, Sector.ARCANE),
                    new Def("EURUSD", "ユーロドル", Kind.FX_ECB, Signal.NONE, 0, Sector.FX));

    public static boolean isFx(Def def) {
        return def != null && def.kind() != Kind.FICTION;
    }

    public static List<Def> fxDefs() {
        return ALL.stream().filter(MarketCatalog::isFx).toList();
    }

    public static List<Def> fictionDefs() {
        return ALL.stream().filter(def -> def.kind() == Kind.FICTION).toList();
    }

    public static long fxMinScaled(String id) {
        return "EURUSD".equalsIgnoreCase(id) ? MarketMath.EURUSD_MIN_FX_SCALED : MarketMath.MIN_FX_SCALED;
    }

    public static long fxMaxScaled(String id) {
        return "EURUSD".equalsIgnoreCase(id) ? MarketMath.EURUSD_MAX_FX_SCALED : MarketMath.MAX_FX_SCALED;
    }

    private MarketCatalog() {}

    public static Def find(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String id = raw.trim().toUpperCase(Locale.ROOT);
        for (Def def : ALL) {
            if (def.id().equals(id)) {
                return def;
            }
        }
        return null;
    }

    public static String ids() {
        StringBuilder out = new StringBuilder();
        for (Def def : ALL) {
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append(def.id());
        }
        return out.toString();
    }
}
