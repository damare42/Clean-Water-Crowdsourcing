package model.remote;

/**
 * What the app is told about the connection to the server. Called on the thread that made
 * the request; implementations hand the work to the UI thread themselves.
 */
public interface ServerEvents {

    /**
     * The server refused the session (expired, signed out, banned, deleted, password changed
     * elsewhere): the app returns to the sign-in page with the message.
     *
     * @param message the server's reason, or a general one
     */
    void sessionEnded(String message);

    /**
     * The server could not be reached.
     *
     * @param message a message for the user
     */
    void serverUnavailable(String message);

    /** A request reached the server again. */
    void serverAvailable();

    /** Does nothing. */
    ServerEvents NONE = new ServerEvents() {
        @Override
        public void sessionEnded(String message) {
        }

        @Override
        public void serverUnavailable(String message) {
        }

        @Override
        public void serverAvailable() {
        }
    };
}
