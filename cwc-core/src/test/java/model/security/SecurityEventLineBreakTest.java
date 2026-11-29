package model.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityEventLineBreakTest {

    @Test
    void unicodeLineAndParagraphSeparatorsAreCleaned() {
        assertEquals("a b c d e", SecurityEvent.clean("a b c\u0085d\re"));
        assertTrue(SecurityEvent.isLineBreaking(' '));
        assertTrue(SecurityEvent.isLineBreaking('\n'));
        assertFalse(SecurityEvent.isLineBreaking('a'));
        assertFalse(SecurityEvent.isLineBreaking('é'));
    }
}
