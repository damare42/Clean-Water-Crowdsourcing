package model.remote;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The address of a Clean Water Crowdsourcing server, checked as strictly as the location
 * lookup's URL ({@code model.geo.GeoConfig}): an {@code https://} URL, or an
 * {@code http://} URL on this computer (127.0.0.1, localhost, [::1]) for testing. No user
 * name or password in the URL, no query and no fragment; a path is allowed (a server behind
 * a prefix). The API is under {@code <url>/api/v1}.
 */
public final class ServerConfig {
    private static final Logger LOGGER = Logger.getLogger(ServerConfig.class.getName());

    /** The system property with the server URL, e.g. {@code -Dcwc.server.url=https://cwc.example.org}. */
    public static final String PROPERTY = "cwc.server.url";
    /** Shown when a URL is refused. */
    public static final String MSG_INVALID_URL = "The server address must start with https:// "
            + "(or http:// for a server on this computer) and contain no user name, query or #";

    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]");
    private static final int MAX_LENGTH = 2000;

    private final URI base;

    private ServerConfig(URI base) {
        this.base = base;
    }

    /**
     * @param text a server URL as typed
     * @return the configuration
     * @throws IllegalArgumentException with {@link #MSG_INVALID_URL} if the URL is not acceptable
     */
    public static ServerConfig parse(String text) {
        return check(text).orElseThrow(() -> new IllegalArgumentException(MSG_INVALID_URL));
    }

    /**
     * @return the server from {@value #PROPERTY}, if it is set to an acceptable URL (an
     *         unacceptable one is ignored with a warning)
     */
    public static Optional<ServerConfig> fromSystemProperties() {
        String value = System.getProperty(PROPERTY);
        if (value == null || value.isBlank() || value.strip().equals("${" + PROPERTY + "}")) {
            return Optional.empty();
        }
        Optional<ServerConfig> config = check(value);
        if (config.isEmpty()) {
            LOGGER.log(Level.WARNING, "Ignoring -D{0}: not an https URL (or an http URL on this computer)", PROPERTY);
        }
        return config;
    }

    private static Optional<ServerConfig> check(String text) {
        if (text == null || text.isBlank() || text.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        URI uri;
        try {
            uri = new URI(text.strip());
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!uri.isAbsolute() || uri.isOpaque() || host.isEmpty() || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return Optional.empty();
        }
        if (!scheme.equals("https") && !(scheme.equals("http") && LOOPBACK_HOSTS.contains(host))) {
            return Optional.empty();
        }
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        try {
            return Optional.of(new ServerConfig(new URI(scheme, null, host.startsWith("[")
                    ? host.substring(1, host.length() - 1) : host, uri.getPort(), null, null, null)
                    .resolve(path.isEmpty() ? "/" : path + "/")));
        } catch (URISyntaxException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * @return the server's base URL, ending in "/"
     */
    public URI baseUrl() {
        return base;
    }

    /**
     * @param path an API path below {@code /api/v1/}, e.g. "auth/login" or "source-reports?after=0"
     * @return the full URL
     */
    public URI api(String path) {
        return base.resolve("api/v1/" + path);
    }

    /**
     * @return the base URL as text, without the trailing "/" (what the user sees and what is remembered)
     */
    public String url() {
        String s = base.toString();
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    /**
     * @return the host (with the port if one is given), for display
     */
    public String host() {
        return base.getPort() == -1 ? base.getHost() : base.getHost() + ":" + base.getPort();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ServerConfig other && other.base.equals(base);
    }

    @Override
    public int hashCode() {
        return Objects.hash(base);
    }

    @Override
    public String toString() {
        return url();
    }
}
