package dev.fugu.raid;

/** Pure-data bidirectional link specification between adjacent floor elevator sensors. */
public record RaidElevatorLinkSpec(
        int lowerFloor,
        int lowerX,
        int lowerY,
        int lowerZ,
        int upperFloor,
        int upperX,
        int upperY,
        int upperZ) {
    public RaidElevatorLinkSpec {
        if (lowerFloor < 0 || upperFloor <= lowerFloor) {
            throw new IllegalArgumentException(
                    "Invalid elevator floor link: " + lowerFloor + " -> " + upperFloor);
        }
    }
}
