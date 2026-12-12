package controller;

import java.util.OptionalInt;

/**
 * Small helpers shared by the pages.
 */
final class Pages {

    /** Shown instead of the next report number when only the server knows it. */
    static final String NUMBER_ASSIGNED_BY_SERVER = "New";

    private Pages() {
    }

    /**
     * @return the next report number as text, or {@value #NUMBER_ASSIGNED_BY_SERVER} if the
     *         server assigns it when the report is filed
     */
    static String numberText(OptionalInt next) {
        return next.isPresent() ? String.valueOf(next.getAsInt()) : NUMBER_ASSIGNED_BY_SERVER;
    }
}
