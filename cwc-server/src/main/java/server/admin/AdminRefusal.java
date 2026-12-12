package server.admin;

/**
 * An administrator action that cannot be done: there is no such account, or it conflicts
 * with the account's state (e.g. acting on oneself, banning a banned account). Carries a
 * message for the client and no stack trace.
 */
public final class AdminRefusal extends RuntimeException {

    /** Why the action was refused. */
    public enum Kind {
        /** There is no such (not deleted) account. */
        NOT_FOUND,
        /** The action conflicts with the account's state or with who is acting. */
        CONFLICT
    }

    private final Kind kind;

    AdminRefusal(Kind kind, String message) {
        super(message, null, false, false);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
