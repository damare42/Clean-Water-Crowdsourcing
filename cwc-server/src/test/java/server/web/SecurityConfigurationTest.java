package server.web;

import org.junit.jupiter.api.Test;
import server.config.CwcProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SecurityConfigurationTest {

    @Test
    void contentSecurityPolicyIsStrictAndOnlyAddsTheTileOrigin() {
        CwcProperties properties = new CwcProperties();
        assertEquals("default-src 'none'; script-src 'self'; style-src 'self'; "
                        + "img-src 'self' data: https://tile.openstreetmap.org; "
                        + "connect-src 'self' https://tile.openstreetmap.org; frame-ancestors 'none'; base-uri 'none'; "
                        + "form-action 'self'; object-src 'none'",
                SecurityHeaders.contentSecurityPolicy(properties), "the development default: OpenStreetMap");

        properties.getWeb().setTileUrl("https://api.maptiler.com/maps/streets-v2/{z}/{x}/{y}.png?key={key}");
        properties.getWeb().setTileKey("abcDEF123");
        properties.getWeb().setTileAttribution("&copy; <a href=\"https://www.maptiler.com/copyright/\">MapTiler</a>");
        String policy = SecurityHeaders.contentSecurityPolicy(properties);
        assertEquals(true, policy.contains("img-src 'self' data: https://api.maptiler.com;"), policy);
        assertEquals(true, policy.contains("connect-src 'self' https://api.maptiler.com;"), policy);
        assertEquals(false, policy.contains("abcDEF123"), "the key is not part of the policy");

        properties.getWeb().setTileUrl("https://x;script-src*/{z}/{x}/{y}.png?key={key}");
        assertThrows(IllegalStateException.class, () -> SecurityHeaders.contentSecurityPolicy(properties),
                "no policy injection");
    }
}
