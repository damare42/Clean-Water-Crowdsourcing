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
        /** Map tile host allowed in the Content-Security-Policy's img-src (P4.7), e.g. tiles.example.org. */
        private String tileHost = "";

        public boolean isSecureCookies() {
            return secureCookies;
        }

        public void setSecureCookies(boolean secureCookies) {
            this.secureCookies = secureCookies;
        }

        public String getTileHost() {
            return tileHost;
        }

        public void setTileHost(String tileHost) {
            String host = tileHost == null ? "" : tileHost.strip();
            if (!host.isEmpty() && !host.matches("[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?")) {
                throw new IllegalArgumentException("cwc.web.tile-host must be a host name, e.g. tiles.example.org");
            }
            this.tileHost = host;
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
