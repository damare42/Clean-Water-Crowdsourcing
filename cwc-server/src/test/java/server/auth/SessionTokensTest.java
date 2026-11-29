package server.auth;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionTokensTest {

    @Test
    void tokensAre256RandomBitsAndHashedWithSha256() {
        SessionTokens tokens = new SessionTokens();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String token = tokens.newToken();
            assertEquals(43, token.length());
            assertTrue(SessionTokens.isWellFormed(token));
            assertTrue(seen.add(token));
        }
        assertEquals(32, SessionTokens.hash("x".repeat(43)).length);
        // SHA-256("abc")
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                java.util.HexFormat.of().formatHex(SessionTokens.hash("abc")));
        assertFalse(SessionTokens.isWellFormed(null));
        assertFalse(SessionTokens.isWellFormed("short"));
        assertFalse(SessionTokens.isWellFormed("x".repeat(42) + "="));
    }
}
