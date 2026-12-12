package model.remote;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A local HTTP server (JDK {@code HttpServer}, loopback only) that answers each request with
 * a response recorded from the real server: {@code src/test/resources/server-api/<name>.http}
 * holds "&lt;status&gt; &lt;content type&gt;", the Retry-After/Location headers if any, a blank line
 * and the body. Requests are kept for the test to check.
 */
final class StubServer implements AutoCloseable {

    /** A request as received. */
    record Request(String method, String pathAndQuery, Map<String, List<String>> headers, String body) {
        String header(String name) {
            List<String> values = headers.get(name);
            return values == null || values.isEmpty() ? null : values.get(0);
        }
    }

    private final HttpServer server;
    private final Map<String, String> routes = Collections.synchronizedMap(new HashMap<>());
    private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, java.util.concurrent.CountDownLatch> holds =
            Collections.synchronizedMap(new HashMap<>());

    StubServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "stub-server");
            t.setDaemon(true);
            return t;
        }));
        server.start();
    }

    /** @return the base URL, e.g. http://127.0.0.1:12345 */
    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * Answers "METHOD /api/v1/path?query" with a recorded response.
     */
    StubServer on(String method, String apiPath, String fixture) {
        routes.put(method + " /api/v1/" + apiPath, fixture);
        return this;
    }

    /**
     * Like {@link #on}, but the answer waits until the returned latch is released (at most
     * 10 seconds), so a test can act while the request is in flight.
     */
    java.util.concurrent.CountDownLatch hold(String method, String apiPath, String fixture) {
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        holds.put(method + " /api/v1/" + apiPath, release);
        on(method, apiPath, fixture);
        return release;
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    Request last() {
        return requests.get(requests.size() - 1);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body;
        try (InputStream in = exchange.getRequestBody()) {
            body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String target = exchange.getRequestURI().getRawPath()
                + (exchange.getRequestURI().getRawQuery() == null ? "" : "?" + exchange.getRequestURI().getRawQuery());
        Map<String, List<String>> headers = new HashMap<>();
        exchange.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(java.util.Locale.ROOT), v));
        requests.add(new Request(exchange.getRequestMethod(), target, headers, body));
        String fixture = routes.get(exchange.getRequestMethod() + " " + target);
        java.util.concurrent.CountDownLatch release = holds.get(exchange.getRequestMethod() + " " + target);
        if (release != null) {
            try {
                release.await(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (STALL_BODY.equals(fixture) || TRICKLE_BODY.equals(fixture)) {
            misbehave(exchange, fixture);
            return;
        }
        if (fixture == null) {
            exchange.sendResponseHeaders(599, -1);
            exchange.close();
            return;
        }
        Recorded r = load(fixture);
        r.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
        if (!r.contentType().isEmpty()) {
            exchange.getResponseHeaders().add("Content-Type", r.contentType());
        }
        byte[] bytes = r.body().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(r.status(), bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }

    /** Sends the headers (200, JSON, 1000 bytes announced) and then stalls the body. */
    static final String STALL_BODY = "!stall-body";
    /** Sends the headers and then the body one byte every 200 ms (over 3 minutes). */
    static final String TRICKLE_BODY = "!trickle-body";

    private static void misbehave(HttpExchange exchange, String how) {
        try {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 1000);
            OutputStream out = exchange.getResponseBody();
            out.write("{\"items\":[".getBytes(StandardCharsets.UTF_8));
            out.flush();
            for (int i = 0; i < 990; i++) {
                Thread.sleep(STALL_BODY.equals(how) ? 60_000 : 200);
                out.write(' ');
                out.flush();
            }
        } catch (IOException | InterruptedException e) {
            // the client gave up, or the stub was stopped
        } finally {
            exchange.close();
        }
    }

    /** A recorded response. */
    record Recorded(int status, String contentType, Map<String, String> headers, String body) {
    }

    static Recorded load(String name) {
        try (InputStream in = StubServer.class.getResourceAsStream("/server-api/" + name + ".http")) {
            if (in == null) {
                throw new IllegalArgumentException("No recorded response " + name);
            }
            // Checkouts with core.autocrlf (e.g. Windows CI) may turn the fixtures' line breaks into CRLF.
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            int blank = text.indexOf("\n\n");
            String[] head = text.substring(0, blank).split("\n");
            String[] status = head[0].split(" ", 2);
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < head.length; i++) {
                int colon = head[i].indexOf(':');
                headers.put(head[i].substring(0, colon).strip(), head[i].substring(colon + 1).strip());
            }
            return new Recorded(Integer.parseInt(status[0]), status.length > 1 ? status[1].strip() : "", headers,
                    text.substring(blank + 2));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
