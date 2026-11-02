package dev.fugu.media.bridge;

/** Pure visibility rules for media metadata. */
final class MediaVisibility {
    private MediaVisibility() {}

    static boolean showOwner(boolean admin, boolean owner) {
        return admin || owner;
    }
}
