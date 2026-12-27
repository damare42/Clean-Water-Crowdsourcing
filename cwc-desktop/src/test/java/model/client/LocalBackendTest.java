package model.client;

import fxapp.AppContext;
import model.Account;
import model.AccountType;
import model.GeoPoint;
import model.PurityMetric;
import model.WaterPurityCondition;
import model.WaterSourceCondition;
import model.WaterSourceType;
import model.service.AccountService;
import model.security.PasswordHasher;
import model.service.LoginResult;
import model.service.PermissionDeniedException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "This computer only" behaves exactly like the core services it wraps.
 */
class LocalBackendTest {

    private final AppContext context = AppContext.inMemory(new PasswordHasher(PasswordHasher.MIN_ITERATIONS),
            Clock.systemUTC(), ZoneOffset.UTC);
    private final LocalBackend backend = new LocalBackend(context);

    @Test
    void signInRegistrationAndReportsGoToTheLocalServices() {
        assertFalse(backend.isRemote());
        assertEquals("This computer only", backend.describe());
        assertTrue(backend.privacyPage().isEmpty(), "no privacy link in local mode");
        Account kim = backend.auth().register("kim", AccountType.Manager, "Kim", "Lee", "k@example.com",
                "k@example.com", "abc123".toCharArray(), "abc123".toCharArray());
        assertEquals(kim.getId(), backend.auth().registeredAccount("KIM").orElseThrow().getId());
        assertEquals(LoginResult.MSG_INVALID, backend.auth().signIn("kim", "wrong1".toCharArray()).message());
        Account signedIn = backend.auth().signIn("kim", "abc123".toCharArray()).getAccount().orElseThrow();

        assertEquals(1, backend.sourceReports().nextNumber(signedIn).getAsInt());
        backend.sourceReports().submit(signedIn, 1, 2, WaterSourceType.Well, WaterSourceCondition.Clear);
        assertEquals(1, backend.sourceReports().list(signedIn).size());
        assertTrue(backend.sourceReports().find(signedIn, 1).isPresent());
        assertEquals(context.getReportService().listReports(signedIn), backend.sourceReports().list(signedIn));

        backend.purityReports().submit(signedIn, new GeoPoint(1, 2), WaterPurityCondition.Safe, 3, 4);
        assertEquals(1, backend.purityReports().history(signedIn, new GeoPoint(1, 2), 10,
                java.time.Year.now(ZoneOffset.UTC).getValue(), PurityMetric.Virus).months().size());
        assertEquals(ZoneId.of("Z"), backend.purityReports().zone());

        backend.profile().updateProfile(signedIn, "Kimberly", "Lee", "k@example.com", "555", "");
        assertEquals("Kimberly", context.getAuthService().findAccount("kim").orElseThrow().getFname());
        assertFalse(backend.profile().canChangePassword(), "passwords cannot be changed in local mode (as before)");
        assertThrows(UnsupportedOperationException.class,
                () -> backend.profile().changePassword("abc123".toCharArray(), "def456".toCharArray()));
        backend.auth().signOut();
        backend.close();
    }

    @Test
    void permissionsAreTheCoresOwn() {
        Account user = backend.auth().register("ulla", AccountType.User, "Ulla", "Berg", "u@example.com",
                "u@example.com", "abc123".toCharArray(), "abc123".toCharArray());
        assertThrows(PermissionDeniedException.class, () -> backend.purityReports().list(user));
        assertThrows(PermissionDeniedException.class, () -> backend.purityReports().submit(user,
                new GeoPoint(1, 2), WaterPurityCondition.Safe, 3, 4));
    }

    @Test
    void administrationIsOnePageOfTheCoresAccountsAndLog() {
        Account root = context.getAuthService().createFirstAdministrator("root", "Root", "Admin", "r@example.com",
                "r@example.com", "abc123".toCharArray(), "abc123".toCharArray());
        Account ulla = backend.auth().register("ulla", AccountType.User, "Ulla", "Berg", "u@example.com",
                "u@example.com", "abc123".toCharArray(), "abc123".toCharArray());

        AdminClient.AccountPage page = backend.admin().accounts(root, null);
        assertEquals(context.getAccountService().listAccounts(root), page.items());
        assertNull(page.nextAfter(), "one page: Load more never shows");
        assertTrue(backend.admin().accounts(root, "ulla").items().isEmpty());

        assertTrue(backend.admin().setBanned(root, "ULLA", true).banned());
        assertFalse(backend.admin().setBanned(root, "ulla", false).banned());
        assertEquals(AccountService.MSG_CANNOT_BAN_SELF,
                assertThrows(IllegalArgumentException.class, () -> backend.admin().setBanned(root, "root", true))
                        .getMessage());
        assertEquals(AccountService.MSG_CANNOT_UNBAN_SELF,
                assertThrows(IllegalArgumentException.class, () -> backend.admin().setBanned(root, "root", false))
                        .getMessage());
        assertThrows(PermissionDeniedException.class, () -> backend.admin().accounts(ulla, null));
        assertFalse(backend.admin().canSignOutEverywhere(), "no sessions to end on this computer");
        assertThrows(UnsupportedOperationException.class, () -> backend.admin().signOutEverywhere(root, "ulla"));
        backend.admin().delete(root, "ulla");
        assertEquals(1, backend.admin().accounts(root, null).items().size());

        SecurityLogClient.LogPage log = backend.securityLog().newestFirst(root, null);
        assertNull(log.nextBefore());
        assertEquals("ACCOUNT_DELETED", log.items().get(0).type());
        assertEquals("Account deleted", log.items().get(0).label());
        assertEquals(context.getSecurityLog().recentEvents(root).stream().map(LogEntry::of).toList(), log.items());
        assertTrue(backend.securityLog().newestFirst(root, 5L).items().isEmpty());
        assertThrows(PermissionDeniedException.class, () -> backend.securityLog().newestFirst(ulla, null));
    }

    @Test
    void serverEventTypesGetReadableLabels() {
        java.time.Instant now = java.time.Instant.now();
        assertEquals("Signed out everywhere", new LogEntry(1, now, "SESSION_REVOKED", "root", "bob", "", "").label());
        assertEquals("Password changed", new LogEntry(1, now, "PASSWORD_CHANGED", null, null, null, null).label());
        assertEquals("Something new", new LogEntry(1, now, "SOMETHING_NEW", "", "", "", "").label());
        assertTrue(new LogEntry(1, now, "RATE_LIMITED", "", "", "", "").coreType().isEmpty());
        assertEquals(model.security.SecurityEventType.LOGIN_SUCCESS,
                new LogEntry(1, now, "LOGIN_SUCCESS", "", "", "", "").coreType().orElseThrow());
    }
}
