package model.remote;

import model.geo.JsonReader;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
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
 * forgotten on sign-out or when the server refuses it. A refusal only forgets the token the
 * refused request carried: an answer that arrives after a new sign-in leaves the new
 * session alone.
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
    private final Duration requestTimeout;
    private final AtomicReference<String> token = new AtomicReference<>();

    /**
     * @param server the server
     * @param http the HTTP client, e.g. {@link #newClient()}
     * @param events told about ended sessions and connection problems
     * @param userAgent the User-Agent to send
     */
    public ServerConnection(ServerConfig server, HttpClient http, ServerEvents events, String userAgent) {
        this(server, http, events, userAgent, REQUEST_TIMEOUT);
    }

    /**
     * @param requestTimeout the most a whole request may take, answer body included (tests use
     *                       a short one)
     */
    ServerConnection(ServerConfig server, HttpClient http, ServerEvents events, String userAgent,
                     Duration requestTimeout) {
        this.server = Objects.requireNonNull(server, "server");
        this.http = Objects.requireNonNull(http, "http");
        this.events = Objects.requireNonNull(events, "events");
        this.userAgent = Objects.requireNonNull(userAgent, "userAgent");
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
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
        return token.get() != null;
    }

    /** Keeps the token of a new session (in memory only). */
    void startSession(String newToken) {
        token.set(Objects.requireNonNull(newToken, "token"));
    }

    /** Forgets the session token. */
    void endSession() {
        token.set(null);
    }

    /**
     * Forgets the session token if it is still the given one.
     *
     * @param refused the token the server refused
     * @return true if that was the session's token (and is now forgotten)
     */
    boolean endSessionIf(String refused) {
        return refused != null && token.compareAndSet(refused, null);
    }

    /**
     * Sends a request and reads the answer. A 401 on a request with the session ends that
     * session: {@link SessionEndedException} is thrown, and if the refused token is still
     * the current one it is forgotten and the app is told ({@link ServerEvents#sessionEnded});
     * a session started meanwhile is kept. Other statuses are returned for the caller to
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
        String sessionToken = token.get();
        if (withSession && sessionToken == null) {
            events.sessionEnded(MSG_SESSION_ENDED);
            throw new SessionEndedException(MSG_SESSION_ENDED);
        }
        URI uri = server.api(path);
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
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
        HttpResponse<byte[]> response;
        byte[] content;
        // One deadline for the whole exchange, body included: HttpRequest.timeout only covers
        // the response headers, and a server (or proxy) that stalls the body must not hang the app.
        CompletableFuture<HttpResponse<byte[]>> exchange =
                http.sendAsync(request.build(), info -> new CappedBody(MAX_RESPONSE_BYTES));
        try {
            response = exchange.get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
            content = response.body();
        } catch (TimeoutException e) {
            exchange.cancel(true);
            LOGGER.log(Level.WARNING, "The server {0} did not answer within {1} s",
                    new Object[]{server.host(), requestTimeout.toSeconds()});
            throw unavailable(e);
        } catch (ExecutionException e) {
            LOGGER.log(Level.WARNING, "Could not reach the server {0}: {1}",
                    new Object[]{server.host(), e.getCause() == null ? "?" : e.getCause().getClass().getSimpleName()});
            throw unavailable(e);
        } catch (InterruptedException e) {
            exchange.cancel(true);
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
            Object reason = json.get("reason");
            String message = reason == null ? MSG_SESSION_ENDED : result.detail().orElse(MSG_SESSION_ENDED);
            if (endSessionIf(sessionToken)) {
                LOGGER.log(Level.INFO, "The server ended the session ({0})", reason == null ? "no reason" : reason);
                events.sessionEnded(message);
            } else {
                LOGGER.log(Level.FINE, "A refusal for an earlier session arrived late; the current session stays");
            }
            throw new SessionEndedException(message);
        }
        return result;
    }

    private ServerUnavailableException unavailable(Exception cause) {
        String message = cause instanceof TimeoutException
                ? "The server " + server.host() + " did not answer in time. Check the connection and try again."
                : "Cannot reach the server " + server.host() + ". Check the connection and try again.";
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

    /**
     * Collects an answer body up to a size limit; past it the download is cancelled and the
     * body is the limit plus one byte (so the caller sees it is too large).
     */
    private static final class CappedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int cap;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private Flow.Subscription subscription;

        CappedBody(int cap) {
            this.cap = cap;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            subscription = s;
            s.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (result.isDone()) {
                return;
            }
            for (ByteBuffer item : items) {
                byte[] chunk = new byte[item.remaining()];
                item.get(chunk);
                bytes.write(chunk, 0, chunk.length);
                if (bytes.size() > cap) {
                    subscription.cancel();
                    result.complete(java.util.Arrays.copyOf(bytes.toByteArray(), cap + 1));
                    return;
                }
            }
        }

        @Override
        public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            result.complete(bytes.toByteArray());
        }
    }

    /** Never shows the token. */
    @Override
    public String toString() {
        return "ServerConnection[" + server.url() + (token.get() == null ? "" : ", signed in") + "]";
    }
}
