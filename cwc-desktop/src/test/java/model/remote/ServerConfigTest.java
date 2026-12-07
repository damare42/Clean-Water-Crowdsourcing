package model.remote;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerConfigTest {

    @Test
    void httpsAnywhereAndHttpOnlyOnThisComputer() {
        assertEquals("https://cwc.example.org", ServerConfig.parse("https://cwc.example.org/").url());
        assertEquals("https://cwc.example.org:8443/water", ServerConfig.parse(" HTTPS://CWC.example.org:8443/water// ").url());
        assertEquals(URI.create("https://cwc.example.org/water/api/v1/auth/login"),
                ServerConfig.parse("https://cwc.example.org/water").api("auth/login"));
        assertEquals("http://127.0.0.1:8080", ServerConfig.parse("http://127.0.0.1:8080").url());
        assertEquals("http://localhost", ServerConfig.parse("http://localhost").url());
        assertEquals("[::1]:8080", ServerConfig.parse("http://[::1]:8080").host());
        assertEquals("cwc.example.org:8443", ServerConfig.parse("https://cwc.example.org:8443").host());
    }

    @Test
    void anythingElseIsRefused() {
        for (String bad : new String[]{null, "", "  ", "cwc.example.org", "http://cwc.example.org",
                "http://192.168.1.10:8080", "ftp://cwc.example.org", "https://user:pw@cwc.example.org",
                "https://cwc.example.org/?x=1", "https://cwc.example.org/#top", "https:///path", "file:///etc/passwd",
                "javascript:alert(1)", "https://" + "a".repeat(2001)}) {
            assertEquals(ServerConfig.MSG_INVALID_URL,
                    assertThrows(IllegalArgumentException.class, () -> ServerConfig.parse(bad)).getMessage(),
                    String.valueOf(bad));
        }
    }

    @Test
    void theSystemPropertyIsOptionalAndCheckedToo() {
        String old = System.getProperty(ServerConfig.PROPERTY);
        try {
            System.clearProperty(ServerConfig.PROPERTY);
            assertTrue(ServerConfig.fromSystemProperties().isEmpty());
            System.setProperty(ServerConfig.PROPERTY, "http://evil.example.org");
            assertTrue(ServerConfig.fromSystemProperties().isEmpty(), "plain http to another computer");
            System.setProperty(ServerConfig.PROPERTY, "https://cwc.example.org");
            assertEquals("https://cwc.example.org", ServerConfig.fromSystemProperties().orElseThrow().url());
        } finally {
            if (old == null) {
                System.clearProperty(ServerConfig.PROPERTY);
            } else {
                System.setProperty(ServerConfig.PROPERTY, old);
            }
        }
    }
}
