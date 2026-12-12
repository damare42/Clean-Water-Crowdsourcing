package server.importer;

/**
 * The file as a whole cannot be imported: it is not a database written by the desktop app,
 * fails SQLite's integrity check, or could not be read. The message says why, for the
 * operator; it never contains row values.
 */
public class DesktopFileException extends RuntimeException {

    public DesktopFileException(String message) {
        super(message);
    }

    public DesktopFileException(String message, Throwable cause) {
        super(message, cause);
    }
}
