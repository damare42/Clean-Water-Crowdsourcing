package server.web;

import model.security.SecurityEvent;

import org.springframework.http.HttpStatus;

/**
 * Limits on text fields of request bodies, on top of the core's validation rules: at most
 * {@value #MAX_TEXT} characters (the security log keeps 200) and no control characters or
 * Unicode line/paragraph separators.
 */
final class InputRules {

    /** Longest accepted text field. */
    static final int MAX_TEXT = 200;

    private InputRules() {
    }

    /**
     * @return true if the value is null, or at most {@value #MAX_TEXT} characters without
     *         control characters
     */
    static boolean isPlainText(String value) {
        if (value == null) {
            return true;
        }
        if (value.length() > MAX_TEXT) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (SecurityEvent.isLineBreaking(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param field the field name, for the message
     * @param value the value, or null
     * @throws ApiException (400) if the value is too long or contains control characters
     */
    static void text(String field, String value) {
        if (isPlainText(value)) {
            return;
        }
        if (value == null) {
            return;
        }
        if (value.length() > MAX_TEXT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, field + " must be at most " + MAX_TEXT + " characters");
        }
        for (int i = 0; i < value.length(); i++) {
            if (SecurityEvent.isLineBreaking(value.charAt(i))) {
                throw new ApiException(HttpStatus.BAD_REQUEST, field + " must not contain control characters");
            }
        }
    }
}
