package dev.fugu.vault;

/**
 * Fail-closed surface for Vault APIs that would wait on DB COMMIT on the Paper main thread
 * or return success before COMMIT (D-017). Product bridges must use async Core operations instead.
 */
public final class VaultSyncWriteGuard {
    private VaultSyncWriteGuard() {
    }

    public static UnsupportedOperationException refuseMainThreadCommitWait(String apiName) {
        return new UnsupportedOperationException(
                "FuguVaultBridge refuses synchronous main-thread COMMIT-wait API: " + apiName);
    }

    public static UnsupportedOperationException refuseSuccessBeforeCommit(String apiName) {
        return new UnsupportedOperationException(
                "FuguVaultBridge refuses success-before-COMMIT Vault write API: " + apiName);
    }

    /**
     * Entry points that legacy Vault Economy plugins typically call synchronously.
     */
    public static void depositPlayerSyncForbidden() {
        throw refuseMainThreadCommitWait("depositPlayer");
    }

    public static void withdrawPlayerSyncForbidden() {
        throw refuseMainThreadCommitWait("withdrawPlayer");
    }

    public static void setBalanceOptimisticForbidden() {
        throw refuseSuccessBeforeCommit("setBalance");
    }
}
