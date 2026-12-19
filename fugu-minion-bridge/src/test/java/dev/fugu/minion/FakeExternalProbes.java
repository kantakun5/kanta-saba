package dev.fugu.minion;

/** Mutable external-generation fake for RestoreCoordinator tests. */
final class FakeExternalProbes implements RestoreCoordinator.ExternalProbes {
    boolean coreOk = true;
    long coreGen = 7L;
    long coreMin = 100L;
    String checkpoint = "cp-1";
    boolean lifeOk = true;
    long lifeSeq = 10L;
    long lifeWatermark = 1_000L;
    long lifeParents = 3L;
    boolean ax = true;

    @Override
    public CoreSnap core() {
        return new CoreSnap(coreOk, coreGen, coreMin, checkpoint);
    }

    @Override
    public LifeSnap life() {
        return new LifeSnap(lifeOk, lifeSeq, lifeWatermark, lifeParents);
    }

    @Override
    public boolean axProbeAvailable() {
        return ax;
    }
}
