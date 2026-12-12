package model.client;

import fxapp.AppContext;
import model.Account;
import model.AccountType;
import model.GeoPoint;
import model.PurityMetric;
import model.WaterPurityCondition;
import model.WaterSourceCondition;
import model.WaterSourceType;
import model.security.PasswordHasher;
import model.service.LoginResult;
import model.service.PermissionDeniedException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
