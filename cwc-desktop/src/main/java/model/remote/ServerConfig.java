package model.remote;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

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

    private static final int MAX_PORT = 65_535;
    /** A path segment: unreserved and sub-delimiter characters, ':' and '@' (RFC 3986), no %-escapes. */
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9._~!$&'()*+,;=:@-]+");

    private final URI base;
    private final String scheme;
    private final String host;
    private final int port;

    private ServerConfig(URI base, String scheme, String host, int port) {
        this.base = base;
        this.scheme = scheme;
        this.host = host;
        this.port = port;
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
        int port = uri.getPort();
        if (!uri.isAbsolute() || uri.isOpaque() || host.isEmpty() || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || (port != -1 && (port < 1 || port > MAX_PORT))) {
            return Optional.empty();
        }
        if (!scheme.equals("https") && !(scheme.equals("http") && LOOPBACK_HOSTS.contains(host))) {
            return Optional.empty();
        }
        Optional<String> path = checkPath(uri.getRawPath());
        if (path.isEmpty()) {
            return Optional.empty();
        }
        try {
            String bareHost = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
            URI base = new URI(scheme, null, bareHost, port, path.get() + "/", null, null);
            ServerConfig config = new ServerConfig(base, scheme, host, port);
            config.checkSameServer(base);
            return Optional.of(config);
        } catch (URISyntaxException | IllegalArgumentException | IllegalStateException e) {
            return Optional.empty();
        }
    }

    /**
     * @param raw the URL's raw path, or null
     * @return the path without trailing slashes ("" or "/a/b"), or empty if it has an empty
     *         segment (e.g. a leading "//", which would name another host), a "." or ".."
     *         segment, or characters other than plain path characters (no %-escapes)
     */
    private static Optional<String> checkPath(String raw) {
        String path = raw == null ? "" : raw;
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.isEmpty()) {
            return Optional.of("");
        }
        if (!path.startsWith("/")) {
            return Optional.empty();
        }
        for (String segment : path.substring(1).split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..") || !SEGMENT.matcher(segment).matches()) {
                return Optional.empty();
            }
        }
        return Optional.of(path);
    }

    /**
     * @throws IllegalStateException if the URL is not on this server (scheme, host and port)
     */
    private void checkSameServer(URI url) {
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        if (!scheme.equals(url.getScheme()) || !this.host.equals(host) || port != url.getPort()) {
            throw new IllegalStateException("A request would leave the configured server");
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
        URI url = base.resolve("api/v1/" + path);
        checkSameServer(url);
        return url;
    }

    /**
     * @return the server's privacy notice (its web client's {@code /privacy} page), on this server
     */
    public URI privacyPage() {
        URI url = base.resolve("privacy");
        checkSameServer(url);
        return url;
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
