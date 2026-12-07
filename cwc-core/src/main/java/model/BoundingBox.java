package model;

import java.util.Objects;

/**
 * A latitude/longitude rectangle, used to pick candidate reports cheaply (e.g. with a
 * database index) before an exact check. It may cross the 180th meridian: then
 * {@code minLongitude > maxLongitude} and it covers the longitudes from {@code minLongitude}
 * east to 180 and from -180 east to {@code maxLongitude}.
 *
 * @param minLatitude  southern edge, in [-90, 90]
 * @param minLongitude western edge, in [-180, 180]
 * @param maxLatitude  northern edge, at least {@code minLatitude}
 * @param maxLongitude eastern edge, in [-180, 180]
 */
public record BoundingBox(double minLatitude, double minLongitude, double maxLatitude, double maxLongitude) {

    /** The whole Earth. */
    public static final BoundingBox WORLD = new BoundingBox(-90, -180, 90, 180);

    /** Shown when a bounding box is not four valid coordinates. */
    public static final String MSG_INVALID_BOX = "The bounding box must be minLat,minLon,maxLat,maxLon with "
            + "latitudes from -90 to 90 (minLat at most maxLat) and longitudes from -180 to 180";

    /**
     * Widens {@link #around} by this many degrees, so rounding never drops a point the exact
     * distance check would keep (about 1 cm).
     */
    static final double MARGIN_DEGREES = 1e-7;

    /**
     * @throws IllegalArgumentException if a coordinate is out of range or minLatitude is
     *         greater than maxLatitude
     */
    public BoundingBox {
        if (!Validation.isValidLatitude(minLatitude) || !Validation.isValidLatitude(maxLatitude)
                || !Validation.isValidLongitude(minLongitude) || !Validation.isValidLongitude(maxLongitude)
                || minLatitude > maxLatitude) {
            throw new IllegalArgumentException(MSG_INVALID_BOX);
        }
    }

    /**
     * @return true if the box crosses the 180th meridian
     */
    public boolean crossesAntimeridian() {
        return minLongitude > maxLongitude;
    }

    /**
     * @return true if the point is inside the box or on its edge
     */
    public boolean contains(GeoPoint point) {
        Objects.requireNonNull(point, "point");
        if (point.latitude() < minLatitude || point.latitude() > maxLatitude) {
            return false;
        }
        double lon = point.longitude();
        return crossesAntimeridian()
                ? lon >= minLongitude || lon <= maxLongitude
                : lon >= minLongitude && lon <= maxLongitude;
    }

    /**
     * Parses "minLat,minLon,maxLat,maxLon" (plain decimal numbers, as
     * {@link Validation#parseLatitude} accepts).
     *
     * @throws IllegalArgumentException with {@link #MSG_INVALID_BOX} if the text is not a valid box
     */
    public static BoundingBox parse(String text) {
        String[] parts = text == null ? new String[0] : text.split(",", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException(MSG_INVALID_BOX);
        }
        try {
            return new BoundingBox(Validation.parseLatitude(parts[0]), Validation.parseLongitude(parts[1]),
                    Validation.parseLatitude(parts[2]), Validation.parseLongitude(parts[3]));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(MSG_INVALID_BOX, e);
        }
    }

    /**
     * The smallest box (plus a tiny margin) that holds every point within
     * {@code radiusKm} of {@code center}, by great-circle distance on the sphere of
     * {@link GeoPoint#distanceKm}. If the circle reaches a pole, the box spans all
     * longitudes; if it reaches over the 180th meridian, the box crosses it.
     *
     * @param center the center
     * @param radiusKm the radius in kilometres, greater than 0
     * @return the box
     */
    public static BoundingBox around(GeoPoint center, double radiusKm) {
        Objects.requireNonNull(center, "center");
        if (!(radiusKm > 0)) {
            throw new IllegalArgumentException(Validation.MSG_INVALID_RADIUS);
        }
        double angular = radiusKm / GeoPoint.EARTH_RADIUS_KM;   // radians
        double dLat = Math.toDegrees(angular) + MARGIN_DEGREES;
        double minLat = center.latitude() - dLat;
        double maxLat = center.latitude() + dLat;
        if (minLat <= -90 || maxLat >= 90 || angular >= Math.PI / 2) {
            // A pole is inside the circle: every longitude can be reached.
            return new BoundingBox(Math.max(-90, minLat), -180, Math.min(90, maxLat), 180);
        }
        // The widest longitude span of the circle (it is reached north or south of the center).
        double ratio = Math.sin(angular) / Math.cos(Math.toRadians(center.latitude()));
        if (ratio >= 1) {
            return new BoundingBox(minLat, -180, maxLat, 180);
        }
        double dLon = Math.toDegrees(Math.asin(ratio)) + MARGIN_DEGREES;
        if (dLon >= 180) {
            return new BoundingBox(minLat, -180, maxLat, 180);
        }
        double minLon = center.longitude() - dLon;
        double maxLon = center.longitude() + dLon;
        if (minLon < -180) {
            minLon += 360;
        }
        if (maxLon > 180) {
            maxLon -= 360;
        }
        if (minLon <= maxLon && (center.longitude() - dLon < -180 || center.longitude() + dLon > 180)) {
            // Both ends wrapped past each other: the span covers every longitude.
            return new BoundingBox(minLat, -180, maxLat, 180);
        }
        return new BoundingBox(minLat, minLon, maxLat, maxLon);
    }
}
