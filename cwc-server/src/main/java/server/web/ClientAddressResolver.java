package server.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Works out the client's IP address. It is the connection's address, unless that is a
 * configured trusted proxy: then {@code X-Forwarded-For} is read from the right, skipping
 * trusted proxies, and the first address that is not one is the client. Entries a client
 * could have forged (left of the first untrusted address) are never used. Only IP literals
 * are accepted, so nothing here causes a DNS lookup.
 */
public final class ClientAddressResolver {

    private static final Pattern IPV4 = Pattern.compile(
            "(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");
    /**
     * IPv6 candidates: hex digits, colons and dots, starting with a hex digit or a colon.
     * {@link InetAddress#getByName} only parses such strings as literals; anything else (e.g.
     * ".:1") it would look up as a host name.
     */
    private static final Pattern IPV6_CHARS = Pattern.compile("[0-9A-Fa-f:][0-9A-Fa-f:.]{1,44}");

    private final List<IpAddressMatcher> trustedProxies;

    /**
     * @param trustedProxies IP literals or CIDR ranges, e.g. {@code 10.0.0.0/8}
     * @throws IllegalArgumentException if an entry is not an IP literal or range
     */
    public ClientAddressResolver(List<String> trustedProxies) {
        List<IpAddressMatcher> matchers = new ArrayList<>();
        for (String entry : trustedProxies) {
            String e = entry == null ? "" : entry.strip();
            if (e.isEmpty()) {
                continue;
            }
            String address = e.contains("/") ? e.substring(0, e.indexOf('/')) : e;
            if (normalize(address) == null) {
                throw new IllegalArgumentException("Not an IP address or range: " + e);
            }
            matchers.add(new IpAddressMatcher(e));
        }
        this.trustedProxies = Collections.unmodifiableList(matchers);
    }

    /**
     * @param request the request
     * @return the client address as a normalized IP literal, or null if unknown
     */
    public String resolve(HttpServletRequest request) {
        String remote = normalize(request.getRemoteAddr());
        if (remote == null || !isTrusted(remote)) {
            return remote;
        }
        List<String> hops = new ArrayList<>();
        for (String header : Collections.list(request.getHeaders("X-Forwarded-For"))) {
            for (String hop : header.split(",")) {
                hops.add(hop.strip());
            }
        }
        for (int i = hops.size() - 1; i >= 0; i--) {
            String hop = normalize(hops.get(i));
            if (hop == null) {
                return remote;
            }
            if (!isTrusted(hop)) {
                return hop;
            }
        }
        return remote;
    }

    private boolean isTrusted(String address) {
        for (IpAddressMatcher matcher : trustedProxies) {
            if (matcher.matches(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param text an address as received, or null
     * @return the address as a normalized IP literal, or null if it is not an IP literal
     */
    static String normalize(String text) {
        if (text == null) {
            return null;
        }
        String s = text.strip();
        if (s.startsWith("[") && s.endsWith("]")) {
            s = s.substring(1, s.length() - 1);
        }
        boolean v4 = IPV4.matcher(s).matches();
        boolean v6 = !v4 && s.indexOf(':') >= 0 && IPV6_CHARS.matcher(s).matches();
        if (!v4 && !v6) {
            return null;
        }
        try {
            // A literal (checked above): parsed without any name lookup. An invalid IPv6
            // literal fails here without one too ("invalid IPv6 address").
            return InetAddress.getByName(s).getHostAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
