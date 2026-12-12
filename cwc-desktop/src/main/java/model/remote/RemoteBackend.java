package model.remote;

import model.Account;
import model.AccountType;
import model.GeoPoint;
import model.MonthlyAverage;
import model.Permission;
import model.PurityHistory;
import model.PurityMetric;
import model.Validation;
import model.WaterPurityCondition;
import model.WaterPurityReport;
import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceType;
import model.client.AuthClient;
import model.client.Backend;
import model.client.ProfileClient;
import model.client.PurityReportClient;
import model.client.SignInResult;
import model.client.SourceReportClient;
import model.persistence.DataAccessException;
import model.service.PermissionDeniedException;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Month;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Server mode: the clients talk to the server's JSON API ({@code docs/api/openapi.json}).
 * The server checks every permission; the account type is only used here to choose which
 * screens to show. Server answers are turned into what the screens already handle:
 * <ul>
 *     <li>400 and 409: {@link IllegalArgumentException} with the server's message (the same
 *         messages as the core's validation, so fields are highlighted as in local mode);</li>
 *     <li>403: {@link PermissionDeniedException};</li>
 *     <li>401: {@link SessionEndedException} (the app returns to the sign-in page);</li>
 *     <li>429: {@link IllegalArgumentException} with the server's "try again in ..." message;</li>
 *     <li>other errors, unreachable server, unexpected answers: {@link DataAccessException}.</li>
 * </ul>
 */
public final class RemoteBackend implements Backend {

    private static final Logger LOGGER = Logger.getLogger(RemoteBackend.class.getName());
    /** Reports per page requested from the server (its maximum). */
    static final int PAGE = 500;
    /** At most this many reports are read for one list; a server sending more is not trusted. */
    static final int MAX_ITEMS = 200_000;

    private final ServerConnection connection;
    /** The account that registered or signed in last in this session, if any. */
    private volatile Account signedIn;

    private final ZoneId zone;
    private final int maxItems;

    /**
     * @param connection the connection to the server
     */
    public RemoteBackend(ServerConnection connection) {
        this(connection, ZoneId.systemDefault());
    }

    /**
     * @param connection the connection to the server
     * @param zone the time zone whose calendar months the purity history uses (this computer's)
     */
    public RemoteBackend(ServerConnection connection, ZoneId zone) {
        this(connection, zone, MAX_ITEMS);
    }

    RemoteBackend(ServerConnection connection, ZoneId zone, int maxItems) {
        this.connection = Objects.requireNonNull(connection, "connection");
        this.zone = Objects.requireNonNull(zone, "zone");
        this.maxItems = maxItems;
    }

    public ServerConnection connection() {
        return connection;
    }

    @Override
    public boolean isRemote() {
        return true;
    }

    @Override
    public String describe() {
        return "Server: " + connection.server().host();
    }

    // Auth and profile

    @Override
    public AuthClient auth() {
        return new AuthClient() {
            @Override
            public SignInResult signIn(String id, char[] password) {
                ServerConnection.Response r = connection.send("POST", "auth/login",
                        new JsonBody().text("username", id).secret("password", password).toBytes(), false);
                if (r.status() == 200) {
                    Account account = startSession(r);
                    return SignInResult.success(account);
                }
                if (r.status() == 401 || r.status() == 429 || r.status() == 400) {
                    return SignInResult.refused(r.detail().orElse("The server refused the sign-in."));
                }
                throw failure(r, "sign in");
            }

            @Override
            public Account register(String id, AccountType type, String fname, String lname, String email,
                                    String emailConfirm, char[] password, char[] passwordConfirm) {
                // The same checks as in local mode first (the confirmations never leave this computer).
                Validation.validateRegistration(id, type, fname, lname, email, emailConfirm, password,
                        passwordConfirm).ifPresent(error -> {
                            throw new IllegalArgumentException(error);
                        });
                ServerConnection.Response r = connection.send("POST", "auth/register", new JsonBody()
                        .text("username", id).name("accountType", type).text("firstName", fname)
                        .text("lastName", lname).text("email", email).secret("password", password).toBytes(), false);
                if (r.status() == 201) {
                    return startSession(r);
                }
                throw userError(r, "register");
            }

            @Override
            public Optional<Account> registeredAccount(String id) {
                Account account = signedIn;
                return account != null && account.getIdKey().equals(Validation.idKey(id))
                        ? Optional.of(account) : Optional.empty();
            }

            @Override
            public void signOut() {
                signedIn = null;
                if (!connection.hasSession()) {
                    return;
                }
                try {
                    connection.send("POST", "auth/logout", null, true);
                } catch (RuntimeException e) {
                    LOGGER.log(Level.INFO, "Could not log out on the server: {0}", e.getMessage());
                } finally {
                    connection.endSession();
                }
            }
        };
    }

    private Account startSession(ServerConnection.Response r) {
        Object token = r.body().get("token");
        if (!(token instanceof String t) || t.isBlank()) {
            throw new ServerUnavailableException("The server did not start a session");
        }
        Account account = account(object(r.body(), "account"));
        connection.startSession(t);
        signedIn = account;
        return account;
    }

    @Override
    public ProfileClient profile() {
        return new ProfileClient() {
            @Override
            public void updateProfile(Account self, String fname, String lname, String email, String phone,
                                      String address) {
                Validation.validateProfile(fname, lname, email).ifPresent(error -> {
                    throw new IllegalArgumentException(error);
                });
                ServerConnection.Response r = connection.send("PATCH", "me", new JsonBody()
                        .text("firstName", fname).text("lastName", lname).text("email", email)
                        .text("phone", phone).text("address", address).toBytes(), true);
                if (r.status() != 200) {
                    throw userError(r, "update the profile");
                }
                Account saved = account(r.body());
                self.updateProfile(saved.getFname(), saved.getLname(), saved.getEmail(), saved.getPhone(),
                        saved.getAddress());
            }

            @Override
            public boolean canChangePassword() {
                return true;
            }

            @Override
            public void changePassword(char[] current, char[] replacement) {
                ServerConnection.Response r = connection.send("POST", "auth/password", new JsonBody()
                        .secret("currentPassword", current).secret("newPassword", replacement).toBytes(), true);
                if (r.status() != 204) {
                    throw userError(r, "change the password");
                }
            }
        };
    }

    // Reports

    @Override
    public SourceReportClient sourceReports() {
        return new SourceReportClient() {
            @Override
            public List<WaterSourceReport> list(Account viewer) {
                return listAll("source-reports", viewer, Permission.VIEW_SOURCE_REPORTS, RemoteBackend::sourceReport);
            }

            @Override
            public Optional<WaterSourceReport> find(Account viewer, int number) {
                return findOne("source-reports/" + number, viewer, Permission.VIEW_SOURCE_REPORTS,
                        RemoteBackend::sourceReport);
            }

            @Override
            public WaterSourceReport submit(Account reporter, double latitude, double longitude, WaterSourceType type,
                                            WaterSourceCondition condition) {
                ServerConnection.Response r = connection.send("POST", "source-reports", new JsonBody()
                        .number("latitude", latitude).number("longitude", longitude)
                        .name("waterType", type).name("waterCondition", condition).toBytes(), true);
                if (r.status() == 201) {
                    return sourceReport(r.body());
                }
                throw denialOrUserError(r, reporter, Permission.SUBMIT_SOURCE_REPORT, "file the report");
            }

            @Override
            public OptionalInt nextNumber(Account actor) {
                return OptionalInt.empty();
            }
        };
    }

    @Override
    public PurityReportClient purityReports() {
        return new PurityReportClient() {
            @Override
            public List<WaterPurityReport> list(Account viewer) {
                return listAll("purity-reports", viewer, Permission.VIEW_PURITY_REPORTS, RemoteBackend::purityReport);
            }

            @Override
            public Optional<WaterPurityReport> find(Account viewer, int number) {
                return findOne("purity-reports/" + number, viewer, Permission.VIEW_PURITY_REPORTS,
                        RemoteBackend::purityReport);
            }

            @Override
            public WaterPurityReport submit(Account reporter, GeoPoint location, WaterPurityCondition condition,
                                            double virusPpm, double contaminantPpm) {
                ServerConnection.Response r = connection.send("POST", "purity-reports", new JsonBody()
                        .number("latitude", location.latitude()).number("longitude", location.longitude())
                        .name("overallCondition", condition).number("virusPpm", virusPpm)
                        .number("contaminantPpm", contaminantPpm).toBytes(), true);
                if (r.status() == 201) {
                    return purityReport(r.body());
                }
                throw denialOrUserError(r, reporter, Permission.SUBMIT_PURITY_REPORT, "file the report");
            }

            @Override
            public OptionalInt nextNumber(Account actor) {
                return OptionalInt.empty();
            }

            @Override
            public PurityHistory history(Account viewer, GeoPoint center, double radiusKm, int year,
                                         PurityMetric metric) {
                String query = "purity-history?lat=" + plain(center.latitude()) + "&lon=" + plain(center.longitude())
                        + "&radiusKm=" + plain(radiusKm) + "&year=" + year + "&metric=" + metric.name()
                        + "&zone=" + URLEncoder.encode(zone().getId(), StandardCharsets.UTF_8);
                ServerConnection.Response r = connection.send("GET", query, null, true);
                if (r.status() != 200) {
                    throw denialOrUserError(r, viewer, Permission.VIEW_PURITY_HISTORY, "load the history");
                }
                List<MonthlyAverage> months = new ArrayList<>();
                for (Object m : RemoteBackend.list(r.body(), "months")) {
                    Map<String, Object> month = asObject(m);
                    months.add(new MonthlyAverage(Month.of(integer(month, "month")), number(month, "average"),
                            integer(month, "reports")));
                }
                return new PurityHistory(center, radiusKm, year, metric, months);
            }

            @Override
            public ZoneId zone() {
                return zone;
            }
        };
    }

    /**
     * Reads every page of a list. The server must move forward ({@code nextAfter} greater than
     * the last {@code after}) and may send at most {@code maxItems} reports in all; otherwise
     * its answer is not trusted (it could make the app loop or run out of memory).
     */
    private <T> List<T> listAll(String path, Account viewer, Permission permission,
                                Function<Map<String, Object>, T> parse) {
        List<T> all = new ArrayList<>();
        int after = 0;
        while (true) {
            ServerConnection.Response r = connection.send("GET", path + "?limit=" + PAGE + "&after=" + after, null,
                    true);
            if (r.status() != 200) {
                throw denialOrUserError(r, viewer, permission, "load the reports");
            }
            for (Object item : list(r.body(), "items")) {
                if (all.size() >= maxItems) {
                    LOGGER.log(Level.WARNING, "The server sent more than {0} reports for {1}",
                            new Object[]{maxItems, path});
                    throw unexpected(new IllegalArgumentException("more than " + maxItems + " reports"));
                }
                all.add(parse.apply(asObject(item)));
            }
            Object next = r.body().get("nextAfter");
            if (next == null) {
                return List.copyOf(all);
            }
            int nextAfter = asInt(next);
            if (nextAfter <= after) {
                throw unexpected(new IllegalArgumentException("nextAfter does not move forward"));
            }
            after = nextAfter;
        }
    }

    private <T> Optional<T> findOne(String path, Account viewer, Permission permission,
                                    Function<Map<String, Object>, T> parse) {
        ServerConnection.Response r = connection.send("GET", path, null, true);
        if (r.status() == 200) {
            return Optional.of(parse.apply(r.body()));
        }
        if (r.status() == 404) {
            return Optional.empty();
        }
        throw denialOrUserError(r, viewer, permission, "load the report");
    }

    // Error mapping

    private static RuntimeException denialOrUserError(ServerConnection.Response r, Account actor, Permission permission,
                                                      String action) {
        if (r.status() == 403) {
            return new PermissionDeniedException(permission, actor == null ? null : actor.getType());
        }
        return userError(r, action);
    }

    private static RuntimeException userError(ServerConnection.Response r, String action) {
        if (r.status() == 400 || r.status() == 409 || r.status() == 429) {
            return new IllegalArgumentException(r.detail().orElse("The server refused to " + action + "."));
        }
        return failure(r, action);
    }

    private static DataAccessException failure(ServerConnection.Response r, String action) {
        LOGGER.log(Level.WARNING, "The server could not {0}: status {1}", new Object[]{action, r.status()});
        return new DataAccessException("The server could not " + action + " (error " + r.status()
                + "). Please try again later.");
    }

    // JSON to model

    static Account account(Map<String, Object> json) {
        try {
            return Account.create(AccountType.valueOf(text(json, "accountType")), text(json, "username"),
                    text(json, "firstName"), text(json, "lastName"), text(json, "email"), optionalText(json, "phone"),
                    optionalText(json, "address"));
        } catch (IllegalArgumentException e) {
            throw unexpected(e);
        }
    }

    static WaterSourceReport sourceReport(Map<String, Object> json) {
        try {
            return new WaterSourceReport(integer(json, "number"), text(json, "reporter"),
                    Instant.parse(text(json, "reportedAt")), number(json, "latitude"), number(json, "longitude"),
                    WaterSourceType.valueOf(text(json, "waterType")),
                    WaterSourceCondition.valueOf(text(json, "waterCondition")));
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw unexpected(e);
        }
    }

    static WaterPurityReport purityReport(Map<String, Object> json) {
        try {
            return new WaterPurityReport(integer(json, "number"), text(json, "reporter"),
                    Instant.parse(text(json, "reportedAt")),
                    new GeoPoint(number(json, "latitude"), number(json, "longitude")),
                    WaterPurityCondition.valueOf(text(json, "overallCondition")), number(json, "virusPpm"),
                    number(json, "contaminantPpm"));
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw unexpected(e);
        }
    }

    private static ServerUnavailableException unexpected(Exception e) {
        LOGGER.log(Level.WARNING, "Unexpected data from the server: {0}", e.getMessage());
        return new ServerUnavailableException("The server sent data this app does not understand.", e);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        throw unexpected(new IllegalArgumentException("not an object"));
    }

    private static Map<String, Object> object(Map<String, Object> json, String name) {
        return asObject(json.get(name));
    }

    private static List<?> list(Map<String, Object> json, String name) {
        if (json.get(name) instanceof List<?> list) {
            return list;
        }
        throw unexpected(new IllegalArgumentException(name + " is not a list"));
    }

    private static String text(Map<String, Object> json, String name) {
        if (json.get(name) instanceof String s) {
            return s;
        }
        throw new IllegalArgumentException(name + " is not text");
    }

    private static String optionalText(Map<String, Object> json, String name) {
        return json.get(name) instanceof String s ? s : "";
    }

    private static double number(Map<String, Object> json, String name) {
        if (json.get(name) instanceof Double d) {
            return d;
        }
        throw new IllegalArgumentException(name + " is not a number");
    }

    private static int integer(Map<String, Object> json, String name) {
        Object value = json.get(name);
        if (value == null) {
            throw new IllegalArgumentException(name + " is missing");
        }
        return asInt(value);
    }

    private static int asInt(Object value) {
        if (value instanceof Double d && d == Math.rint(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
            return d.intValue();
        }
        throw unexpected(new IllegalArgumentException("not a whole number"));
    }

    /** A plain decimal (the server takes no exponents), exact for the double. */
    static String plain(double value) {
        return BigDecimal.valueOf(value).toPlainString();
    }

    @Override
    public void close() {
        auth().signOut();
    }

    @Override
    public String toString() {
        return "RemoteBackend[" + connection + "]";
    }
}
