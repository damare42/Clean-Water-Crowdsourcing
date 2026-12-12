package model.client;

import fxapp.AppContext;
import model.Account;
import model.AccountSummary;
import model.AccountType;
import model.GeoPoint;
import model.PurityHistory;
import model.PurityMetric;
import model.WaterPurityCondition;
import model.WaterPurityReport;
import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceType;
import model.Validation;
import model.service.AccountService;
import model.service.LoginResult;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * "This computer only": the core services on the local SQLite database, exactly as the app
 * used them before server mode existed.
 */
public final class LocalBackend implements Backend {

    /** Shown for the local mode. */
    public static final String DESCRIPTION = "This computer only";

    private final AppContext context;

    public LocalBackend(AppContext context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    @Override
    public boolean isRemote() {
        return false;
    }

    @Override
    public String describe() {
        return DESCRIPTION;
    }

    @Override
    public AuthClient auth() {
        return new AuthClient() {
            @Override
            public SignInResult signIn(String id, char[] password) {
                LoginResult result = context.getAuthService().authenticate(id, password);
                return result.getAccount().map(SignInResult::success)
                        .orElseGet(() -> SignInResult.refused(result.message(Instant.now())));
            }

            @Override
            public Account register(String id, AccountType type, String fname, String lname, String email,
                                    String emailConfirm, char[] password, char[] passwordConfirm) {
                return context.getAuthService().register(id, type, fname, lname, email, emailConfirm, password,
                        passwordConfirm);
            }

            @Override
            public Optional<Account> registeredAccount(String id) {
                return context.getAuthService().findAccount(id);
            }

            @Override
            public void signOut() {
                // Nothing to end: the local session is just the signed-in account in memory.
            }
        };
    }

    @Override
    public ProfileClient profile() {
        return new ProfileClient() {
            @Override
            public void updateProfile(Account self, String fname, String lname, String email, String phone,
                                      String address) {
                context.getAccountService().updateProfile(self, self, fname, lname, email, phone, address);
            }

            @Override
            public boolean canChangePassword() {
                return false;
            }

            @Override
            public void changePassword(char[] current, char[] replacement) {
                throw new UnsupportedOperationException("Passwords cannot be changed in this mode");
            }
        };
    }

    @Override
    public SourceReportClient sourceReports() {
        return new SourceReportClient() {
            @Override
            public List<WaterSourceReport> list(Account viewer) {
                return context.getReportService().listReports(viewer);
            }

            @Override
            public Optional<WaterSourceReport> find(Account viewer, int number) {
                return context.getReportService().findReport(viewer, number);
            }

            @Override
            public WaterSourceReport submit(Account reporter, double latitude, double longitude, WaterSourceType type,
                                            WaterSourceCondition condition) {
                return context.getReportService().submit(reporter, latitude, longitude, type, condition);
            }

            @Override
            public OptionalInt nextNumber(Account actor) {
                return OptionalInt.of(context.getReportService().nextReportNumber(actor));
            }
        };
    }

    @Override
    public PurityReportClient purityReports() {
        return new PurityReportClient() {
            @Override
            public List<WaterPurityReport> list(Account viewer) {
                return context.getPurityReportService().listReports(viewer);
            }

            @Override
            public Optional<WaterPurityReport> find(Account viewer, int number) {
                return context.getPurityReportService().findReport(viewer, number);
            }

            @Override
            public WaterPurityReport submit(Account reporter, GeoPoint location, WaterPurityCondition condition,
                                            double virusPpm, double contaminantPpm) {
                return context.getPurityReportService().submit(reporter, location, condition, virusPpm,
                        contaminantPpm);
            }

            @Override
            public OptionalInt nextNumber(Account actor) {
                return OptionalInt.of(context.getPurityReportService().nextReportNumber(actor));
            }

            @Override
            public PurityHistory history(Account viewer, GeoPoint center, double radiusKm, int year,
                                         PurityMetric metric) {
                return context.getPurityReportService().history(viewer, center, radiusKm, year, metric);
            }

            @Override
            public ZoneId zone() {
                return context.getPurityReportService().getZone();
            }
        };
    }

    /**
     * The local account list and log are small: each is one page, so "Load more" never shows.
     */
    @Override
    public AdminClient admin() {
        return new AdminClient() {
            @Override
            public AccountPage accounts(Account viewer, String after) {
                if (after != null) {
                    return new AccountPage(List.of(), null);
                }
                return new AccountPage(service().listAccounts(viewer), null);
            }

            @Override
            public AccountSummary setBanned(Account actor, String id, boolean banned) {
                service().setBanned(actor, id, banned);
                String key = Validation.idKey(id);
                return service().listAccounts(actor).stream()
                        .filter(a -> Validation.idKey(a.id()).equals(key)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(AccountService.MSG_NO_SUCH_ACCOUNT));
            }

            @Override
            public void delete(Account actor, String id) {
                service().deleteAccount(actor, id);
            }

            @Override
            public boolean canSignOutEverywhere() {
                return false;
            }

            @Override
            public int signOutEverywhere(Account actor, String id) {
                throw new UnsupportedOperationException("There are no sessions to end in this mode");
            }

            private AccountService service() {
                return context.getAccountService();
            }
        };
    }

    @Override
    public SecurityLogClient securityLog() {
        return (viewer, before) -> {
            if (before != null) {
                return new SecurityLogClient.LogPage(List.of(), null);
            }
            return new SecurityLogClient.LogPage(context.getSecurityLog().recentEvents(viewer).stream()
                    .map(LogEntry::of).toList(), null);
        };
    }

    @Override
    public void close() {
        // The database belongs to the AppContext, which Main closes.
    }
}
