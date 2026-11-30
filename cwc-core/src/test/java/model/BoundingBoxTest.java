package model;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoundingBoxTest {

    @Test
    void parseAcceptsFourPlainCoordinates() {
        assertEquals(new BoundingBox(-10, 170, 10, -170), BoundingBox.parse("-10,170,10,-170"));
        assertTrue(BoundingBox.parse("-10,170,10,-170").crossesAntimeridian());
        for (String bad : new String[]{null, "", "1,2,3", "1,2,3,4,5", "a,b,c,d", "91,0,92,0", "10,0,-10,0",
                "0,181,1,0", "1e1,0,20,0", "NaN,0,1,1"}) {
            assertEquals(BoundingBox.MSG_INVALID_BOX,
                    assertThrows(IllegalArgumentException.class, () -> BoundingBox.parse(bad)).getMessage(), bad);
        }
    }

    @Test
    void containsHandlesTheAntimeridian() {
        BoundingBox normal = new BoundingBox(-10, -20, 10, 20);
        assertTrue(normal.contains(new GeoPoint(0, 0)));
        assertTrue(normal.contains(new GeoPoint(10, 20)), "edges are inside");
        assertFalse(normal.contains(new GeoPoint(0, 21)));
        BoundingBox wrapped = new BoundingBox(-10, 170, 10, -170);
        assertTrue(wrapped.contains(new GeoPoint(0, 180)));
        assertTrue(wrapped.contains(new GeoPoint(0, -180)));
        assertTrue(wrapped.contains(new GeoPoint(0, 175)));
        assertTrue(wrapped.contains(new GeoPoint(0, -175)));
        assertFalse(wrapped.contains(new GeoPoint(0, 0)));
        assertFalse(wrapped.contains(new GeoPoint(11, 180)));
        assertTrue(BoundingBox.WORLD.contains(new GeoPoint(-90, 180)));
    }

    @Test
    void aroundWrapsAtTheAntimeridianAndOpensAtThePoles() {
        BoundingBox fiji = BoundingBox.around(new GeoPoint(-17, 179.5), 200);
        assertTrue(fiji.crossesAntimeridian(), fiji.toString());
        BoundingBox pole = BoundingBox.around(new GeoPoint(89.5, 10), 100);
        assertEquals(-180, pole.minLongitude());
        assertEquals(180, pole.maxLongitude());
        assertEquals(90, pole.maxLatitude());
        BoundingBox huge = BoundingBox.around(new GeoPoint(0, 0), 15_000);
        assertEquals(BoundingBox.WORLD.minLongitude(), huge.minLongitude());
        assertThrows(IllegalArgumentException.class, () -> BoundingBox.around(new GeoPoint(0, 0), 0));
    }

    /** Every point within the radius is in the box, wherever the circle is. */
    @Test
    void aroundHoldsEveryPointOfTheCircle() {
        Random random = new Random(42);
        for (int c = 0; c < 2000; c++) {
            double lat = c % 4 == 0 ? (random.nextBoolean() ? 1 : -1) * (85 + random.nextDouble() * 5)
                    : -90 + random.nextDouble() * 180;
            double lon = c % 4 == 1 ? (random.nextBoolean() ? 1 : -1) * (175 + random.nextDouble() * 5)
                    : -180 + random.nextDouble() * 360;
            GeoPoint center = new GeoPoint(lat, lon);
            double radius = Math.pow(10, random.nextDouble() * 4.3);    // 1 to 20000 km
            BoundingBox box = BoundingBox.around(center, radius);
            for (int p = 0; p < 50; p++) {
                // Points on and just inside the circle, in every direction.
                double bearing = random.nextDouble() * 2 * Math.PI;
                GeoPoint point = destination(center, bearing, radius * (0.9 + 0.1 * random.nextDouble()));
                if (point.distanceKm(center) <= radius) {
                    assertTrue(box.contains(point), center + " r=" + radius + " " + point + " " + box);
                }
            }
        }
    }

    private static GeoPoint destination(GeoPoint from, double bearing, double distanceKm) {
        double d = distanceKm / GeoPoint.EARTH_RADIUS_KM;
        double lat1 = Math.toRadians(from.latitude());
        double lon1 = Math.toRadians(from.longitude());
        double lat2 = Math.asin(Math.sin(lat1) * Math.cos(d) + Math.cos(lat1) * Math.sin(d) * Math.cos(bearing));
        double lon2 = lon1 + Math.atan2(Math.sin(bearing) * Math.sin(d) * Math.cos(lat1),
                Math.cos(d) - Math.sin(lat1) * Math.sin(lat2));
        double lon = Math.toDegrees(lon2);
        lon = ((lon + 540) % 360) - 180;
        return new GeoPoint(Math.max(-90, Math.min(90, Math.toDegrees(lat2))), Math.max(-180, Math.min(180, lon)));
    }
}
