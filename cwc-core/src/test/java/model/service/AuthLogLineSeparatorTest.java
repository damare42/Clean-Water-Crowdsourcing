package model.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AuthLogLineSeparatorTest {

    @Test
    void forLogCleansUnicodeLineSeparators() {
        assertEquals("alice INFO forged", AuthService.forLog("alice INFO forged"));
    }
}
