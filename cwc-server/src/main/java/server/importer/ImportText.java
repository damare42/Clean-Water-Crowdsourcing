package server.importer;

import model.Validation;

/**
 * Text from an imported file as the import report shows it: short, on one line, with
 * invisible characters spelled out, so a hostile value can neither forge log lines nor look
 * like another name.
 */
final class ImportText {

    /** Longest value shown, in code points. */
    static final int MAX_SHOWN = 60;

    private ImportText() {
    }

    /**
     * @param text a value read from the file, or null
     * @return the value with control, format and separator characters (other than the plain
     *         space) written as {@code \}{@code uXXXX}, cut to {@value #MAX_SHOWN} code points
     *         with "..." after it; "(unreadable)" for null
     */
    static String show(String text) {
        if (text == null) {
            return "(unreadable)";
        }
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (shown == MAX_SHOWN) {
                out.append("...");
                break;
            }
            if (isInvisible(c)) {
                out.append(String.format("\\u%04X", c));
            } else {
                out.appendCodePoint(c);
            }
            shown++;
        }
        return out.toString();
    }

    private static boolean isInvisible(int c) {
        if (c == ' ') {
            return false;
        }
        // The core's invisible characters (as in usernames: format, control, separators, Hangul
        // fillers, variation selectors, braille blank ...), and everything else a report line
        // should not show as is: spaces other than the plain one, unassigned, private use and
        // lone surrogate code points.
        int type = Character.getType(c);
        return Validation.isInvisible(c) || type == Character.SPACE_SEPARATOR
                || type == Character.UNASSIGNED || type == Character.PRIVATE_USE || type == Character.SURROGATE;
    }
}
