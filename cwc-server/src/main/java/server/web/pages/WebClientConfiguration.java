package server.web.pages;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import server.config.CwcProperties;
import server.web.TileProvider;

/**
 * The web client's settings: the map tiles (checked at start-up) and its page errors.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
public class WebClientConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(WebClientConfiguration.class);

    @Bean
    TileProvider tileProvider(CwcProperties properties) {
        TileProvider tiles = TileProvider.of(properties.getWeb());
        if (tiles.developmentDefault()) {
            LOGGER.warn("The web client's map uses the OpenStreetMap volunteer tiles (tile.openstreetmap.org), the "
                    + "development default. Their tile usage policy does not allow this for a public site: set "
                    + "CWC_TILE_URL and CWC_TILE_ATTRIBUTION (and CWC_TILE_KEY) to a tile provider; see the README, "
                    + "\"Web client\".");
        } else {
            LOGGER.info("Web client map tiles from {}", tiles.origin());
        }
        return tiles;
    }

    @Bean
    PageExceptionResolver pageExceptionResolver() {
        return new PageExceptionResolver();
    }
}
