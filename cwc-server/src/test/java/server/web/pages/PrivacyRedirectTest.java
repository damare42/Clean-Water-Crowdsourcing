package server.web.pages;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import server.support.ApiClient;
import server.support.ApiClient.Response;
import server.support.HermeticServerTest;
import server.support.TestAddresses;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** With CWC_PRIVACY_URL, /privacy redirects to the operator's own notice; the page says nothing itself. */
@HermeticServerTest
@TestPropertySource(properties = "cwc.privacy.url=https://example.org/our-privacy-notice")
class PrivacyRedirectTest {

    @LocalServerPort
    int port;

    @Test
    void privacyRedirectsToTheOperatorsNotice() {
        Response r = ApiClient.browser(port, TestAddresses.next()).get("/privacy", "Accept", "text/html");
        assertEquals(302, r.status(), r::toString);
        assertEquals("https://example.org/our-privacy-notice", r.header("Location").orElseThrow());
        assertTrue(r.header("Content-Security-Policy").isPresent());
    }
}
