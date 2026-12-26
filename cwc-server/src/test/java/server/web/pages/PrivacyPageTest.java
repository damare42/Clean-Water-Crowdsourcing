package server.web.pages;

import model.AccountType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import server.support.ApiClient;
import server.support.ApiClient.Response;
import server.support.HermeticServerTest;
import server.support.TestAddresses;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static server.support.ApiClient.json;

/**
 * The privacy notice over real HTTP, with the operator's settings (one of them markup, which
 * must come out as text) and non-default retention and session settings: the page shows the
 * server's real values.
 */
@HermeticServerTest
@TestPropertySource(properties = {
        "cwc.privacy.operator-name=Example <script>alert(1)</script> Trust",
        "cwc.privacy.operator-contact=privacy@example.org",
        "cwc.privacy.backup-retention=Backups are kept for 14 days & copies for 90 days.",
        "cwc.privacy.access-log=Caddy keeps 5 files of 10 MB.",
        "cwc.privacy.server-log=Kept <i>14</i> days & then deleted.",
        "cwc.security-log.retention-days=400",
        "cwc.sessions.web-idle=45m",
        "cwc.web.tile-url=https://tiles.example.org/{z}/{x}/{y}.png",
        "cwc.web.tile-attribution=Example tiles"})
class PrivacyPageTest {

    private static final String HTML = "text/html";

    @LocalServerPort
    int port;
    @Autowired
    PrivacyNotice notice;

    private Response page(String path) {
        return ApiClient.browser(port, TestAddresses.next()).get(path, "Accept", HTML);
    }

    @Test
    void thePageRendersSignedOutWithTheConfiguredValuesAsText() {
        Response r = page("/privacy");
        assertEquals(200, r.status(), r::toString);
        String html = r.body();
        assertTrue(html.contains("<h1>Privacy</h1>"), html);
        assertTrue(html.contains("Example &lt;script&gt;alert(1)&lt;/script&gt; Trust"), html);
        assertFalse(html.contains("<script>alert(1)</script>"), html);
        assertTrue(html.contains("<a id=\"operator-contact\" href=\"mailto:privacy@example.org\">privacy@example.org</a>"),
                html);
        assertTrue(html.contains("Backups are kept for 14 days &amp; copies for 90 days."), html);
        assertTrue(html.contains("<p id=\"access-log\">Caddy keeps 5 files of 10 MB.</p>"), html);
        assertTrue(html.contains("<span id=\"server-log\">Kept &lt;i&gt;14&lt;/i&gt; days &amp; then deleted.</span>"),
                html);
        assertFalse(html.contains("<i>14</i>"), html);
        assertFalse(html.contains("has not stated how long this log is kept"), html);
        String text = html.replaceAll("\\s+", " ");
        assertTrue(text.contains("records sign-ins, registrations and failed sign-ins with the username"), text);
        assertTrue(text.contains("<span id=\"security-log-days\">400</span> days (then deleted in the nightly clean-up)"),
                text);
        assertTrue(text.contains("<span id=\"login-failures\">1 day</span> (then deleted in the nightly clean-up)"), text);
        assertTrue(text.contains("which can therefore learn your approximate position"), text);
        assertTrue(html.contains("<span id=\"security-log-days\">400</span> days"), html);
        assertTrue(html.contains("<span id=\"web-idle\">45 minutes</span>"), html);
        assertTrue(html.contains("<span id=\"web-absolute\">12 hours</span>"), html);
        assertTrue(html.contains("<span id=\"login-failures\">1 day</span>"), html);
        assertTrue(html.contains("<strong id=\"tile-host\">tiles.example.org</strong>"), html);
        assertTrue(html.contains("<code>__Host-cwc_session</code>") && html.contains("<code>__Host-cwc_csrf</code>"), html);
        assertFalse(html.contains("has not named themselves"), html);

        String csp = r.header("Content-Security-Policy").orElseThrow();
        assertTrue(csp.startsWith("default-src 'none'; script-src 'self'; style-src 'self';"), csp);
        assertTrue(csp.contains("img-src 'self' data: https://tiles.example.org;"), csp);
        assertTrue(r.header("Cache-Control").orElseThrow().contains("no-store"));
        assertTrue(Pattern.compile("<script type=\"module\" src=\"/assets/[0-9a-f]{16}/js/layout\\.js\"></script>")
                .matcher(html).find(), html);
        assertTrue(html.contains("<a href=\"/privacy\">Privacy</a>"), "the footer links to the page");
    }

    @Test
    void theSignInAndRegistrationPagesLinkToIt() {
        for (String path : new String[]{"/signin", "/register"}) {
            String html = page(path).body();
            assertTrue(html.contains("<p class=\"auth-privacy\"><a href=\"/privacy\">Privacy</a>: what this site keeps about you</p>"),
                    path + ": " + html);
        }
    }

    @Test
    void signedInTheHeaderShowsTheAccount() {
        ApiClient web = ApiClient.browser(port, TestAddresses.next());
        web.fetchCsrf();
        assertEquals(201, web.post("/api/v1/auth/register", json("username", "reader", "accountType",
                AccountType.User.name(), "firstName", "Rea", "lastName", "Der", "email", "reader@example.org",
                "password", "Secret123")).status());
        web.fetchCsrf();
        Response r = web.get("/privacy", "Accept", HTML);
        assertEquals(200, r.status());
        assertTrue(r.body().contains("id=\"sign-out\""), r::toString);
        assertTrue(notice.operatorNamed());
    }
}
