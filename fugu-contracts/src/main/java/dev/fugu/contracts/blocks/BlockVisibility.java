package dev.fugu.contracts.blocks;

public enum BlockVisibility {
    PRIVATE,
    PUBLIC;

    public boolean isPublic() {
        return this == PUBLIC;
    }
}
