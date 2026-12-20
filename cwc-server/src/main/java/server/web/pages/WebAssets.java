package server.web.pages;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The web client's files ({@code classpath:/static/}) under a versioned path,
 * {@code /assets/<version>/js/map.js}, that browsers may cache for a year
 * ({@code Cache-Control: public, max-age=31536000, immutable}).
 * <p>
 * The version is a hash of every file's path and content, computed once at start-up, so a
 * change to any file gives every file a new URL. That keeps the ES modules simple: their
 * relative imports ({@code import './api.js'}) resolve under the same versioned path, so a
 * module never loads another one from a different version, and nothing is rewritten. A URL
 * with any other version is 404 (pages are never cached, so a reload asks for the current
 * one); the unversioned {@code /assets/...} URLs still work, without caching.
 *
 * @param version 16 hexadecimal digits
 */
public record WebAssets(String version) {

    /** The URL path of the unversioned files. */
    public static final String PREFIX = "/assets/";
    /** What a version looks like. */
    public static final Pattern VERSION = Pattern.compile("[0-9a-f]{16}");
    private static final String ROOT = "classpath:/static/";

    public WebAssets {
        if (version == null || !VERSION.matcher(version).matches()) {
            throw new IllegalArgumentException("An asset version is 16 hexadecimal digits");
        }
    }

    /**
     * @return the versioned base path, e.g. {@code /assets/0123456789abcdef}; templates add
     *         the file's path ({@code /js/map.js})
     */
    public String base() {
        return PREFIX + version;
    }

    /**
     * Hashes the files under {@code classpath:/static/} (SHA-256 over their sorted paths and
     * contents; the first 16 hexadecimal digits).
     */
    public static WebAssets scan(ResourcePatternResolver resolver) {
        try {
            String root = resolver.getResource(ROOT).getURL().toString();
            Map<String, Resource> files = new TreeMap<>();
            for (Resource resource : resolver.getResources(ROOT + "**")) {
                if (!resource.isReadable() || resource.getFilename() == null || resource.getFilename().isEmpty()) {
                    continue;
                }
                String url = resource.getURL().toString();
                if (url.endsWith("/")) {
                    continue;
                }
                String path = url.startsWith(root) ? url.substring(root.length())
                        : url.substring(url.lastIndexOf("/static/") + "/static/".length());
                files.put(path, resource);
            }
            if (files.isEmpty()) {
                throw new IllegalStateException("No web client files under " + ROOT);
            }
            // Each file's path and the hash of its content, so no two different sets of files
            // feed the same bytes into the total.
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            for (Map.Entry<String, Resource> file : files.entrySet()) {
                MessageDigest content = MessageDigest.getInstance("SHA-256");
                try (InputStream in = file.getValue().getInputStream()) {
                    for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                        content.update(buffer, 0, n);
                    }
                }
                digest.update(file.getKey().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(content.digest());
            }
            return new WebAssets(HexFormat.of().formatHex(digest.digest()).substring(0, 16));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the web client's files", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
