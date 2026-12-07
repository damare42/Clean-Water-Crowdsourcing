package model.remote;

import model.geo.JsonReader;

import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The HTTP connection to the server's API (java.net.http): JSON in and out, the system
 * proxy settings, short timeouts, no redirects. It holds the session token in memory only:
 * it is sent as {@code Authorization: Bearer}, never written anywhere and never logged, and
 * forgotten on sign-out or when the server refuses it.
 * <p>
 * Every request is marked {@code X-CWC-Client: desktop}, so the server returns the token in
 * the body and expects no cookie and no CSRF token.
 */
public final class ServerConnection {

    private static final Logger LOGGER = Logger.getLogger(ServerConnection.class.getName());

    /** Time allowed to open a connection. */
    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    /** Time allowed for a whole request. */
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    /** Largest response read; the biggest real one (a page of 500 reports) is far smaller. */
    static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    /** Shown when the server refuses the session without saying why. */
    public static final String MSG_SESSION_ENDED = "Your session has ended. Please sign in again.";

    /** A response: the status, its JSON object (empty for 204) and the Retry-After header. */
    public record Response(int status, Map<String, Object> body, Optional<String> retryAfter) {

        /** @return the problem's "detail", if any */
        public Optional<String> detail() {
            return body.get("detail") instanceof String s && !s.isBlank() ? Optional.of(s) : Optional.empty();
        }
    }

    private final ServerConfig server;
    private final HttpClient http;
    private final ServerEvents events;
    private final String userAgent;
    private volatile String token;

    /**
     * @param server the server
     * @param http the HTTP client, e.g. {@link #newClient()}
     * @param events told about ended sessions and connection problems
     * @param userAgent the User-Agent to send
     */
    public ServerConnection(ServerConfig server, HttpClient http, ServerEvents events, String userAgent) {
        this.server = Objects.requireNonNull(server, "server");
        this.http = Objects.requireNonNull(http, "http");
        this.events = Objects.requireNonNull(events, "events");
        this.userAgent = Objects.requireNonNull(userAgent, "userAgent");
    }

    /**
     * @return a client with the system proxy settings, a {@link #CONNECT_TIMEOUT} and no redirects
     */
    public static HttpClient newClient() {
        return HttpClient.newBuilder()
                .proxy(ProxySelector.getDefault())
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public ServerConfig server() {
        return server;
    }

    /**
     * @return true while a session token is held
     */
    public boolean hasSession() {
        return token != null;
    }

    /** Keeps the token of a new session (in memory only). */
    void startSession(String newToken) {
        token = Objects.requireNonNull(newToken, "token");
    }

    /** Forgets the session token. */
    void endSession() {
        token = null;
    }

    /**
     * Sends a request and reads the answer. A 401 on a request with the session ends the
     * session: the app is told ({@link ServerEvents#sessionEnded}) and
     * {@link SessionEndedException} is thrown. Other statuses are returned for the caller to
     * interpret.
     *
     * @param method GET, POST, PATCH, ...
     * @param path the API path below /api/v1/, with any query
     * @param body the JSON body, or null; cleared after sending
     * @param withSession send the session token (the request needs a signed-in account)
     * @throws ServerUnavailableException if the server cannot be reached or answers with
     *         something that is not the API's JSON
     */
    public Response send(String method, String path, byte[] body, boolean withSession) {
        String sessionToken = token;
        if (withSession && sessionToken == null) {
            events.sessionEnded(MSG_SESSION_ENDED);
            throw new SessionEndedException(MSG_SESSION_ENDED);
        }
        URI uri = server.api(path);
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json, application/problem+json")
                .header("X-CWC-Client", "desktop")
                .header("User-Agent", userAgent)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        if (withSession) {
            request.header("Authorization", "Bearer " + sessionToken);
        }
        HttpResponse<InputStream> response;
        byte[] content;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                content = in.readNBytes(MAX_RESPONSE_BYTES + 1);
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Could not reach the server {0}: {1}",
                    new Object[]{server.host(), e.getClass().getSimpleName()});
            throw unavailable(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable(e);
        } finally {
            if (body != null) {
                Arrays.fill(body, (byte) 0);
            }
        }
        if (content.length > MAX_RESPONSE_BYTES) {
            throw unexpected(method, path, "response too large");
        }
        int status = response.statusCode();
        Map<String, Object> json = Map.of();
        if (content.length > 0) {
            String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
            if (!type.startsWith("application/json") && !type.startsWith("application/problem+json")) {
                throw unexpected(method, path, "status " + status + ", content type " + type);
            }
            try {
                json = JsonReader.parseObject(new String(content, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                throw unexpected(method, path, "status " + status + ", not JSON");
            }
        }
        events.serverAvailable();
        Response result = new Response(status, json, response.headers().firstValue("Retry-After"));
        if (status == 401 && withSession) {
            token = null;
            Object reason = json.get("reason");
            String message = reason == null ? MSG_SESSION_ENDED : result.detail().orElse(MSG_SESSION_ENDED);
            LOGGER.log(Level.INFO, "The server ended the session ({0})", reason == null ? "no reason" : reason);
            events.sessionEnded(message);
            throw new SessionEndedException(message);
        }
        return result;
    }

    private ServerUnavailableException unavailable(Exception cause) {
        String message = "Cannot reach the server " + server.host() + ". Check the connection and try again.";
        events.serverUnavailable(message);
        return new ServerUnavailableException(message, cause);
    }

    private ServerUnavailableException unexpected(String method, String path, String what) {
        LOGGER.log(Level.WARNING, "Unexpected answer from {0} to {1} {2}: {3}",
                new Object[]{server.host(), method, path.replaceAll("\\?.*", ""), what});
        String message = "The server " + server.host() + " sent an answer this app does not understand. "
                + "Is the address right?";
        events.serverUnavailable(message);
        return new ServerUnavailableException(message);
    }

    /** Never shows the token. */
    @Override
    public String toString() {
        return "ServerConnection[" + server.url() + (token == null ? "" : ", signed in") + "]";
    }
}
