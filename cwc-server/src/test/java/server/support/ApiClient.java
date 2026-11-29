package server.support;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A small HTTP client for API tests against the server on a random port. One instance is
 * one client: a browser (keeps cookies, sends the CSRF token once fetched) or the desktop
 * app (sends {@code X-CWC-Client: desktop}, then {@code Authorization: Bearer}). Its client
 * address is set with X-Forwarded-For (the tests trust 127.0.0.1 as a proxy).
 */
public final class ApiClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /** A response. */
    public record Response(int status, HttpHeaders headers, String body) {

        public JsonNode json() {
            return JSON.readTree(body);
        }

        public Optional<String> header(String name) {
            return headers.firstValue(name);
        }

        public List<String> setCookies() {
            return headers.allValues("Set-Cookie");
        }

        /** The "detail" of a problem response. */
        public String detail() {
            return json().path("detail").asString();
        }

        @Override
        public String toString() {
            return status + " " + body;
        }
    }

    private final String base;
    private final String clientIp;
    private final boolean desktop;
    private final Map<String, String> cookies = new LinkedHashMap<>();
    private String bearer;
    private String csrfToken;

    private ApiClient(String base, String clientIp, boolean desktop) {
        this.base = base;
        this.clientIp = clientIp;
        this.desktop = desktop;
    }

    /** A browser at the given address. */
    public static ApiClient browser(int port, String clientIp) {
        return new ApiClient("http://localhost:" + port, clientIp, false);
    }

    /** The desktop app at the given address. */
    public static ApiClient desktop(int port, String clientIp) {
        return new ApiClient("http://localhost:" + port, clientIp, true);
    }

    public String clientIp() {
        return clientIp;
    }

    /** Uses this Bearer token from now on (desktop). */
    public ApiClient useToken(String token) {
        this.bearer = token;
        return this;
    }

    public String token() {
        return bearer;
    }

    /** The cookies this browser holds. */
    public Map<String, String> cookies() {
        return Map.copyOf(cookies);
    }

    /** Fetches a CSRF token and sends it from now on. */
    public String fetchCsrf() {
        Response r = get("/api/v1/auth/csrf");
        if (r.status() != 200) {
            throw new IllegalStateException("No CSRF token: " + r);
        }
        csrfToken = r.json().path("token").asString();
        return csrfToken;
    }

    /** Stops sending the CSRF token. */
    public void forgetCsrf() {
        csrfToken = null;
    }

    public Response get(String path, String... headers) {
        return send("GET", path, null, headers);
    }

    public Response post(String path, String json, String... headers) {
        return send("POST", path, json, headers);
    }

    public Response patch(String path, String json, String... headers) {
        return send("PATCH", path, json, headers);
    }

    /**
     * @param headers extra headers as name, value pairs
     */
    public Response send(String method, String path, String json, String... headers) {
        HttpRequest.BodyPublisher body = json == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json);
        return send(method, path, body, json != null, headers);
    }

    /** Sends a body of unknown length (chunked). */
    public Response sendChunked(String method, String path, Supplier<InputStream> body, String... headers) {
        return send(method, path, HttpRequest.BodyPublishers.ofInputStream(body), true, headers);
    }

    private Response send(String method, String path, HttpRequest.BodyPublisher body, boolean isJson,
                          String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(30))
                .method(method, body)
                .header("X-Forwarded-For", clientIp)
                .header("Accept", "application/json, application/problem+json");
        if (isJson) {
            request.header("Content-Type", "application/json");
        }
        if (desktop) {
            request.header("X-CWC-Client", "desktop");
            if (bearer != null) {
                request.header("Authorization", "Bearer " + bearer);
            }
        } else {
            if (!cookies.isEmpty()) {
                List<String> pairs = new ArrayList<>();
                cookies.forEach((k, v) -> pairs.add(k + "=" + v));
                request.header("Cookie", String.join("; ", pairs));
            }
            if (csrfToken != null) {
                request.header("X-CSRF-TOKEN", csrfToken);
            }
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            Response r = new Response(response.statusCode(), response.headers(), response.body());
            if (!desktop) {
                remember(r.setCookies());
            }
            return r;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void remember(List<String> setCookies) {
        for (String header : setCookies) {
            String pair = header.split(";", 2)[0];
            int eq = pair.indexOf('=');
            String name = pair.substring(0, eq).strip();
            String value = pair.substring(eq + 1).strip();
            boolean expired = header.toLowerCase(java.util.Locale.ROOT).contains("max-age=0") || value.isEmpty();
            if (expired) {
                cookies.remove(name);
            } else {
                cookies.put(name, value);
            }
        }
    }

    /** JSON for a map of fields (values: String, char[], null or other JSON-able objects). */
    public static String json(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return JSON.writeValueAsString(map);
    }
}
