package server.web;

import org.junit.jupiter.api.Test;
import server.config.CwcProperties;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TileProviderTest {

    private static TileProvider tiles(String url, String attribution, String key) {
        CwcProperties.Web web = new CwcProperties().getWeb();
        web.setTileUrl(url);
        web.setTileAttribution(attribution);
        web.setTileKey(key);
        return TileProvider.of(web);
    }

    private static String refusal(String url, String attribution, String key) {
        return assertThrows(IllegalStateException.class, () -> tiles(url, attribution, key)).getMessage();
    }

    @Test
    void withoutSettingsTheDevelopmentDefaultIsOpenStreetMap() {
        TileProvider osm = TileProvider.of(new CwcProperties().getWeb());
        assertEquals(TileProvider.OSM_URL, osm.url());
        assertEquals("https://tile.openstreetmap.org", osm.origin());
        assertEquals(19, osm.maxZoom());
        assertTrue(osm.developmentDefault());
        assertEquals(List.of(new TileProvider.AttributionPart("© ", null),
                new TileProvider.AttributionPart("OpenStreetMap", "https://www.openstreetmap.org/copyright"),
                new TileProvider.AttributionPart(" contributors", null)), osm.attribution());
    }

    @Test
    void aProviderWithAPublicKey() {
        TileProvider stadia = tiles("https://tiles.stadiamaps.com/tiles/alidade_smooth/{z}/{x}/{y}{r}.png?api_key={key}",
                "&copy; <a href=\"https://stadiamaps.com/\" target=\"_blank\">Stadia Maps</a> "
                        + "&copy; <a href=\"https://openstreetmap.org/copyright\" rel=\"noopener\">OpenStreetMap</a>",
                "k3y-value_1.2");
        assertEquals("https://tiles.stadiamaps.com/tiles/alidade_smooth/{z}/{x}/{y}{r}.png?api_key=k3y-value_1.2",
                stadia.url());
        assertEquals("https://tiles.stadiamaps.com", stadia.origin());
        assertFalse(stadia.developmentDefault());
        assertEquals(4, stadia.attribution().size());
        assertEquals("Stadia Maps", stadia.attribution().get(1).text());
        assertEquals("https://stadiamaps.com/", stadia.attribution().get(1).href());
    }

    @Test
    void theDocumentedMapTilerExampleIsAccepted() {
        // As in README ("Map tiles") and deploy/.env.example.
        TileProvider maptiler = tiles("https://api.maptiler.com/maps/streets-v2/256/{z}/{x}/{y}.png?key={key}",
                "<a href=\"https://www.maptiler.com/copyright/\">&copy; MapTiler</a> "
                        + "<a href=\"https://www.openstreetmap.org/copyright\">&copy; OpenStreetMap contributors</a>",
                "abc123");
        assertEquals("https://api.maptiler.com", maptiler.origin());
        assertEquals(List.of(new TileProvider.AttributionPart("© MapTiler", "https://www.maptiler.com/copyright/"),
                new TileProvider.AttributionPart(" ", null),
                new TileProvider.AttributionPart("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright")),
                maptiler.attribution());
    }

    @Test
    void selfHostedTilesKeepTheirPortAndPlainHttpOnlyOnLoopback() {
        assertEquals("https://tiles.example.org:8443",
                tiles("https://Tiles.Example.org:8443/osm/{z}/{x}/{y}.png", "Tiles by us", "").origin());
        assertEquals("http://127.0.0.1:8096", tiles("http://127.0.0.1:8096/{z}/{x}/{y}.png", "Test", "").origin());
        assertEquals("http://localhost:9000", tiles("http://localhost:9000/{z}/{x}/{y}.png", "Test", "").origin());
        assertTrue(refusal("http://tiles.example.org/{z}/{x}/{y}.png", "Test", "").contains("https"));
    }

    @Test
    void invalidUrlsAreRefusedWithTheVariableName() {
        assertTrue(refusal("https://{s}.tile.example.org/{z}/{x}/{y}.png", "A", "").contains("{s}"));
        assertTrue(refusal("https://{z}.example.org/{x}/{y}.png", "A", "").contains("literal host"));
        assertTrue(refusal("https://user:pw@tiles.example.org/{z}/{x}/{y}.png", "A", "").contains("user info"));
        assertTrue(refusal("https://tiles.example.org/{z}/{x}.png", "A", "").contains("{y}"));
        assertTrue(refusal("ftp://tiles.example.org/{z}/{x}/{y}.png", "A", "").contains("https"));
        assertTrue(refusal("https://tiles.example.org/{z}/{x}/{y}.png?key={key}", "A", "").contains("CWC_TILE_KEY"));
        assertTrue(refusal("https://tiles.example.org/{z}/{x}/{y}.png", "A", "abc").contains("{key}"));
        assertTrue(refusal("https://tiles.example.org/{z}/{x}/{y}.png?k={key}", "A", "a&b").contains("CWC_TILE_KEY"));
        assertTrue(refusal("https://tiles.example.org/{z}/{x}/{y}.png", "", "").contains("CWC_TILE_ATTRIBUTION"));
        assertTrue(refusal("https://tiles example.org/{z}/{x}/{y}.png", "A", "").contains("CWC_TILE_URL"));
        CwcProperties.Web web = new CwcProperties().getWeb();
        web.setTileMaxZoom(30);
        assertTrue(assertThrows(IllegalStateException.class, () -> TileProvider.of(web)).getMessage()
                .contains("CWC_TILE_MAX_ZOOM"));
    }

    @Test
    void theAttributionIsTextAndLinksOnly() {
        for (String html : List.of("<b>bold</b>", "<a href=\"javascript:alert(1)\">x</a>", "<a onclick=\"x()\" href=\"https://a.example\">x</a>",
                "<a href=\"https://a.example\"><img src=x></a>", "<script>alert(1)</script>", "a & b", "&bogus;",
                "<a href=\"https://a.example\"></a>", "&#0;")) {
            assertThrows(IllegalStateException.class, () -> TileProvider.parseAttribution(html), html);
        }
        assertEquals(List.of(new TileProvider.AttributionPart("Tiles <by> \"us\" & co ©", null)),
                TileProvider.parseAttribution("Tiles &lt;by&gt; &quot;us&quot; &amp; co &#169;"));
    }
}
