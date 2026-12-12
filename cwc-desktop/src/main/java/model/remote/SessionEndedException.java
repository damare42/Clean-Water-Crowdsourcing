package model.remote;

import model.persistence.DataAccessException;

/**
 * The server refused the session: the user has to sign in again. The message says why
 * (e.g. the ban message).
 */
public final class SessionEndedException extends DataAccessException {

    public SessionEndedException(String message) {
        super(message);
    }
}
