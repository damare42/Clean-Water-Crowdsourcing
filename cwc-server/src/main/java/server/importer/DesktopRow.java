package server.importer;

/**
 * One row of a desktop database table as {@link DesktopDatabase} reads it: either valid, or
 * refused with the reason.
 *
 * @param <T> the checked value of a valid row
 */
public sealed interface DesktopRow<T> {

    /** A row that passed every check. */
    record Valid<T>(T value) implements DesktopRow<T> {
    }

    /**
     * A row that failed a check and must not be imported.
     *
     * @param what   how the import report names the row (cleaned for the log, e.g. a username
     *               or "source report 12")
     * @param key    for an account row, the username key it was stored under (so its reports
     *               can be held back too), if it could be read; otherwise null
     * @param reason why it was refused
     */
    record Invalid<T>(String what, String key, String reason) implements DesktopRow<T> {
    }
}
