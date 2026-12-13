package server.importer;

import java.util.Arrays;
import java.util.Optional;

/**
 * What {@code import-sqlite} does with a desktop account whose username (ignoring case) is
 * already taken on the server.
 */
public enum ConflictMode {
    /** Leave the account and its reports out (the default). */
    SKIP("skip"),
    /** Import the account under a free username: {@code name-2}, {@code name-3}, ... */
    RENAME("rename"),
    /**
     * If the server account has the same e-mail address (ignoring case), give it the desktop
     * account's reports and keep it as it is (password, role, profile, ban); otherwise
     * {@link #RENAME}.
     */
    MERGE_BY_EMAIL("merge-by-email");

    private final String option;

    ConflictMode(String option) {
        this.option = option;
    }

    /**
     * @return the value of {@code --on-conflict} for this mode
     */
    public String option() {
        return option;
    }

    /**
     * @param value the value of {@code --on-conflict}
     * @return the mode, if the value names one
     */
    public static Optional<ConflictMode> parse(String value) {
        return Arrays.stream(values()).filter(mode -> mode.option.equals(value)).findFirst();
    }
}
