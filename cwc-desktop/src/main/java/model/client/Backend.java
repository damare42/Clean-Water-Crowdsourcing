package model.client;

import java.net.URI;
import java.util.Optional;

/**
 * Where the app's accounts and reports are: on this computer (the local SQLite database) or
 * on a server. The screens only talk to these clients, so they work the same way in both
 * modes; the server (or, locally, the core services) decides what each account may do.
 */
public interface Backend extends AutoCloseable {

    /**
     * @return true for a server, false for "This computer only"
     */
    boolean isRemote();

    /**
     * @return a short description for the user, e.g. "This computer only" or "Server: example.org"
     */
    String describe();

    /**
     * @return the server's privacy notice, opened in the browser; empty for "This computer only"
     */
    default Optional<URI> privacyPage() {
        return Optional.empty();
    }

    AuthClient auth();

    ProfileClient profile();

    SourceReportClient sourceReports();

    PurityReportClient purityReports();

    AdminClient admin();

    SecurityLogClient securityLog();

    /**
     * Forgets the session (and, for a server, its token); never throws.
     */
    @Override
    void close();
}
