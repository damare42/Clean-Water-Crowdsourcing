package controller;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Names in the administrators' tables show their invisible characters.
 */
class TablesTest {

    @Test
    void invisibleCharactersAreSpelledOut() {
        assertEquals("ro<U+202E>ot", Tables.revealInvisible("ro‮ot"));
        assertEquals("<U+FEFF>bo<U+200B>b", Tables.revealInvisible("﻿bo​b"));
        assertEquals("a<U+0001>b", Tables.revealInvisible("a\u0001b"));
        // Invisible letters and symbols, and line breaks in stored text.
        assertEquals("ab<U+3164>cd", Tables.revealInvisible("ab\u3164cd"));
        assertEquals("<U+115F><U+1160><U+FFA0>", Tables.revealInvisible("\u115F\u1160\uFFA0"));
        assertEquals("a<U+2800>b<U+034F>c<U+FE0F>", Tables.revealInvisible("a\u2800b\u034Fc\uFE0F"));
        assertEquals("ab<U+E0100>", Tables.revealInvisible("ab\uDB40\uDD00"));
        assertEquals("one<U+2028>two<U+2029>", Tables.revealInvisible("one\u2028two\u2029"));
        assertEquals("café 日本 한글 e\u0301", Tables.revealInvisible("café 日本 한글 e\u0301"), "other text is unchanged");
        assertEquals("", Tables.revealInvisible(null));
    }
}
