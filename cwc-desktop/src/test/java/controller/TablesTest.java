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
        assertEquals("café 日本", Tables.revealInvisible("café 日本"), "other text is unchanged");
        assertEquals("", Tables.revealInvisible(null));
    }
}
