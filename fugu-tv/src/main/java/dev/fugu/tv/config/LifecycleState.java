package dev.fugu.tv.config;

/** Plugin-wide 6-state lifecycle: RUNNING -> DRAINING -> DRAINED / DRAIN_TIMEOUT / DRAIN_FAILED -> STOPPED. */
public enum LifecycleState {
    RUNNING,
    DRAINING,
    DRAINED,
    DRAIN_TIMEOUT,
    DRAIN_FAILED,
    STOPPED
}
