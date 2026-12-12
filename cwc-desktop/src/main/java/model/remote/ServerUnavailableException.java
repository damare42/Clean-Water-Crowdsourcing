package model.remote;

import model.persistence.DataAccessException;

/**
 * The server could not be reached, or answered with something unusable.
 */
public final class ServerUnavailableException extends DataAccessException {

    public ServerUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public ServerUnavailableException(String message) {
        super(message);
    }
}
