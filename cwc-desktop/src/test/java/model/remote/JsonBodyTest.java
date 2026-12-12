package model.remote;

import model.WaterSourceType;
import model.geo.JsonReader;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JsonBodyTest {

    @Test
    void writesFlatObjectsThatParseBackExactly() {
        char[] secret = "päss\"w\\o\nrd".toCharArray();
        byte[] bytes = new JsonBody().text("name", "O'Brien \"x\"   \t").secret("password", secret)
                .number("lat", 33.7).number("lon", -84.39).number("ppm", 1_000_000).name("type", WaterSourceType.Well)
                .text("none", null).toBytes();
        Map<String, Object> parsed = JsonReader.parseObject(new String(bytes, StandardCharsets.UTF_8));
        assertEquals("O'Brien \"x\"   \t", parsed.get("name"));
        assertEquals(new String(secret), parsed.get("password"));
        assertEquals(33.7, parsed.get("lat"));
        assertEquals(-84.39, parsed.get("lon"));
        assertEquals(1_000_000.0, parsed.get("ppm"));
        assertEquals("Well", parsed.get("type"));
        assertEquals(null, parsed.get("none"));
        assertEquals(7, parsed.size());
        assertEquals("päss\"w\\o\nrd", new String(secret), "the caller's array is not changed");
    }

    @Test
    void nonFiniteNumbersAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new JsonBody().number("x", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new JsonBody().number("x", Double.POSITIVE_INFINITY));
    }
}
