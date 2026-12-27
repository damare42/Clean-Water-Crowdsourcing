package server.config;

import model.security.PasswordHasher;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The server's own settings ({@code cwc.*}); see {@code application.properties} for the
 * environment variables that set them.
 */
@ConfigurationProperties("cwc")
public class CwcProperties {

    /** PBKDF2 iterations for new password hashes. */
    private int passwordIterations = PasswordHasher.DEFAULT_ITERATIONS;
    /**
     * Addresses (IP literals or CIDR ranges) of reverse proxies whose X-Forwarded-For header is
     * trusted. Empty: the client address is always the connection's address.
     */
    private List<String> trustedProxies = new ArrayList<>();
    private final Web web = new Web();
    private final Sessions sessions = new Sessions();
    private final RateLimits rateLimits = new RateLimits();
    private final SecurityLog securityLog = new SecurityLog();
    private final Privacy privacy = new Privacy();

    public int getPasswordIterations() {
        return passwordIterations;
    }

    public void setPasswordIterations(int passwordIterations) {
        this.passwordIterations = passwordIterations;
    }

    public List<String> getTrustedProxies() {
        return trustedProxies;
    }

    public void setTrustedProxies(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? new ArrayList<>() : trustedProxies;
    }

    public Web getWeb() {
        return web;
    }

    public Sessions getSessions() {
        return sessions;
    }

    public RateLimits getRateLimits() {
        return rateLimits;
    }

    public SecurityLog getSecurityLog() {
        return securityLog;
    }

    public Privacy getPrivacy() {
        return privacy;
    }

    /**
     * The privacy notice of the web client ({@code /privacy}, README "Privacy (server)"): who
     * runs the site and what the server cannot know by itself. Plain text, never HTML; checked
     * at start-up by {@code server.web.pages.PrivacyNotice}.
     */
    public static class Privacy {
        /** Who runs this site (CWC_OPERATOR_NAME). */
        private String operatorName = "";
        /** How to reach them: an e-mail address, an https URL or other text (CWC_OPERATOR_CONTACT). */
        private String operatorContact = "";
        /** A sentence on how long backups and their copies are kept (CWC_PRIVACY_BACKUP_RETENTION). */
        private String backupRetention = "";
        /** A sentence on the web server's access log in front of the server (CWC_PRIVACY_ACCESS_LOG). */
        private String accessLog = "";
        /** A sentence on how long the server's and the database's own logs are kept (CWC_PRIVACY_SERVER_LOG). */
        private String serverLog = "";
        /** The operator's own notice: /privacy redirects there; https only (CWC_PRIVACY_URL). */
        private String url = "";

        public String getOperatorName() {
            return operatorName;
        }

        public void setOperatorName(String operatorName) {
            this.operatorName = strip(operatorName);
        }

        public String getOperatorContact() {
            return operatorContact;
        }

        public void setOperatorContact(String operatorContact) {
            this.operatorContact = strip(operatorContact);
        }

        public String getBackupRetention() {
            return backupRetention;
        }

        public void setBackupRetention(String backupRetention) {
            this.backupRetention = strip(backupRetention);
        }

        public String getAccessLog() {
            return accessLog;
        }

        public void setAccessLog(String accessLog) {
            this.accessLog = strip(accessLog);
        }

        public String getServerLog() {
            return serverLog;
        }

        public void setServerLog(String serverLog) {
            this.serverLog = strip(serverLog);
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = strip(url);
        }

        private static String strip(String value) {
            return value == null ? "" : value.strip();
        }
    }

    /** The security log's retention (the nightly maintenance job). */
    public static class SecurityLog {
        /**
         * Events older than this many days are deleted every night; at least 30, the floor that
         * the database's retention function enforces as well.
         */
        private int retentionDays = 365;

        public int getRetentionDays() {
            return retentionDays;
        }

        public void setRetentionDays(int retentionDays) {
            if (retentionDays < 30) {
                throw new IllegalArgumentException("cwc.security-log.retention-days must be at least 30");
            }
            this.retentionDays = retentionDays;
        }
    }

    /** Browser-facing settings. */
    public static class Web {
        /**
         * Secure cookies with the {@code __Host-} prefix. Only switch off for local
         * development over plain http; browsers refuse {@code __Host-} cookies without it.
         */
        private boolean secureCookies = true;
        /**
         * Map tiles of the web client (README, "Web client"): a Leaflet URL template with
         * {z}, {x} and {y}, and optionally {r} and {key}. Empty: the development default,
         * the OpenStreetMap volunteer tiles (not for a public site). The Content-Security-Policy
         * allows exactly this URL's origin; see {@code server.web.TileProvider}.
         */
        private String tileUrl = "";
        /**
         * Attribution shown on the map: text with {@code <a href="https://...">} links, as the
         * tile providers publish it. Required with {@link #tileUrl}.
         */
        private String tileAttribution = "";
        /** The highest zoom level the tile provider serves. */
        private int tileMaxZoom = 19;
        /**
         * A public browser key for the tile provider, put in place of {key} in the URL. Browsers
         * see it: restrict it to the site's domain at the provider.
         */
        private String tileKey = "";

        public boolean isSecureCookies() {
            return secureCookies;
        }

        public void setSecureCookies(boolean secureCookies) {
            this.secureCookies = secureCookies;
        }

        public String getTileUrl() {
            return tileUrl;
        }

        public void setTileUrl(String tileUrl) {
            this.tileUrl = tileUrl == null ? "" : tileUrl.strip();
        }

        public String getTileAttribution() {
            return tileAttribution;
        }

        public void setTileAttribution(String tileAttribution) {
            this.tileAttribution = tileAttribution == null ? "" : tileAttribution.strip();
        }

        public int getTileMaxZoom() {
            return tileMaxZoom;
        }

        public void setTileMaxZoom(int tileMaxZoom) {
            this.tileMaxZoom = tileMaxZoom;
        }

        public String getTileKey() {
            return tileKey;
        }

        public void setTileKey(String tileKey) {
            this.tileKey = tileKey == null ? "" : tileKey.strip();
        }

        /**
         * @return the session cookie's name
         */
        public String sessionCookieName() {
            return secureCookies ? "__Host-cwc_session" : "cwc_session";
        }

        /**
         * @return the CSRF cookie's name
         */
        public String csrfCookieName() {
            return secureCookies ? "__Host-cwc_csrf" : "cwc_csrf";
        }
    }

    /** How long sessions last, per client type. */
    public static class Sessions {
        private Duration webIdle = Duration.ofMinutes(30);
        private Duration webAbsolute = Duration.ofHours(12);
        private Duration desktopIdle = Duration.ofDays(14);
        private Duration desktopAbsolute = Duration.ofDays(30);

        public Duration getWebIdle() {
            return webIdle;
        }

        public void setWebIdle(Duration webIdle) {
            this.webIdle = webIdle;
        }

        public Duration getWebAbsolute() {
            return webAbsolute;
        }

        public void setWebAbsolute(Duration webAbsolute) {
            this.webAbsolute = webAbsolute;
        }

        public Duration getDesktopIdle() {
            return desktopIdle;
        }

        public void setDesktopIdle(Duration desktopIdle) {
            this.desktopIdle = desktopIdle;
        }

        public Duration getDesktopAbsolute() {
            return desktopAbsolute;
        }

        public void setDesktopAbsolute(Duration desktopAbsolute) {
            this.desktopAbsolute = desktopAbsolute;
        }
    }

    /** Request limits per client address (and, for reports, per account). */
    public static class RateLimits {
        /** Login (and password change) attempts per minute from one address. */
        private int loginPerMinute = 10;
        /** Registrations per hour from one address. */
        private int registerPerHour = 5;
        /** New reports per minute from one account. */
        private int reportsPerMinute = 30;

        public int getReportsPerMinute() {
            return reportsPerMinute;
        }

        public void setReportsPerMinute(int reportsPerMinute) {
            this.reportsPerMinute = reportsPerMinute;
        }

        public int getLoginPerMinute() {
            return loginPerMinute;
        }

        public void setLoginPerMinute(int loginPerMinute) {
            this.loginPerMinute = loginPerMinute;
        }

        public int getRegisterPerHour() {
            return registerPerHour;
        }

        public void setRegisterPerHour(int registerPerHour) {
            this.registerPerHour = registerPerHour;
        }
    }
}
