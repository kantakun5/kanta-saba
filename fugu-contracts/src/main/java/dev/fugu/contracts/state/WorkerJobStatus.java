package dev.fugu.contracts.state;

public enum WorkerJobStatus {
    QUEUED,
    LEASED,
    RUNNING,
    RESULT_PENDING_VALIDATION,
    SUCCEEDED,
    RETRY_WAIT,
    CANCEL_REQUESTED,
    CANCELLED,
    FAILED_TERMINAL,
    EXPIRED,
    QUARANTINED;

    public static final String NAMESPACE = "worker_job_status";
    public static final int ENUM_VERSION = 1;

    public static WorkerJobStatus parseExact(String raw) {
        return StateParse.parseRaw(WorkerJobStatus.class, NAMESPACE, raw);
    }

    public static WorkerJobStatus parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(WorkerJobStatus.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static WorkerJobStatus parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
