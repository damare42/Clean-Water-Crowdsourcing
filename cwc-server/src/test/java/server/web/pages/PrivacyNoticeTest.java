package server.web.pages;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import server.config.CwcProperties;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The privacy notice's settings (README, "Privacy (server)"), as the server checks them at start-up. */
@ExtendWith(OutputCaptureExtension.class)
class PrivacyNoticeTest {

    private static CwcProperties.Privacy settings(String name, String contact, String url) {
        CwcProperties.Privacy privacy = new CwcProperties.Privacy();
        privacy.setOperatorName(name);
        privacy.setOperatorContact(contact);
        privacy.setUrl(url);
        return privacy;
    }

    @Test
    void theValuesArePlainTextAndOnlyAnHttpsUrlOrAnEmailAddressBecomesALink() {
        PrivacyNotice notice = PrivacyNotice.of(settings("  Example Water Trust ", "privacy@example.org", ""));
        assertEquals("Example Water Trust", notice.operatorName());
        assertEquals("mailto:privacy@example.org", notice.contactHref());
        assertTrue(notice.operatorNamed());
        assertNull(notice.redirect());

        assertEquals("https://example.org/contact?x=1", PrivacyNotice.contactLink("https://example.org/contact?x=1"));
        for (String notALink : List.of("Example Water Trust, 1 Main Street", "http://example.org/contact",
                "javascript:alert(1)", "mailto:privacy@example.org", "<a href=\"https://example.org\">us</a>",
                "privacy@example.org?subject=x", "https://user@example.org/", "https://localhost/",
                "privacy%0A@example.org", "a%0Abcc=x@example.org", "100%@example.org")) {
            assertNull(PrivacyNotice.contactLink(notALink), notALink);
        }
        PrivacyNotice markup = PrivacyNotice.of(settings("<script>alert(1)</script>", "<b>us</b>", ""));
        assertEquals("<script>alert(1)</script>", markup.operatorName(), "kept as text; the page escapes it");
        assertNull(markup.contactHref());
    }

    @Test
    void theOperatorIsNamedOnlyWithANameAndAContact() {
        assertFalse(PrivacyNotice.of(settings("", "", "")).operatorNamed());
        assertFalse(PrivacyNotice.of(settings("Example", "", "")).operatorNamed());
        assertFalse(PrivacyNotice.of(settings("", "privacy@example.org", "")).operatorNamed());
    }

    @Test
    void thePrivacyUrlMustBeAnAbsoluteHttpsUrl() {
        assertEquals("https://example.org/privacy",
                PrivacyNotice.of(settings("", "", "https://example.org/privacy")).redirect());
        assertEquals("https://example.org/legal/privacy?lang=en#data",
                PrivacyNotice.of(settings("", "", " https://example.org/legal/privacy?lang=en#data ")).redirect());
        for (String bad : List.of("http://example.org/privacy", "/privacy", "example.org/privacy", "ftp://example.org/",
                "https://user:secret@example.org/privacy", "https:///privacy", "https://example.org/a b",
                "javascript:alert(1)", "https://exämple.org/", "https://localhost/privacy")) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> PrivacyNotice.of(settings("", "", bad)), bad);
            assertTrue(e.getMessage().startsWith("CWC_PRIVACY_URL must be an absolute https:// URL"), e.getMessage());
        }
    }

    @Test
    void textSettingsAreOneLineAndLimited() {
        CwcProperties.Privacy privacy = settings("Example", "privacy@example.org", "");
        privacy.setBackupRetention("Backups are kept for 14 days.\nCopies for 90.");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> PrivacyNotice.of(privacy));
        assertEquals("CWC_PRIVACY_BACKUP_RETENTION must be plain text on one line (no control characters)", e.getMessage());
        privacy.setBackupRetention("x".repeat(PrivacyNotice.MAX_SENTENCE + 1));
        e = assertThrows(IllegalStateException.class, () -> PrivacyNotice.of(privacy));
        assertEquals("CWC_PRIVACY_BACKUP_RETENTION may have at most 1000 characters", e.getMessage());
        privacy.setBackupRetention("");
        privacy.setOperatorName("x".repeat(PrivacyNotice.MAX_SHORT + 1));
        e = assertThrows(IllegalStateException.class, () -> PrivacyNotice.of(privacy));
        assertEquals("CWC_OPERATOR_NAME may have at most 200 characters", e.getMessage());
        privacy.setOperatorName("Example");
        privacy.setAccessLog("tab\there");
        e = assertThrows(IllegalStateException.class, () -> PrivacyNotice.of(privacy));
        assertTrue(e.getMessage().startsWith("CWC_PRIVACY_ACCESS_LOG must be plain text"), e.getMessage());
        privacy.setAccessLog("");
        privacy.setServerLog("Kept for 14 days.\u2028Or longer.");
        e = assertThrows(IllegalStateException.class, () -> PrivacyNotice.of(privacy));
        assertEquals("CWC_PRIVACY_SERVER_LOG must be plain text on one line (no control characters)", e.getMessage());
        privacy.setServerLog("y".repeat(PrivacyNotice.MAX_SENTENCE + 1));
        e = assertThrows(IllegalStateException.class, () -> PrivacyNotice.of(privacy));
        assertEquals("CWC_PRIVACY_SERVER_LOG may have at most 1000 characters", e.getMessage());
        privacy.setServerLog("  The server's log is kept for 14 days.  ");
        assertEquals("The server's log is kept for 14 days.", PrivacyNotice.of(privacy).serverLog());
    }

    @Test
    void durationsInWords() {
        assertEquals("30 minutes", PrivacyNotice.words(Duration.ofMinutes(30)));
        assertEquals("12 hours", PrivacyNotice.words(Duration.ofHours(12)));
        assertEquals("1 hour", PrivacyNotice.words(Duration.ofMinutes(60)));
        assertEquals("14 days", PrivacyNotice.words(Duration.ofDays(14)));
        assertEquals("1 day", PrivacyNotice.words(Duration.ofHours(24)));
        assertEquals("90 minutes", PrivacyNotice.words(Duration.ofMinutes(90)));
        assertEquals("45 seconds", PrivacyNotice.words(Duration.ofSeconds(45)));
    }

    @Test
    void theServerWarnsWhileTheOperatorIsNotNamedAndRefusesABadUrl(CapturedOutput output) {
        WebClientConfiguration configuration = new WebClientConfiguration(new PathMatchingResourcePatternResolver());
        CwcProperties properties = new CwcProperties();
        configuration.privacyNotice(properties);
        assertTrue(output.getOut().contains("The privacy notice (/privacy) does not name who runs this site: set "
                + "CWC_OPERATOR_NAME and CWC_OPERATOR_CONTACT"), output::getOut);

        int before = output.getOut().length();
        properties.getPrivacy().setOperatorName("Example Water Trust");
        properties.getPrivacy().setOperatorContact("privacy@example.org");
        configuration.privacyNotice(properties);
        assertFalse(output.getOut().substring(before).contains("does not name who runs this site"), output::getOut);

        properties.getPrivacy().setUrl("http://example.org/privacy");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> configuration.privacyNotice(properties));
        assertTrue(e.getMessage().startsWith("CWC_PRIVACY_URL must be an absolute https:// URL"), e.getMessage());
    }
}
