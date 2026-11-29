package server.web;

import org.junit.jupiter.api.Test;
import server.config.CwcProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SecurityConfigurationTest {

    @Test
    void contentSecurityPolicyIsStrictAndOnlyAddsTheTileHost() {
        CwcProperties properties = new CwcProperties();
        assertEquals("default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
                + "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'; object-src 'none'",
                SecurityConfiguration.contentSecurityPolicy(properties));
        properties.getWeb().setTileHost("tiles.example.org");
        assertEquals(true, SecurityConfiguration.contentSecurityPolicy(properties)
                .contains("img-src 'self' data: https://tiles.example.org;"));
        assertThrows(IllegalArgumentException.class,
                () -> properties.getWeb().setTileHost("x; script-src *"), "no policy injection");
    }
}
