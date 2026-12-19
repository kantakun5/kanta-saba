package dev.fugu.contracts.blocks;

/**
 * One server-limited item hint injected into block generation (B-268): a namespaced item id,
 * a display name and a representative colour. The canonical constructor fails closed with
 * fixed-wording messages that never echo caller-supplied input.
 */
public record ModelItemHint(String id, String name, int colorRgb) {

    /** Max name length in code points. */
    public static final int MAX_NAME_CODE_POINTS = 64;

    public ModelItemHint {
        if (!isValidId(id)) {
            throw new IllegalArgumentException("ModelItemHint id is invalid");
        }
        if (!isValidName(name)) {
            throw new IllegalArgumentException("ModelItemHint name is invalid");
        }
        if (colorRgb < 0 || colorRgb > 0xFFFFFF) {
            throw new IllegalArgumentException("ModelItemHint colorRgb must be sRGB 0x000000..0xFFFFFF");
        }
    }

    /**
     * Namespaced item id: {@code [a-z0-9_.-]+:[a-z0-9_./-]+}, at most
     * {@link CustomBlockContract#MAX_MODEL_ITEM_ID_CHARS} chars.
     */
    public static boolean isValidId(String id) {
        if (id == null || id.isEmpty() || id.length() > CustomBlockContract.MAX_MODEL_ITEM_ID_CHARS) {
            return false;
        }
        int colon = id.indexOf(':');
        if (colon <= 0 || colon == id.length() - 1) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (i == colon) {
                continue;
            }
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-'
                    || (i > colon && c == '/');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Display name: 1..64 code points, no ISO control characters (C0/C1/DEL). */
    static boolean isValidName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        int count = name.codePointCount(0, name.length());
        if (count < 1 || count > MAX_NAME_CODE_POINTS) {
            return false;
        }
        return name.codePoints().noneMatch(Character::isISOControl);
    }
}
