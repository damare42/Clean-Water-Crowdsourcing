package server;

import model.Account;
import model.AccountType;
import model.GeoPoint;
import model.MonthlyAverage;
import model.PurityMetric;
import model.Validation;
import model.WaterPurityCondition;
import model.WaterPurityReport;
import model.WaterPurityReportDraft;
import model.service.AccountService;
import model.service.AuthService;
import model.service.PurityReportService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import server.persistence.ServerAccountRepository;
import server.persistence.ServerPurityReportRepository;
import server.support.ApiClient;
import server.support.ApiClient.Response;
import server.support.SettableClock;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static server.support.ApiClient.json;

/**
 * The P4.2 acceptance scenarios for reports and the purity history, over real HTTP against
 * the whole server: hermetically with in-memory storage ({@code ReportsApiTest}) and against
 * PostgreSQL ({@code ReportsApiIT}).
 */
abstract class ReportsApiScenarios {

    private static final AtomicInteger NEXT_ADDRESS = new AtomicInteger(1);
    protected static final String PASSWORD = "Secret123";

    @LocalServerPort
    protected int port;
    @Autowired
    protected SettableClock clock;
    @Autowired
    protected AuthService auth;
    @Autowired
    protected AccountService accountService;
    @Autowired
    protected ServerAccountRepository accounts;
    @Autowired
    protected ServerPurityReportRepository purityRepository;

    /** Empties all storage. */
    protected abstract void resetStorage();

    /** @return how many security log events of this core type there are */
    protected abstract int countSecurityEvents(String type);

    /** @return how many server events (e.g. RATE_LIMITED) of this type there are */
    protected abstract int countServerEvents(String type);

    @BeforeEach
    void startClean() {
        resetStorage();
        clock.set(SettableClock.START);
    }

    protected ApiClient desktop() {
        int n = NEXT_ADDRESS.getAndIncrement();
        return ApiClient.desktop(port, "203.0." + (n / 250) + "." + (1 + n % 250));
    }

    /** Registers an account of the type and returns its signed-in desktop client. */
    protected ApiClient signedIn(String username, AccountType type) {
        ApiClient client = desktop();
        if (type == AccountType.Admin) {
            auth.createFirstAdministrator(username, "Root", "Admin", "root@example.org", "root@example.org",
                    PASSWORD.toCharArray(), PASSWORD.toCharArray());
            Response login = client.post("/api/v1/auth/login", json("username", username, "password", PASSWORD));
            assertEquals(200, login.status(), login::toString);
            return client.useToken(login.json().path("token").asString());
        }
        Response r = client.post("/api/v1/auth/register", json("username", username, "accountType", type.name(),
                "firstName", "Alice", "lastName", "Smith", "email", username + "@example.org", "password", PASSWORD));
        assertEquals(201, r.status(), r::toString);
        return client.useToken(r.json().path("token").asString());
    }

    protected static Account admin() {
        return Account.create(AccountType.Admin, "root", "Root", "Admin", "root@example.org");
    }

    protected static String source(double lat, double lon) {
        return json("latitude", lat, "longitude", lon, "waterType", "Well", "waterCondition", "Potable");
    }

    protected static String purity(double lat, double lon, double virus, double contaminant) {
        return json("latitude", lat, "longitude", lon, "overallCondition", "Treatable", "virusPpm", virus,
                "contaminantPpm", contaminant);
    }

    private static final String HISTORY = "/api/v1/purity-history?lat=33.75&lon=-84.39&radiusKm=50&year=2026"
            + "&metric=Virus&zone=America/New_York";

    // 1. Role × endpoint matrix

    @Test
    void everyEndpointFollowsThePermissionMatrix() {
        ApiClient manager = signedIn("manny", AccountType.Manager);
        assertEquals(201, manager.post("/api/v1/source-reports", source(33.75, -84.39)).status());
        assertEquals(201, manager.post("/api/v1/purity-reports", purity(33.75, -84.39, 10, 20)).status());

        Map<String, ApiClient> clients = new LinkedHashMap<>();
        clients.put("anonymous", desktop());
        ApiClient banned = signedIn("banny", AccountType.User);
        accountService.setBanned(admin(), "banny", true);
        clients.put("banned", banned);
        clients.put("User", signedIn("user", AccountType.User));
        clients.put("Worker", signedIn("worker", AccountType.Worker));
        clients.put("Manager", manager);
        clients.put("Admin", signedIn("root", AccountType.Admin));

        // Expected status per endpoint for: anonymous, banned, User, Worker, Manager, Admin.
        Map<String, List<Integer>> expected = new LinkedHashMap<>();
        expected.put("POST /api/v1/source-reports", List.of(401, 401, 201, 201, 201, 403));
        expected.put("GET /api/v1/source-reports", List.of(401, 401, 200, 200, 200, 200));
        expected.put("GET /api/v1/source-reports/1", List.of(401, 401, 200, 200, 200, 200));
        expected.put("POST /api/v1/purity-reports", List.of(401, 401, 403, 201, 201, 403));
        expected.put("GET /api/v1/purity-reports", List.of(401, 401, 403, 200, 200, 403));
        expected.put("GET /api/v1/purity-reports/1", List.of(401, 401, 403, 200, 200, 403));
        expected.put("GET " + HISTORY, List.of(401, 401, 403, 403, 200, 403));

        Map<String, String> permissions = Map.of(
                "POST /api/v1/source-reports", "SUBMIT_SOURCE_REPORT",
                "GET /api/v1/source-reports", "VIEW_SOURCE_REPORTS",
                "GET /api/v1/source-reports/1", "VIEW_SOURCE_REPORTS",
                "POST /api/v1/purity-reports", "SUBMIT_PURITY_REPORT",
                "GET /api/v1/purity-reports", "VIEW_PURITY_REPORTS",
                "GET /api/v1/purity-reports/1", "VIEW_PURITY_REPORTS",
                "GET " + HISTORY, "VIEW_PURITY_HISTORY");
        int deniedBefore = countSecurityEvents("PERMISSION_DENIED");
        Set<String> deniedPairs = new HashSet<>();
        for (Map.Entry<String, List<Integer>> endpoint : expected.entrySet()) {
            String method = endpoint.getKey().substring(0, endpoint.getKey().indexOf(' '));
            String path = endpoint.getKey().substring(method.length() + 1);
            int i = 0;
            for (Map.Entry<String, ApiClient> client : clients.entrySet()) {
                String body = !method.equals("POST") ? null
                        : path.contains("purity") ? purity(1, 2, 3, 4) : source(1, 2);
                Response r = client.getValue().send(method, path, body);
                int want = endpoint.getValue().get(i++);
                assertEquals(want, r.status(), endpoint.getKey() + " as " + client.getKey() + ": " + r);
                if (want >= 400) {
                    assertEquals("application/problem+json", r.header("Content-Type").orElse(""));
                }
                if (want == 403) {
                    deniedPairs.add(client.getKey() + "|" + permissions.get(endpoint.getKey()));
                }
            }
        }
        assertEquals(deniedPairs.size(), countSecurityEvents("PERMISSION_DENIED") - deniedBefore,
                "the first denial of each permission for each account is in the security log");
    }

    @Test
    void repeatedDenialsAreRefusedButRecordedOnlyOncePerMinute() {
        ApiClient user = signedIn("user", AccountType.User);
        int denied = countSecurityEvents("PERMISSION_DENIED");
        int limited = countServerEvents("RATE_LIMITED");
        for (int i = 0; i < 100; i++) {
            Response r = user.get(i % 2 == 0 ? "/api/v1/purity-reports" : "/api/v1/purity-reports/1");
            assertEquals(403, r.status(), "request " + i);
        }
        assertEquals(denied + 1, countSecurityEvents("PERMISSION_DENIED"), "one row for 100 denials");
        assertEquals(limited + 1, countServerEvents("RATE_LIMITED"), "plus one row saying the rest were not");

        assertEquals(403, user.get(HISTORY).status());
        assertEquals(denied + 2, countSecurityEvents("PERMISSION_DENIED"), "another permission is recorded");
        assertEquals(403, signedIn("other", AccountType.User).get("/api/v1/purity-reports").status());
        assertEquals(denied + 3, countSecurityEvents("PERMISSION_DENIED"), "another account is recorded");

        clock.advance(Duration.ofMinutes(1));
        assertEquals(403, user.get("/api/v1/purity-reports").status());
        assertEquals(denied + 4, countSecurityEvents("PERMISSION_DENIED"), "recorded again after a minute");
        assertEquals(403, user.post("/api/v1/purity-reports", purity(1, 2, 3, 4)).status());
        assertEquals(403, user.post("/api/v1/purity-reports", purity(1, 2, 3, 4)).status());
        assertEquals(denied + 5, countSecurityEvents("PERMISSION_DENIED"), "creations too");
    }

    @Test
    void enumValuesInResponsesAreTheNamesRequestsTake() {
        ApiClient manager = signedIn("manny", AccountType.Manager);
        JsonNode source = manager.post("/api/v1/source-reports", json("latitude", 1, "longitude", 2,
                "waterType", "Oasis", "waterCondition", "Waste")).json();
        assertEquals("Oasis", source.path("waterType").asString());
        assertEquals("Waste", source.path("waterCondition").asString());
        JsonNode purity = manager.post("/api/v1/purity-reports", json("latitude", 1, "longitude", 2,
                "overallCondition", "Unsafe", "virusPpm", 5, "contaminantPpm", 6)).json();
        assertEquals("Unsafe", purity.path("overallCondition").asString());

        // Send every enum value of the responses back as it was received.
        assertEquals(201, manager.post("/api/v1/source-reports", json("latitude", 1, "longitude", 2,
                "waterType", source.path("waterType").asString(),
                "waterCondition", source.path("waterCondition").asString())).status());
        assertEquals(201, manager.post("/api/v1/purity-reports", json("latitude", 1, "longitude", 2,
                "overallCondition", purity.path("overallCondition").asString(), "virusPpm", 5,
                "contaminantPpm", 6)).status());
        for (PurityMetric metric : PurityMetric.values()) {
            JsonNode history = manager.get("/api/v1/purity-history?lat=1&lon=2&radiusKm=10&year=2026&metric="
                    + metric.name()).json();
            assertEquals(metric.name(), history.path("metric").asString(), "not the label " + metric);
            Response again = manager.get("/api/v1/purity-history?lat=1&lon=2&radiusKm=10&year=2026&metric="
                    + history.path("metric").asString());
            assertEquals(200, again.status(), again::toString);
            assertEquals(2, again.json().path("count").asInt());
        }
        JsonNode me = manager.get("/api/v1/auth/me").json();
        assertEquals("Manager", me.path("accountType").asString());
        assertEquals("VIEW_PURITY_HISTORY", me.path("permissions").get(4).asString());
    }

    @Test
    void numbersUseTheWholeIntegerRange() {
        ApiClient user = signedIn("user", AccountType.User);
        assertEquals(201, user.post("/api/v1/source-reports", source(1, 2)).status());
        Response last = user.get("/api/v1/source-reports?after=2147483647");
        assertEquals(200, last.status(), last::toString);
        assertEquals(0, last.json().path("items").size());
        assertEquals(List.of(1), numbers(user.get("/api/v1/source-reports?after=0000000000")));
        assertEquals(404, user.get("/api/v1/source-reports/2147483647").status());
        assertEquals(404, user.get("/api/v1/source-reports/1234567890").status(), "ten digits are a number");
        for (String tooBig : List.of("2147483648", "99999999999", "18446744073709551616")) {
            Response r = user.get("/api/v1/source-reports?after=" + tooBig);
            assertEquals(400, r.status(), tooBig + " " + r);
            assertEquals("after must be a report number from 0 to 2147483647", r.detail());
            Response n = user.get("/api/v1/source-reports/" + tooBig);
            assertEquals(400, n.status(), tooBig + " " + n);
            assertEquals("Report numbers go up to 2147483647", n.detail());
        }
        assertEquals(400, user.get("/api/v1/source-reports?limit=2147483648").status());
    }

    @Test
    void enumValuesMustBeExactlyTheConstantName() {
        ApiClient manager = signedIn("manny", AccountType.Manager);
        List<String> padded = List.of("Lake ", " Lake", "Lake\n", "Lake\t", "\tLake", "lake", "LAKE", "Lake\u00a0");
        for (String value : padded) {
            Response r = manager.post("/api/v1/source-reports", json("latitude", 1, "longitude", 2,
                    "waterType", value, "waterCondition", "Clear"));
            assertEquals(400, r.status(), "waterType '" + value + "' " + r);
            Response c = manager.post("/api/v1/source-reports", json("latitude", 1, "longitude", 2,
                    "waterType", "Lake", "waterCondition", value.replace("Lake", "Clear").replace("lake", "clear")
                            .replace("LAKE", "CLEAR")));
            assertEquals(400, c.status(), "waterCondition " + c);
            String condition = value.replace("Lake", "Safe").replace("lake", "safe").replace("LAKE", "SAFE");
            Response p = manager.post("/api/v1/purity-reports", json("latitude", 1, "longitude", 2,
                    "overallCondition", condition, "virusPpm", 1, "contaminantPpm", 1));
            assertEquals(400, p.status(), "overallCondition '" + condition + "' " + p);
        }
        assertEquals(0, manager.get("/api/v1/source-reports").json().path("items").size(), "nothing was stored");
        assertEquals(0, manager.get("/api/v1/purity-reports").json().path("items").size());
        assertEquals(201, manager.post("/api/v1/source-reports", json("latitude", 1, "longitude", 2,
                "waterType", "Lake", "waterCondition", "Clear")).status(), "the exact names still work");
        assertEquals(201, manager.post("/api/v1/purity-reports", json("latitude", 1, "longitude", 2,
                "overallCondition", "Safe", "virusPpm", 1, "contaminantPpm", 1)).status());
        for (String type : List.of("User ", " Worker", "Manager\n", "User\t")) {
            Response r = desktop().post("/api/v1/auth/register", json("username", "pad" + type.strip(),
                    "accountType", type, "firstName", "Al", "lastName", "Ice", "email", "a@example.org",
                    "password", PASSWORD));
            assertEquals(400, r.status(), "accountType '" + type + "' " + r);
        }
    }

    // 2. History parity with the core computation

    @Test
    void historyMatchesTheCoreComputationOnRandomData() {
        Random random = new Random(20261129);
        List<GeoPoint> hotspots = List.of(new GeoPoint(0, 179.9), new GeoPoint(-16.5, -179.8),
                new GeoPoint(89.7, 45), new GeoPoint(-89.6, -120), new GeoPoint(33.75, -84.39),
                new GeoPoint(51.5, -0.1), new GeoPoint(64.0, 179.0));
        Instant start = Instant.parse("2025-01-01T00:00:00Z");
        for (int i = 0; i < 600; i++) {
            GeoPoint where = i % 3 == 0 ? randomPoint(random)
                    : jitter(hotspots.get(random.nextInt(hotspots.size())), random, 3);
            Instant when = start.plusSeconds((long) (random.nextDouble() * 2 * 365 * 24 * 3600));
            purityRepository.add(new WaterPurityReportDraft("worker", when, where,
                    WaterPurityCondition.values()[random.nextInt(3)], Math.round(random.nextDouble() * 1e6) / 100.0,
                    random.nextInt(1_000_001)));
        }
        List<WaterPurityReport> all = purityRepository.findAll();
        ApiClient manager = signedIn("manny", AccountType.Manager);
        List<String> zones = List.of("UTC", "America/New_York", "Pacific/Kiritimati", "Pacific/Pago_Pago",
                "Asia/Kolkata", "Europe/Berlin");
        int nonEmpty = 0;
        for (int c = 0; c < 240; c++) {
            GeoPoint center = c % 2 == 0
                    ? jitter(all.get(random.nextInt(all.size())).getLocation(), random, 1)
                    : c % 5 == 1 ? jitter(hotspots.get(random.nextInt(hotspots.size())), random, 2)
                    : randomPoint(random);
            double radius = Math.min(Validation.MAX_RADIUS_KM, Math.pow(10, random.nextDouble() * 4.3));
            int year = 2025 + random.nextInt(2);
            PurityMetric metric = PurityMetric.values()[random.nextInt(2)];
            String zone = zones.get(random.nextInt(zones.size()));
            List<MonthlyAverage> expected = PurityReportService.monthlyAverages(all, center, radius, year, metric,
                    ZoneId.of(zone));
            Response r = manager.get("/api/v1/purity-history?lat=" + plain(center.latitude())
                    + "&lon=" + plain(center.longitude()) + "&radiusKm=" + plain(radius) + "&year=" + year
                    + "&metric=" + metric.name() + "&zone=" + zone);
            String where = "case " + c + " " + center + " r=" + radius + " " + year + " " + metric.name() + " " + zone;
            assertEquals(200, r.status(), where + " " + r);
            JsonNode months = r.json().path("months");
            assertEquals(expected.size(), months.size(), where);
            int count = 0;
            for (int m = 0; m < expected.size(); m++) {
                JsonNode got = months.get(m);
                assertEquals(expected.get(m).month().getValue(), got.path("month").asInt(), where);
                assertEquals(expected.get(m).reportCount(), got.path("reports").asInt(), where);
                assertEquals(expected.get(m).average(), got.path("average").asDouble(), where);
                count += expected.get(m).reportCount();
            }
            assertEquals(count, r.json().path("count").asInt(), where);
            if (!expected.isEmpty()) {
                nonEmpty++;
            }
        }
        assertTrue(nonEmpty >= 100, "enough cases with reports: " + nonEmpty);
    }

    /** The exact value of the double as a plain decimal (the API takes no exponents). */
    private static String plain(double value) {
        return new java.math.BigDecimal(value).toPlainString();
    }

    private static GeoPoint randomPoint(Random random) {
        return new GeoPoint(Math.toDegrees(Math.asin(2 * random.nextDouble() - 1)), -180 + 360 * random.nextDouble());
    }

    private static GeoPoint jitter(GeoPoint p, Random random, double degrees) {
        double lat = Math.max(-90, Math.min(90, p.latitude() + (random.nextDouble() * 2 - 1) * degrees));
        double lon = p.longitude() + (random.nextDouble() * 2 - 1) * degrees;
        lon = lon > 180 ? lon - 360 : lon < -180 ? lon + 360 : lon;
        return new GeoPoint(lat, lon);
    }

    // 3. Monotonic numbers, also under concurrent creates

    @Test
    void numbersAreConsecutivePerKindAlsoUnderConcurrentCreates() throws Exception {
        List<ApiClient> workers = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            workers.add(signedIn("worker" + i, AccountType.Worker));
        }
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> creates = new ArrayList<>();
            for (int i = 0; i < 48; i++) {
                ApiClient worker = workers.get(i % workers.size());
                boolean isPurity = i % 3 == 0;
                creates.add(() -> {
                    Response r = isPurity ? worker.post("/api/v1/purity-reports", purity(1, 2, 3, 4))
                            : worker.post("/api/v1/source-reports", source(1, 2));
                    assertEquals(201, r.status(), r::toString);
                    return r.json().path("number").asInt() * (isPurity ? -1 : 1);
                });
            }
            Set<Integer> source = new HashSet<>();
            Set<Integer> purity = new HashSet<>();
            for (Future<Integer> f : pool.invokeAll(creates)) {
                int n = f.get();
                assertTrue(n > 0 ? source.add(n) : purity.add(-n), "duplicate number " + n);
            }
            assertEquals(IntStream.rangeClosed(1, 32).boxed().toList(), source.stream().sorted().toList());
            assertEquals(IntStream.rangeClosed(1, 16).boxed().toList(), purity.stream().sorted().toList());
        } finally {
            pool.shutdownNow();
        }
        Response next = workers.get(0).post("/api/v1/source-reports", source(1, 2));
        assertEquals(33, next.json().path("number").asInt());
        assertEquals("/api/v1/source-reports/33", next.header("Location").orElseThrow());
    }

    // 4. Deleting an account keeps its reports, with the name snapshot

    @Test
    void deletingAnAccountKeepsItsReports() {
        ApiClient alice = signedIn("alice", AccountType.Worker);
        UUID oldId = accounts.findUuid("alice").orElseThrow();
        Response filed = alice.post("/api/v1/source-reports", source(10, 20));
        assertEquals(oldId.toString(), filed.json().path("reporterId").asString());
        assertEquals(201, alice.post("/api/v1/purity-reports", purity(10, 20, 1, 2)).status());

        accountService.deleteAccount(admin(), "alice");
        ApiClient newAlice = signedIn("alice", AccountType.Worker);
        assertEquals(201, newAlice.post("/api/v1/source-reports", source(11, 21)).status());

        JsonNode old = newAlice.get("/api/v1/source-reports/1").json();
        assertEquals("alice", old.path("reporter").asString(), "the name snapshot stays");
        assertEquals(oldId.toString(), old.path("reporterId").asString(), "still linked to the deleted account");
        JsonNode current = newAlice.get("/api/v1/source-reports/2").json();
        assertNotEquals(oldId.toString(), current.path("reporterId").asString(), "the new alice is another account");
        assertEquals("alice", newAlice.get("/api/v1/purity-reports/1").json().path("reporter").asString());
    }

    // Lists: bounding box (also across the 180th meridian) and keyset paging

    @Test
    void listsFilterByBoxAndPageWithoutGapsOrDuplicates() {
        ApiClient user = signedIn("user", AccountType.User);
        double[][] points = {{0, 179.5}, {0, -179.5}, {0, 0}, {10, 179.9}, {-5, -170}, {45, 90}, {-89.9, 0},
                {89.9, 180}, {0, -180}};
        for (double[] p : points) {
            assertEquals(201, user.post("/api/v1/source-reports", source(p[0], p[1])).status());
        }
        List<Integer> seen = new ArrayList<>();
        String after = "0";
        int pages = 0;
        while (after != null) {
            Response page = user.get("/api/v1/source-reports?limit=2&after=" + after);
            assertEquals(200, page.status(), page::toString);
            for (JsonNode item : page.json().path("items")) {
                seen.add(item.path("number").asInt());
            }
            JsonNode next = page.json().path("nextAfter");
            after = next.isNull() || next.isMissingNode() ? null : next.asString();
            pages++;
        }
        assertEquals(IntStream.rangeClosed(1, points.length).boxed().toList(), seen);
        assertEquals(5, pages);

        Response wrapped = user.get("/api/v1/source-reports?bbox=-10,170,20,-175");
        assertEquals(List.of(1, 2, 4, 9), numbers(wrapped), "8 is at 89.9 N, outside the box");
        assertEquals(List.of(8), numbers(user.get("/api/v1/source-reports?bbox=89,179,90,-179")));
        assertEquals(List.of(3), numbers(user.get("/api/v1/source-reports?bbox=-1,-1,1,1")));
        assertEquals(List.of(7), numbers(user.get("/api/v1/source-reports?bbox=-90,-180,-89,180")));
        assertEquals(List.of(5, 6, 7, 8, 9), numbers(user.get("/api/v1/source-reports?after=4&limit=500")));
        assertTrue(user.get("/api/v1/source-reports?after=9").json().path("nextAfter").isNull());
    }

    private static List<Integer> numbers(Response r) {
        assertEquals(200, r.status(), r::toString);
        List<Integer> numbers = new ArrayList<>();
        r.json().path("items").forEach(item -> numbers.add(item.path("number").asInt()));
        return numbers;
    }

    @Test
    void reportsAreStampedWithTheServerClockAndKeepTheirFields() {
        ApiClient worker = signedIn("worker", AccountType.Worker);
        clock.advance(Duration.ofMinutes(5));
        Response filed = worker.post("/api/v1/purity-reports", purity(-33.8688, 151.2093, 12.5, 0));
        assertEquals(201, filed.status(), filed::toString);
        JsonNode got = worker.get("/api/v1/purity-reports/1").json();
        assertEquals(SettableClock.START.plus(Duration.ofMinutes(5)).toString(), got.path("reportedAt").asString());
        assertEquals("worker", got.path("reporter").asString());
        assertEquals(-33.8688, got.path("latitude").asDouble());
        assertEquals(151.2093, got.path("longitude").asDouble());
        assertEquals("Treatable", got.path("overallCondition").asString());
        assertEquals(12.5, got.path("virusPpm").asDouble());
        assertEquals(0.0, got.path("contaminantPpm").asDouble());
        assertEquals(404, worker.get("/api/v1/purity-reports/2").status());
        assertEquals(404, worker.get("/api/v1/purity-reports/abc").status());
        assertEquals(404, worker.get("/api/v1/purity-reports/0").status());
    }

    @Test
    void newReportsAreLimitedPerAccount() {
        ApiClient user = signedIn("user", AccountType.User);
        for (int i = 0; i < 30; i++) {
            assertEquals(201, user.post("/api/v1/source-reports", source(1, 2)).status());
        }
        Response limited = user.post("/api/v1/source-reports", source(1, 2));
        assertEquals(429, limited.status());
        assertTrue(limited.header("Retry-After").isPresent());
        assertEquals(201, signedIn("other", AccountType.User).post("/api/v1/source-reports", source(1, 2)).status(),
                "other accounts are not affected");
        clock.advance(Duration.ofMinutes(1));
        assertEquals(201, user.post("/api/v1/source-reports", source(1, 2)).status());
    }

    // 6. Body limit, unknown fields, enums and other validation

    @Test
    void invalidReportsAndQueriesAreRefused() {
        ApiClient worker = signedIn("worker", AccountType.Worker);
        String path = "/api/v1/source-reports";
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("{\"latitude\":1,\"longitude\":2,\"waterType\":\"Well\",\"waterCondition\":\"Potable\",\"x\":1}",
                null);
        bad.put("{\"latitude\":1,\"longitude\":2,\"waterType\":\"Well\",\"waterCondition\":\"Potable\","
                + "\"reportedAt\":\"2020-01-01T00:00:00Z\"}", null);
        bad.put("{\"latitude\":1,\"longitude\":2,\"waterType\":\"well\",\"waterCondition\":\"Potable\"}", null);
        bad.put("{\"latitude\":1,\"longitude\":2,\"waterType\":3,\"waterCondition\":\"Potable\"}", null);
        bad.put("{\"latitude\":\"1\",\"longitude\":2,\"waterType\":\"Well\",\"waterCondition\":\"Potable\"}", null);
        bad.put("{\"latitude\":1,\"latitude\":2,\"longitude\":2,\"waterType\":\"Well\",\"waterCondition\":\"Potable\"}",
                null);
        bad.put("{\"longitude\":2,\"waterType\":\"Well\",\"waterCondition\":\"Potable\"}",
                Validation.MSG_INVALID_LATITUDE);
        bad.put(source(91, 0), Validation.MSG_INVALID_LATITUDE);
        bad.put(source(0, -180.5), Validation.MSG_INVALID_LONGITUDE);
        bad.put("{\"latitude\":1,\"longitude\":2,\"waterCondition\":\"Potable\"}", Validation.MSG_TYPE_REQUIRED);
        bad.put("{\"latitude\":1,\"longitude\":2,\"waterType\":\"Well\"}", Validation.MSG_CONDITION_REQUIRED);
        for (Map.Entry<String, String> e : bad.entrySet()) {
            Response r = worker.post(path, e.getKey());
            assertEquals(400, r.status(), e.getKey() + " " + r);
            if (e.getValue() != null) {
                assertEquals(e.getValue(), r.detail(), e.getKey());
            }
        }
        assertEquals(Validation.MSG_INVALID_VIRUS_PPM,
                worker.post("/api/v1/purity-reports", purity(1, 2, -1, 0)).detail());
        assertEquals(Validation.MSG_INVALID_CONTAMINANT_PPM,
                worker.post("/api/v1/purity-reports", purity(1, 2, 0, 1_000_001)).detail());
        assertEquals(Validation.MSG_PURITY_CONDITION_REQUIRED, worker.post("/api/v1/purity-reports",
                json("latitude", 1, "longitude", 2, "virusPpm", 1, "contaminantPpm", 1)).detail());
        assertEquals(400, worker.post("/api/v1/purity-reports", json("latitude", 1, "longitude", 2,
                "overallCondition", "safe", "virusPpm", 1, "contaminantPpm", 1)).status(), "exact enum names");
        assertEquals(413, worker.post(path, "{\"latitude\":1,\"pad\":\"" + "x".repeat(17_000) + "\"}").status());

        for (String query : List.of("bbox=1,2,3", "bbox=10,0,-10,5", "bbox=a,b,c,d", "limit=0", "limit=501",
                "limit=x", "after=-1", "after=1.5")) {
            Response r = worker.get(path + "?" + query);
            assertEquals(400, r.status(), query + " " + r);
        }
        ApiClient manager = signedIn("manny", AccountType.Manager);
        Map<String, String> history = new LinkedHashMap<>();
        history.put("lon=0&radiusKm=1&year=2026&metric=Virus", Validation.MSG_INVALID_LATITUDE);
        history.put("lat=0&lon=0&radiusKm=0&year=2026&metric=Virus", Validation.MSG_INVALID_RADIUS);
        history.put("lat=0&lon=0&radiusKm=20001&year=2026&metric=Virus", Validation.MSG_INVALID_RADIUS);
        history.put("lat=0&lon=0&radiusKm=1&year=1899&metric=Virus", Validation.MSG_INVALID_YEAR);
        history.put("lat=0&lon=0&radiusKm=1&year=2026&metric=virus", "metric must be Virus or Contaminant");
        history.put("lat=0&lon=0&radiusKm=1&year=2026&metric=Virus&zone=Mars/Base",
                "zone must be a time zone id such as Europe/Berlin or UTC");
        for (Map.Entry<String, String> e : history.entrySet()) {
            Response r = manager.get("/api/v1/purity-history?" + e.getKey());
            assertEquals(400, r.status(), e.getKey() + " " + r);
            assertEquals(e.getValue(), r.detail(), e.getKey());
        }
        assertEquals(0, worker.get(path).json().path("items").size(), "nothing was stored");
        assertEquals(0, worker.get("/api/v1/purity-reports").json().path("items").size());
    }
}
