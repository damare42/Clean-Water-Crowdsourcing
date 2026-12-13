package server.importer;

/**
 * The import was refused before anything was written (e.g. the file was imported before and
 * {@code --force} was not given). The message is for the operator.
 */
public class ImportRefusedException extends RuntimeException {

    public ImportRefusedException(String message) {
        super(message);
    }
}
