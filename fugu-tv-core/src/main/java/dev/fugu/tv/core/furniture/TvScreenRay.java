package dev.fugu.tv.core.furniture;

/**
 * B-280 screen-plane ray cast using exactly the
 * {@link TvFurnitureGeometry#screenRect} / {@code screenCornersWorld} geometry.
 *
 * <p>The screen plane sits at {@code screenFrontNormal} along the facing
 * normal from the origin block center. A hit is reported only from the front
 * side: the eye must be on the outward-normal side and the ray must travel
 * against the normal ({@code dir . normal < 0}, so parallel and rear rays
 * never hit), with {@code t > 0} and euclidean distance {@code t * |dir|}
 * within {@code maxDistance}. The hit point inside the screen rectangle is
 * accepted with a 0.05-block tolerance on every edge.</p>
 *
 * <p>Invalid inputs (null geometry fields, unsupported size/mount combination,
 * non-finite coordinates/direction, zero-length direction, or a non-positive
 * {@code maxDistance}) fail closed with {@code -1.0} instead of throwing, so
 * callers iterating snapshots cannot be crashed by one bad row.</p>
 */
public final class TvScreenRay {

    public static final double EDGE_TOLERANCE_BLOCKS = 0.05d;

    private TvScreenRay() {
    }

    /**
     * @return distance in blocks from the eye to the screen hit point, or
     *         {@code -1.0} when the ray does not hit the screen front
     */
    public static double rayHitDistance(
            TvFurnitureGeometry.BlockPos origin, TvFacing facing, TvSizeType sizeType, TvMountType mountType,
            double eyeX, double eyeY, double eyeZ, double dirX, double dirY, double dirZ, double maxDistance) {
        if (origin == null || facing == null || sizeType == null || mountType == null) {
            return -1.0d;
        }
        if (!Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)
                || !Double.isFinite(dirX) || !Double.isFinite(dirY) || !Double.isFinite(dirZ)) {
            return -1.0d;
        }
        if (Double.isNaN(maxDistance) || maxDistance <= 0.0d) {
            return -1.0d;
        }
        double dirLength = Math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ);
        if (dirLength == 0.0d || !Double.isFinite(dirLength)) {
            return -1.0d;
        }

        TvFurnitureGeometry.ScreenRect rect;
        try {
            rect = TvFurnitureGeometry.screenRect(sizeType, mountType);
        } catch (IllegalArgumentException | NullPointerException e) {
            return -1.0d;
        }

        double nx = facing.modX();
        double nz = facing.modZ();
        // One point on the screen plane: local (right=0, up=0, normal=screenFrontNormal).
        TvFurnitureGeometry.Vec3 planePoint = TvFurnitureGeometry.localToWorld(
                origin, facing, 0.0d, 0.0d, rect.screenFrontNormal());
        double px = planePoint.x();
        double py = planePoint.y();
        double pz = planePoint.z();

        double denom = dirX * nx + dirZ * nz;
        if (denom >= 0.0d) {
            // Parallel, pointing away from the plane, or from behind the screen.
            return -1.0d;
        }
        double numerator = (px - eyeX) * nx + (pz - eyeZ) * nz;
        double t = numerator / denom;
        if (!(t > 0.0d) || !Double.isFinite(t)) {
            return -1.0d;
        }
        double distance = t * dirLength;
        if (!Double.isFinite(distance) || distance > maxDistance) {
            return -1.0d;
        }

        double hx = eyeX + t * dirX;
        double hy = eyeY + t * dirY;
        double hz = eyeZ + t * dirZ;

        double right = (hx - (origin.x() + 0.5d)) * facing.rightX()
                + (hz - (origin.z() + 0.5d)) * facing.rightZ();
        double up = hy - origin.y();

        if (right < rect.rightMin() - EDGE_TOLERANCE_BLOCKS
                || right > rect.rightMax() + EDGE_TOLERANCE_BLOCKS
                || up < rect.upMin() - EDGE_TOLERANCE_BLOCKS
                || up > rect.upMax() + EDGE_TOLERANCE_BLOCKS) {
            return -1.0d;
        }
        return distance;
    }
}
