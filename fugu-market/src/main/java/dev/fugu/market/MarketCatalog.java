package dev.fugu.market;

import java.util.List;
import java.util.Locale;

/** Locked instrument list. Real FX is two names. The rest are fictional companies. */
public final class MarketCatalog {
    public enum Kind {
        FX_BOJ,
        FX_ECB,
        FICTION
    }

    public enum Signal {
        NONE,
        MOB,
        JOBS
    }

    public record Def(String id, String name, Kind kind, Signal signal, int signalSign, long baseIndex) {
        public Def(String id, String name, Kind kind, Signal signal, int signalSign) {
            this(id, name, kind, signal, signalSign, MarketMath.INDEX_SCALE);
        }
    }

    public static final List<Def> ALL =
            List.of(
                    new Def("USDJPY", "ドル円", Kind.FX_BOJ, Signal.NONE, 0),
                    new Def("EURJPY", "ユーロ円", Kind.FX_ECB, Signal.NONE, 0),
                    new Def("FUGU", "ふぐ水産", Kind.FICTION, Signal.MOB, 1),
                    new Def("SAKURA", "さくら鉄道", Kind.FICTION, Signal.NONE, 0),
                    new Def("NEON", "ねおん電機", Kind.FICTION, Signal.JOBS, 1),
                    new Def("MOCHI", "もち農場", Kind.FICTION, Signal.MOB, -1),
                    new Def("YAMA", "やま鉱山", Kind.FICTION, Signal.MOB, 1),
                    new Def("TSUKI", "つき醸造", Kind.FICTION, Signal.JOBS, 1),
                    new Def("KAZE", "かぜ運輸", Kind.FICTION, Signal.NONE, 0),
                    new Def("HOSHI", "ほし観測", Kind.FICTION, Signal.NONE, 0));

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
