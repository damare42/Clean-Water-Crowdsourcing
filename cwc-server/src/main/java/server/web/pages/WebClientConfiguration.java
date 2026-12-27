package server.web.pages;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import server.config.CwcProperties;
import server.web.TileProvider;

import java.time.Duration;

/**
 * The web client's settings: the map tiles and the privacy notice (checked at start-up), its
 * page errors and its files under a versioned path with long-lived caching ({@link WebAssets}).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
public class WebClientConfiguration implements WebMvcConfigurer {

    private static final Logger LOGGER = LoggerFactory.getLogger(WebClientConfiguration.class);

    private final WebAssets assets;

    public WebClientConfiguration(ResourcePatternResolver resolver) {
        this.assets = WebAssets.scan(resolver);
        LOGGER.info("Web client files at {}", assets.base());
    }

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

    /**
     * The privacy notice's settings, checked at start-up. Without the operator's name and
     * contact the page says that the operator has not named themselves, and the server warns.
     */
    @Bean
    PrivacyNotice privacyNotice(CwcProperties properties) {
        PrivacyNotice notice = PrivacyNotice.of(properties.getPrivacy());
        if (!notice.operatorNamed()) {
            LOGGER.warn("The privacy notice (/privacy) does not name who runs this site: set CWC_OPERATOR_NAME and "
                    + "CWC_OPERATOR_CONTACT (see the README, \"Privacy (server)\"). Until then it says that the "
                    + "operator has not named themselves.");
        }
        if (notice.redirect() != null) {
            LOGGER.info("/privacy redirects to the operator's notice at {}", notice.redirect());
        }
        return notice;
    }

    /** The pages get its base path as {@code ${assets}} (PageModel). */
    @Bean
    WebAssets webAssets() {
        return assets;
    }

    /**
     * {@code /assets/<version>/**}: the same files as {@code /assets/**}, cached for a year;
     * more specific than {@code spring.mvc.static-path-pattern}, so it wins. Any other
     * version falls through to {@code /assets/**}, which has no such folder: 404.
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler(assets.base() + "/**")
                .addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
    }

    @Bean
    PageExceptionResolver pageExceptionResolver() {
        return new PageExceptionResolver(assets);
    }
}
