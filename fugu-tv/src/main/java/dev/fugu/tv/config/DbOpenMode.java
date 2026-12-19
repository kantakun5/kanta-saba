package dev.fugu.tv.config;

/** Mutually-exclusive DB open decision made before tv.db is opened (design section 3.2 table). */
public enum DbOpenMode {
    OPEN_RW_NORMAL("rw_normal"),
    OPEN_RW_VERIFY_MAIN("rw_verify_main"),
    OPEN_RO_IMMUTABLE_RESTART_CHECK("ro"),
    FAIL_CLOSED_DO_NOT_OPEN("closed");

    private final String dbMode;

    DbOpenMode(String dbMode) {
        this.dbMode = dbMode;
    }

    public String dbMode() {
        return dbMode;
    }

    public boolean opensDb() {
        return this != FAIL_CLOSED_DO_NOT_OPEN;
    }

    public boolean isReadOnly() {
        return this == OPEN_RO_IMMUTABLE_RESTART_CHECK;
    }
}
