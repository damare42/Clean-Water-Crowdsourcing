package server.web.pages;

import server.config.CwcProperties;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The operator's part of the privacy notice ({@code /privacy}), checked once at start-up
 * (README, "Privacy (server)"). Every value is plain text, shown escaped; the contact becomes a
 * link only when it is exactly an https URL or an e-mail address, and the link is built here,
 * never taken from HTML.
 *
 * @param operatorName    who runs the site, or ""
 * @param operatorContact how to reach them, or ""
 * @param contactHref     the contact as a link ({@code https://...} or {@code mailto:...}), or null
 * @param backupRetention how long backups and their copies are kept, or ""
 * @param accessLog       what the web server in front of the site logs and for how long, or ""
 * @param serverLog       how long the server's and the database's own logs are kept, or ""
 * @param redirect        the operator's own notice, which {@code /privacy} redirects to, or null
 */
public record PrivacyNotice(String operatorName, String operatorContact, String contactHref, String backupRetention,
                            String accessLog, String serverLog, String redirect) {

    /** The longest name or contact. */
    static final int MAX_SHORT = 200;
    /** The longest sentence (backups, access log). */
    static final int MAX_SENTENCE = 1000;
    private static final int MAX_URL = 2000;

    private static final Pattern HOST = Pattern.compile("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+");

    /**
     * @param privacy the settings
     * @return the checked notice
     * @throws IllegalStateException if a setting is not acceptable; the message names the variable
     */
    public static PrivacyNotice of(CwcProperties.Privacy privacy) {
        String name = text("CWC_OPERATOR_NAME", privacy.getOperatorName(), MAX_SHORT);
        String contact = text("CWC_OPERATOR_CONTACT", privacy.getOperatorContact(), MAX_SHORT);
        String backups = text("CWC_PRIVACY_BACKUP_RETENTION", privacy.getBackupRetention(), MAX_SENTENCE);
        String accessLog = text("CWC_PRIVACY_ACCESS_LOG", privacy.getAccessLog(), MAX_SENTENCE);
        String serverLog = text("CWC_PRIVACY_SERVER_LOG", privacy.getServerLog(), MAX_SENTENCE);
        String redirect = null;
        if (!privacy.getUrl().isEmpty()) {
            redirect = httpsUrl(privacy.getUrl());
            if (redirect == null) {
                throw new IllegalStateException("CWC_PRIVACY_URL must be an absolute https:// URL of your own "
                        + "privacy notice, e.g. https://example.org/privacy (no user name or password in it)");
            }
        }
        return new PrivacyNotice(name, contact, contactLink(contact), backups, accessLog, serverLog, redirect);
    }

    /**
     * @return whether the operator named themselves and how to reach them
     */
    public boolean operatorNamed() {
        return !operatorName.isEmpty() && !operatorContact.isEmpty();
    }

    private static String text(String variable, String value, int max) {
        if (value.length() > max) {
            throw new IllegalStateException(variable + " may have at most " + max + " characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') {
                throw new IllegalStateException(variable + " must be plain text on one line (no control characters)");
            }
        }
        return value;
    }

    /**
     * @return the contact as a link target, or null if it is neither an https URL nor an e-mail address
     */
    static String contactLink(String contact) {
        if (contact.regionMatches(true, 0, "https://", 0, 8)) {
            return httpsUrl(contact);
        }
        return EMAIL.matcher(contact).matches() ? "mailto:" + contact : null;
    }

    /**
     * @return the URL if it is an absolute https URL with a host name and without user info,
     *         in printable ASCII; otherwise null
     */
    static String httpsUrl(String text) {
        if (text.isEmpty() || text.length() > MAX_URL || !text.chars().allMatch(c -> c > 0x20 && c < 0x7f)) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            return null;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.isOpaque() || uri.getRawUserInfo() != null
                || !HOST.matcher(host).matches()) {
            return null;
        }
        return uri.toASCIIString();
    }

    /**
     * @return a duration in words, e.g. "30 minutes", "12 hours", "14 days"
     */
    static String words(Duration duration) {
        long minutes = duration.toMinutes();
        if (minutes > 0 && minutes % (24 * 60) == 0) {
            return plural(minutes / (24 * 60), "day");
        }
        if (minutes > 0 && minutes % 60 == 0) {
            return plural(minutes / 60, "hour");
        }
        if (minutes > 0) {
            return plural(minutes, "minute");
        }
        return plural(duration.toSeconds(), "second");
    }

    private static String plural(long n, String unit) {
        return n + " " + unit + (n == 1 ? "" : "s");
    }
}
