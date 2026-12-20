package model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValidationTest {

    @ParameterizedTest
    @ValueSource(strings = {"a@b.co", "first.last@example.com", "x_y-z@sub.example.org"})
    void acceptsValidEmails(String email) {
        assertTrue(Validation.isValidEmail(email));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"plain", "a@b", "a@b.c", "@example.com", "a b@example.com", "a@@example.com"})
    void rejectsInvalidEmails(String email) {
        assertFalse(Validation.isValidEmail(email));
    }

    @Test
    void namesMustBeLettersOnly() {
        assertTrue(Validation.isValidName("Alice"));
        assertFalse(Validation.isValidName(""));
        assertFalse(Validation.isValidName(null));
        assertFalse(Validation.isValidName("Al1ce"));
        assertFalse(Validation.isValidName("Mary Ann"));
    }

    @Test
    void passwordMustBeAtLeastSixAlphanumericCharacters() {
        assertFalse(Validation.isValidPassword("abc12"));
        assertTrue(Validation.isValidPassword("abc123"));
        assertTrue(Validation.isValidPassword("abcdefghij1234"));
        assertFalse(Validation.isValidPassword("abc 123"));
        assertFalse(Validation.isValidPassword("abc!123"));
        assertFalse(Validation.isValidPassword((String) null));
        assertTrue(Validation.MSG_INVALID_PASSWORD.contains("at least 6"));
    }

    @Test
    void passwordCharArrayOverloadMatchesStringRules() {
        assertTrue(Validation.isValidPassword("abc123".toCharArray()));
        assertFalse(Validation.isValidPassword("abc12".toCharArray()));
        assertFalse(Validation.isValidPassword("abc 123".toCharArray()));
        assertFalse(Validation.isValidPassword((char[]) null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "alice", " alice ", "\talice\n", "Al1ce_x", "ali.ce@home"})
    void acceptsIdsWithTwoOrMoreNonWhitespaceCharacters(String id) {
        assertTrue(Validation.isValidId(id));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"a", " a ", "  ", "\t\t", "al ice", "al\tice", "a\u00A0b", "\u2003\u2003"})
    void rejectsShortOrWhitespaceIds(String id) {
        assertFalse(Validation.isValidId(id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ad‮min", "bo​b", "﻿bob", "b‌ob", "b‍ob", "b⁦ob",
            "b­ob", "a\u0001b", "a\u007Fb"})
    void newIdsMayNotContainInvisibleCharacters(String id) {
        assertTrue(Validation.isValidId(id), "an existing account with this id still loads and signs in");
        assertFalse(Validation.isValidNewId(id));
        assertTrue(Validation.hasInvisibleCharacters(id));
        assertEquals(Optional.of(Validation.MSG_INVISIBLE_ID), Validation.validateRegistration(id, AccountType.User,
                "Bob", "Smith", "b@example.com", "b@example.com", "secret1".toCharArray(), "secret1".toCharArray()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ab\u3164cd", "\u3164\u3164\u3164", "\u115Fab", "ab\u1160", "ab\uFFA0",   // Hangul fillers
            "ab\u2800cd",                                                                 // braille blank
            "a\u034Fb",                                                                   // grapheme joiner
            "ab\uFE00", "ab\uFE0F", "ab\uDB40\uDD00", "ab\uDB40\uDDEF",                    // variation selectors
            "ab\u180B", "ab\u180F", "ab\u17B4", "ab\u17B5",                               // Mongolian, Khmer
            "ab\u2065", "ab\uFFF0", "ab\uFFF8", "ab\uDB40\uDC00", "ab\uDB43\uDFFF"})       // reserved ignorables
    void newIdsMayNotContainInvisibleLettersAndSymbols(String id) {
        assertTrue(Validation.isValidId(id), "an existing account with this id still loads and signs in");
        assertFalse(Validation.isValidNewId(id));
        assertTrue(Validation.hasInvisibleCharacters(id));
        assertEquals(Optional.of(Validation.MSG_INVISIBLE_ID), Validation.validateRegistration(id, AccountType.User,
                "Bob", "Smith", "b@example.com", "b@example.com", "secret1".toCharArray(), "secret1".toCharArray()));
    }

    @Test
    void lineAndParagraphSeparatorsAreInvisibleAndNeverInAnId() {
        for (String id : new String[] {"ab\u2028cd", "ab\u2029cd"}) {
            assertTrue(Validation.hasInvisibleCharacters(id));
            assertFalse(Validation.isValidId(id), "whitespace");
            assertFalse(Validation.isValidNewId(id));
        }
    }

    /** Unicode's Default_Ignorable_Code_Point (DerivedCoreProperties.txt), as ranges. */
    private static final int[][] DEFAULT_IGNORABLE = {
            {0x00AD, 0x00AD}, {0x034F, 0x034F}, {0x061C, 0x061C}, {0x115F, 0x1160}, {0x17B4, 0x17B5},
            {0x180B, 0x180F}, {0x200B, 0x200F}, {0x202A, 0x202E}, {0x2060, 0x206F}, {0x3164, 0x3164},
            {0xFE00, 0xFE0F}, {0xFEFF, 0xFEFF}, {0xFFA0, 0xFFA0}, {0xFFF0, 0xFFF8}, {0x1BCA0, 0x1BCA3},
            {0x1D173, 0x1D17A}, {0xE0000, 0xE0FFF}};

    @Test
    void everyDefaultIgnorableCodePointIsInvisible() {
        for (int[] range : DEFAULT_IGNORABLE) {
            for (int c = range[0]; c <= range[1]; c++) {
                assertTrue(Validation.isInvisible(c), String.format("U+%04X", c));
            }
        }
        assertTrue(Validation.isInvisible(0x2800), "braille pattern blank");
        assertTrue(Validation.isInvisible(0x2028));
        assertTrue(Validation.isInvisible(0x2029));
        assertTrue(Validation.isInvisible(0x0000));
        assertTrue(Validation.isInvisible(0x009F));
    }

    @Test
    void visibleCharactersAreNotInvisible() {
        // Letters of many scripts, combining accents, digits, symbols, emoji and spaces (refused
        // in ids as whitespace, not as invisible).
        for (int c : new int[] {'a', 'Z', '0', '_', '.', 0x00E9, 0x0301, 0x05D0, 0x0627, 0x0915, 0x1100, 0x1161,
                0x3131, 0xAC00, 0x65E5, 0x2801, 0x27FF, 0xFE10, 0xFF21, 0xFFA1, 0x1F600, 0xE1000, ' ', 0x3000}) {
            assertFalse(Validation.isInvisible(c), String.format("U+%04X", c));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"bob", "café", "日本", "o'neil", "a.b-c_d", "  bob  ", "한글", "e\u0301mile",
            "\u1100\u1161", "ab\uD83D\uDE00"})
    void ordinaryIdsAreValidNewIds(String id) {
        assertTrue(Validation.isValidNewId(id));
    }

    @Test
    void idsAreNormalizedForDisplayAndLookup() {
        assertEquals("Alice", Validation.normalizeId("  Alice\t"));
        assertEquals("alice", Validation.idKey("  ALIce "));
        assertEquals(Validation.idKey("alice"), Validation.idKey("ALICE"));
        assertEquals(null, Validation.normalizeId(null));
        assertEquals(null, Validation.idKey(null));
    }

    @Test
    void coordinateRanges() {
        assertTrue(Validation.isValidLatitude(-90));
        assertTrue(Validation.isValidLatitude(90));
        assertFalse(Validation.isValidLatitude(90.5));
        assertFalse(Validation.isValidLatitude(Double.NaN));
        assertTrue(Validation.isValidLongitude(-180));
        assertTrue(Validation.isValidLongitude(180));
        assertFalse(Validation.isValidLongitude(-180.5));
        assertFalse(Validation.isValidLongitude(Double.NaN));
    }

    @Test
    void parseLatitudeAcceptsNumbersInRange() {
        assertEquals(33.77, Validation.parseLatitude(" 33.77 "));
        assertEquals(-90.0, Validation.parseLatitude("-90"));
        assertEquals(45.0, Validation.parseLatitude("+45"));
        assertEquals(45.0, Validation.parseLatitude("45."));
        assertEquals(0.5, Validation.parseLatitude(".5"));
        assertEquals(-0.5, Validation.parseLatitude("-.5"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "abc", "1,5", "91", "-90.1", "NaN", "Infinity", "-Infinity",
            "45d", "45f", "45D", "0x1p4", "0x10", "1e1", "1E1", "4.5e1", "+", "-", ".", "1.2.3",
            "--1", "4 5", "\u0664\u0665"})
    void parseLatitudeRejectsBadInput(String text) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Validation.parseLatitude(text));
        assertEquals(Validation.MSG_INVALID_LATITUDE, e.getMessage());
    }

    @Test
    void parseLongitudeAcceptsNumbersInRange() {
        assertEquals(-84.39, Validation.parseLongitude("-84.39"));
        assertEquals(180.0, Validation.parseLongitude("180"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"east", "181", "-180.01", "NaN", "90d", "0x1p4", "1e2"})
    void parseLongitudeRejectsBadInput(String text) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Validation.parseLongitude(text));
        assertEquals(Validation.MSG_INVALID_LONGITUDE, e.getMessage());
    }

    @Test
    void validateProfile() {
        assertEquals(Optional.empty(), Validation.validateProfile("Alice", "Smith", "a@example.com"));
        assertEquals(Optional.of(Validation.MSG_INVALID_NAME),
                Validation.validateProfile("", "Smith", "a@example.com"));
        assertEquals(Optional.of(Validation.MSG_INVALID_NAME),
                Validation.validateProfile("Alice", "Sm1th", "a@example.com"));
        assertEquals(Optional.of(Validation.MSG_INVALID_EMAIL),
                Validation.validateProfile("Alice", "Smith", "bad"));
    }

    private static Optional<String> register(String id, AccountType type, String email,
                                             String emailConfirm, String password,
                                             String passwordConfirm) {
        return Validation.validateRegistration(id, type, "Alice", "Smith", email, emailConfirm,
                password == null ? null : password.toCharArray(),
                passwordConfirm == null ? null : passwordConfirm.toCharArray());
    }

    @Test
    void validateRegistrationAcceptsValidForm() {
        assertEquals(Optional.empty(), register("alice", AccountType.User,
                "a@example.com", "a@example.com", "secret1", "secret1"));
    }

    @Test
    void validateRegistrationReportsFirstError() {
        assertEquals(Optional.of(Validation.MSG_INVALID_ID), register("a", AccountType.User,
                "a@example.com", "a@example.com", "secret1", "secret1"));
        assertEquals(Optional.of(Validation.MSG_INVALID_ID), register("al ice", AccountType.User,
                "a@example.com", "a@example.com", "secret1", "secret1"));
        assertEquals(Optional.of(Validation.MSG_ACCOUNT_TYPE_REQUIRED), register("alice", null,
                "a@example.com", "a@example.com", "secret1", "secret1"));
        assertEquals(Optional.of(Validation.MSG_INVALID_NAME),
                Validation.validateRegistration("alice", AccountType.User, "Alice", "",
                        "a@example.com", "a@example.com", "secret1".toCharArray(),
                        "secret1".toCharArray()));
        assertEquals(Optional.of(Validation.MSG_INVALID_EMAIL), register("alice", AccountType.User,
                "bad", "bad", "secret1", "secret1"));
        assertEquals(Optional.of(Validation.MSG_EMAIL_MISMATCH), register("alice", AccountType.User,
                "a@example.com", "b@example.com", "secret1", "secret1"));
        assertEquals(Optional.of(Validation.MSG_INVALID_PASSWORD), register("alice", AccountType.User,
                "a@example.com", "a@example.com", "short", "short"));
        assertEquals(Optional.of(Validation.MSG_PASSWORD_MISMATCH), register("alice", AccountType.User,
                "a@example.com", "a@example.com", "secret1", "secret2"));
        assertEquals(Optional.of(Validation.MSG_PASSWORD_MISMATCH), register("alice", AccountType.User,
                "a@example.com", "a@example.com", "secret1", null));
        assertEquals(Optional.of(Validation.MSG_INVALID_PASSWORD), register("alice", AccountType.User,
                "a@example.com", "a@example.com", null, null));
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "-0, 0", "0.5, 0.5", "+12, 12", " 7.25 , 7.25",
            "1000000, 1000000", ".5, 0.5", "3., 3"})
    void ppmParsesPlainDecimals(String text, double expected) {
        assertEquals(expected, Validation.parseVirusPpm(text));
        assertEquals(expected, Validation.parseContaminantPpm(text));
        assertEquals(0, Double.compare(Math.abs(expected), Validation.parseVirusPpm(text)), "never -0.0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "-1", "-0.001", "1000000.001", "1e3",
            "NaN", "Infinity", "-Infinity", "0x10", "5d", "5f", "1,5", "abc"})
    void ppmRejectsEverythingElse(String text) {
        IllegalArgumentException virus = assertThrows(IllegalArgumentException.class,
                () -> Validation.parseVirusPpm(text));
        assertEquals(Validation.MSG_INVALID_VIRUS_PPM, virus.getMessage());
        IllegalArgumentException contaminant = assertThrows(IllegalArgumentException.class,
                () -> Validation.parseContaminantPpm(text));
        assertEquals(Validation.MSG_INVALID_CONTAMINANT_PPM, contaminant.getMessage());
    }

    @Test
    void ppmNullIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Validation.parseVirusPpm(null));
    }

    @Test
    void isValidPpm() {
        assertTrue(Validation.isValidPpm(0));
        assertTrue(Validation.isValidPpm(Validation.MAX_PPM));
        assertFalse(Validation.isValidPpm(-Double.MIN_VALUE));
        assertFalse(Validation.isValidPpm(Double.NaN));
        assertFalse(Validation.isValidPpm(Double.POSITIVE_INFINITY));
    }

    @Test
    void radiusMustBePositiveAndAtMost20000() {
        assertEquals(1.0, Validation.parseRadiusKm("1"));
        assertEquals(0.25, Validation.parseRadiusKm(" .25 "));
        assertEquals(20000.0, Validation.parseRadiusKm("20000"));
        for (String bad : new String[]{"0", "-1", "20000.5", "1e2", "NaN", "", null, "abc"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> Validation.parseRadiusKm(bad), String.valueOf(bad));
            assertEquals(Validation.MSG_INVALID_RADIUS, e.getMessage());
        }
    }

    @Test
    void yearMustBeDigitsInRange() {
        assertEquals(2016, Validation.parseYear("2016"));
        assertEquals(1900, Validation.parseYear(" 1900 "));
        assertEquals(9999, Validation.parseYear("9999"));
        for (String bad : new String[]{"1899", "10000", "-2016", "+2016", "20.16", "２０１６", "", null, "year"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> Validation.parseYear(bad), String.valueOf(bad));
            assertEquals(Validation.MSG_INVALID_YEAR, e.getMessage());
        }
    }
}
