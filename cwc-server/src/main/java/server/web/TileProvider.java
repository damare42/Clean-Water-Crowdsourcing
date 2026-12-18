package server.web;

import server.config.CwcProperties;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The map tiles of the web client, checked once at start-up (README, "Web client"):
 * <ul>
 *     <li>the URL template (Leaflet's {z}/{x}/{y}, optionally {r} and {key}), with the public
 *         browser key put in place of {key};</li>
 *     <li>its origin, which the Content-Security-Policy allows for images and connections, and
 *         nothing else: https only (plain http only for a loopback host, for local tests), a
 *         literal host, no user info;</li>
 *     <li>the attribution, parsed from the HTML the providers publish into text and links,
 *         so the page builds it with DOM APIs and never sets HTML;</li>
 *     <li>the highest zoom level.</li>
 * </ul>
 * Without a URL, the development default is the OpenStreetMap volunteer tiles, whose usage
 * policy does not allow a public site to use them.
 *
 * @param url              the URL template for Leaflet, the key already in place
 * @param origin           scheme, host and (if given) port of the URL, for the CSP
 * @param attribution      the attribution as text and links
 * @param maxZoom          the highest zoom level
 * @param developmentDefault whether these are the OpenStreetMap volunteer tiles
 */
public record TileProvider(String url, String origin, List<AttributionPart> attribution, int maxZoom,
                           boolean developmentDefault) {

    /** The development default: the OpenStreetMap volunteer tiles. */
    public static final String OSM_URL = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";
    /** The attribution the OpenStreetMap tiles require. */
    public static final String OSM_ATTRIBUTION =
            "&copy; <a href=\"https://www.openstreetmap.org/copyright\">OpenStreetMap</a> contributors";
    private static final String OSM_HOST = "tile.openstreetmap.org";

    private static final Set<String> PLACEHOLDERS = Set.of("{z}", "{x}", "{y}", "{r}", "{key}");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[^{}]*}");
    private static final Pattern HOST = Pattern.compile("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._~-]{1,200}");
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final Pattern LINK = Pattern.compile("<a\\s+([^<>]*)>([^<>]*)</a>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile("([a-zA-Z-]+)\\s*=\\s*\"([^\"]*)\"");
    private static final Set<String> IGNORED_ATTRIBUTES = Set.of("target", "rel", "title");
    private static final Pattern ENTITY = Pattern.compile("&(#[0-9]{1,6}|#x[0-9a-fA-F]{1,6}|[a-zA-Z]+);");

    /**
     * A piece of the attribution: text, linked if {@code href} is not null.
     *
     * @param text the text, never HTML
     * @param href an http(s) URL, or null
     */
    public record AttributionPart(String text, String href) {
    }

    public TileProvider {
        attribution = List.copyOf(attribution);
    }

    /**
     * @param web the settings
     * @return the checked tile provider
     * @throws IllegalStateException if a setting is not valid; the message names the variable
     */
    public static TileProvider of(CwcProperties.Web web) {
        boolean byDefault = web.getTileUrl().isEmpty();
        String template = byDefault ? OSM_URL : web.getTileUrl();
        String attribution = web.getTileAttribution();
        if (attribution.isEmpty()) {
            if (!byDefault) {
                throw new IllegalStateException("CWC_TILE_ATTRIBUTION is required with CWC_TILE_URL: "
                        + "the attribution your tile provider asks for, e.g. "
                        + "'&copy; <a href=\"https://www.openstreetmap.org/copyright\">OpenStreetMap</a> contributors'");
            }
            attribution = OSM_ATTRIBUTION;
        }
        int maxZoom = web.getTileMaxZoom();
        if (maxZoom < 1 || maxZoom > 24) {
            throw new IllegalStateException("CWC_TILE_MAX_ZOOM must be from 1 to 24");
        }
        String url = withKey(template, web.getTileKey());
        String origin = origin(url);
        boolean osm = origin.equals("https://" + OSM_HOST);
        return new TileProvider(url, origin, parseAttribution(attribution), maxZoom, osm);
    }

    private static String withKey(String template, String key) {
        Matcher placeholders = PLACEHOLDER.matcher(template);
        while (placeholders.find()) {
            if (!PLACEHOLDERS.contains(placeholders.group())) {
                throw new IllegalStateException("CWC_TILE_URL has the placeholder " + placeholders.group()
                        + "; only {z}, {x}, {y}, {r} and {key} are supported (no {s}: give one host)");
            }
        }
        for (String needed : List.of("{z}", "{x}", "{y}")) {
            if (!template.contains(needed)) {
                throw new IllegalStateException("CWC_TILE_URL must contain {z}, {x} and {y}");
            }
        }
        boolean wantsKey = template.contains("{key}");
        if (key.isEmpty()) {
            if (wantsKey) {
                throw new IllegalStateException("CWC_TILE_URL contains {key}, but CWC_TILE_KEY is not set");
            }
            return template;
        }
        if (!wantsKey) {
            throw new IllegalStateException("CWC_TILE_KEY is set, but CWC_TILE_URL has no {key} to put it in");
        }
        if (!KEY.matcher(key).matches()) {
            throw new IllegalStateException("CWC_TILE_KEY may only contain letters, digits and . _ ~ -");
        }
        return template.replace("{key}", key);
    }

    /**
     * @return scheme://host[:port] of the URL template
     */
    private static String origin(String template) {
        URI uri;
        try {
            uri = new URI(PLACEHOLDER.matcher(template).replaceAll("0"));
        } catch (URISyntaxException e) {
            throw new IllegalStateException("CWC_TILE_URL is not a URL: " + e.getMessage());
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String authority = uri.getRawAuthority();
        int hostStart = template.indexOf("://");
        int pathStart = hostStart < 0 ? -1 : template.indexOf('/', hostStart + 3);
        String literal = hostStart < 0 ? "" : template.substring(0, pathStart < 0 ? template.length() : pathStart);
        if (authority == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || literal.contains("{")) {
            throw new IllegalStateException("CWC_TILE_URL needs a literal host, without user info or a fragment, "
                    + "e.g. https://tiles.example.org/{z}/{x}/{y}.png");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean loopback = LOOPBACK.contains(host);
        if (!scheme.equals("https") && !(scheme.equals("http") && loopback)) {
            throw new IllegalStateException("CWC_TILE_URL must be an https URL (plain http only for localhost)");
        }
        if (!loopback && !HOST.matcher(host).matches()) {
            throw new IllegalStateException("CWC_TILE_URL has an invalid host name: " + host);
        }
        return scheme + "://" + host + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    /**
     * Parses the HTML that tile providers publish as their attribution: text, the usual
     * entities and {@code <a href="...">} links (target, rel and title attributes are
     * ignored). Anything else is refused.
     */
    static List<AttributionPart> parseAttribution(String html) {
        List<AttributionPart> parts = new ArrayList<>();
        Matcher link = LINK.matcher(html);
        int at = 0;
        while (link.find()) {
            text(html.substring(at, link.start()), parts);
            String href = null;
            Matcher attribute = ATTRIBUTE.matcher(link.group(1));
            int end = 0;
            while (attribute.find()) {
                if (!link.group(1).substring(end, attribute.start()).isBlank()) {
                    throw attributionError();
                }
                end = attribute.end();
                String name = attribute.group(1).toLowerCase(Locale.ROOT);
                if (name.equals("href")) {
                    href = decode(attribute.group(2));
                } else if (!IGNORED_ATTRIBUTES.contains(name)) {
                    throw attributionError();
                }
            }
            if (!link.group(1).substring(end).isBlank() || href == null || !href.matches("https?://[^\\s\"'<>]+")) {
                throw attributionError();
            }
            String text = decode(link.group(2));
            if (text.isBlank()) {
                throw attributionError();
            }
            parts.add(new AttributionPart(text, href));
            at = link.end();
        }
        text(html.substring(at), parts);
        if (parts.isEmpty()) {
            throw attributionError();
        }
        return parts;
    }

    private static void text(String html, List<AttributionPart> parts) {
        if (html.contains("<") || html.contains(">")) {
            throw attributionError();
        }
        String text = decode(html);
        if (!text.isEmpty()) {
            parts.add(new AttributionPart(text, null));
        }
    }

    private static String decode(String html) {
        Matcher entity = ENTITY.matcher(html);
        StringBuilder out = new StringBuilder();
        while (entity.find()) {
            String name = entity.group(1);
            String value = switch (name) {
                case "copy" -> "\u00a9";
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "nbsp" -> "\u00a0";
                default -> {
                    if (!name.startsWith("#")) {
                        throw attributionError();
                    }
                    int code = name.startsWith("#x") ? Integer.parseInt(name.substring(2), 16)
                            : Integer.parseInt(name.substring(1));
                    if (!Character.isValidCodePoint(code) || Character.isISOControl(code)) {
                        throw attributionError();
                    }
                    yield Character.toString(code);
                }
            };
            entity.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        entity.appendTail(out);
        if (out.indexOf("&") >= 0 && html.replaceAll(ENTITY.pattern(), "").contains("&")) {
            throw attributionError();
        }
        return out.toString();
    }

    private static IllegalStateException attributionError() {
        return new IllegalStateException("CWC_TILE_ATTRIBUTION may only contain text, entities such as &copy; "
                + "and <a href=\"https://...\">links</a>");
    }
}
