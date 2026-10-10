package dev.fugu.api.economy;

/** Core-owned anonymous aggregate export for AI proposal workers. */
public interface AnonymousAggregateService {
    AnonymousAggregateSnapshot snapshot(String deploymentId);
}
