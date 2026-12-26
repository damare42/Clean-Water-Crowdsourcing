package server.web.pages;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The privacy notice says that the pages keep nothing in the browser besides the two cookies
 * the server sets. This keeps it true: no script the web client serves, including the copy of
 * Leaflet that the build puts into static/leaflet, uses a browser storage API.
 */
class BrowserStorageTest {

    private static final Pattern STORAGE = Pattern.compile(
            "localStorage|sessionStorage|indexedDB|document\\s*\\.\\s*cookie|\\bcaches\\s*\\.|serviceWorker");

    @Test
    void noServedScriptUsesBrowserStorage() throws IOException {
        Resource[] scripts = new PathMatchingResourcePatternResolver().getResources("classpath*:static/**/*.js");
        List<String> names = new ArrayList<>();
        List<String> found = new ArrayList<>();
        for (Resource script : scripts) {
            String path = script.getURL().getPath();
            names.add(path.substring(path.indexOf("/static/") + 1));
            Matcher m = STORAGE.matcher(script.getContentAsString(StandardCharsets.UTF_8));
            while (m.find()) {
                found.add(path.substring(path.indexOf("/static/") + 1) + ": " + m.group());
            }
        }
        assertTrue(names.contains("static/leaflet/leaflet.js"), "Leaflet is scanned too: " + names);
        assertTrue(names.contains("static/js/map.js"), names::toString);
        assertEquals(List.of(), found, "a browser storage API: update the privacy notice (templates/privacy.html)");
    }

    @Test
    void thePatternFindsTheApis() {
        for (String use : List.of("window.localStorage.setItem('a', 1)", "sessionStorage.x", "indexedDB.open('db')",
                "document.cookie = 'a=b'", "document . cookie", "caches.open('v1')", "navigator.serviceWorker.register('/sw.js')")) {
            assertTrue(STORAGE.matcher(use).find(), use);
        }
    }
}
