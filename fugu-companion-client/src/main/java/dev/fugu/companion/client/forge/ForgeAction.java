package dev.fugu.companion.client.forge;

/** Immutable C2S action for Enchant Forge ({@code fugu:forge_c2s}, FFA1 v1). */
public record ForgeAction(Kind kind, int intParam, String strParam) {
    public enum Kind {
        SELECT_BASE(1),
        SELECT_MATERIAL(2),
        CLEAR_BASE(3),
        CLEAR_MATERIAL(4),
        TOGGLE_ENCHANT(5),
        SELECT_ALL(6),
        CLEAR_SELECTION(7),
        START_FORGE(8),
        RESET_PREP(9),
        OPEN_CLASSIC(10),
        CLOSE(11),
        OPEN_CURRENT_ANVIL(12);

        private final int wireId;

        Kind(int wireId) {
            this.wireId = wireId;
        }

        public int wireId() {
            return wireId;
        }

        public static Kind fromWireId(int id) {
            for (Kind k : values()) {
                if (k.wireId == id) {
                    return k;
                }
            }
            return null;
        }
    }

    public ForgeAction {
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null");
        }
        strParam = strParam == null ? "" : strParam;
    }

    public static ForgeAction selectBase(int slot) {
        return new ForgeAction(Kind.SELECT_BASE, slot, "");
    }

    public static ForgeAction selectMaterial(int slot) {
        return new ForgeAction(Kind.SELECT_MATERIAL, slot, "");
    }

    public static ForgeAction clearBase() {
        return new ForgeAction(Kind.CLEAR_BASE, -1, "");
    }

    public static ForgeAction clearMaterial() {
        return new ForgeAction(Kind.CLEAR_MATERIAL, -1, "");
    }

    public static ForgeAction toggleEnchant(String key) {
        return new ForgeAction(Kind.TOGGLE_ENCHANT, 0, key == null ? "" : key);
    }

    public static ForgeAction selectAll() {
        return new ForgeAction(Kind.SELECT_ALL, 0, "");
    }

    public static ForgeAction clearSelection() {
        return new ForgeAction(Kind.CLEAR_SELECTION, 0, "");
    }

    public static ForgeAction startForge(String termsFingerprint) {
        return new ForgeAction(Kind.START_FORGE, 0, termsFingerprint == null ? "" : termsFingerprint);
    }

    public static ForgeAction resetPrep() {
        return new ForgeAction(Kind.RESET_PREP, 0, "");
    }

    public static ForgeAction openClassic() {
        return new ForgeAction(Kind.OPEN_CLASSIC, 0, "");
    }

    public static ForgeAction close() {
        return new ForgeAction(Kind.CLOSE, 0, "");
    }

    public static ForgeAction openCurrentAnvil() {
        return new ForgeAction(Kind.OPEN_CURRENT_ANVIL, 0, "");
    }
}
