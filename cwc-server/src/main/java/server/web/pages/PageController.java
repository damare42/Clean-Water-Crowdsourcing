package server.web.pages;

import jakarta.servlet.http.HttpServletRequest;
import model.AccountType;
import model.Permission;
import model.Validation;
import model.WaterPurityCondition;
import model.WaterSourceCondition;
import model.WaterSourceType;
import model.security.SecurityEventType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import server.auth.CurrentSession;
import server.auth.PasswordChangeService;
import server.config.CwcProperties;
import server.persistence.ServerEventType;
import server.persistence.jdbc.JdbcSecurityLogRepository;
import server.reports.DenialThrottle;
import server.reports.ReportsService;
import server.web.TileProvider;
import server.web.WebPages;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The web client's pages. Each page is a server-rendered shell: its scripts (static/js) read
 * and write the data through {@code /api/v1}, so the API's permission checks, validation,
 * paging and errors apply unchanged, and data only ever reaches the page as text.
 * <p>
 * A page the account type may not see answers 403 (and is recorded like an API denial,
 * {@link DenialThrottle}); a signed-out visitor is sent to the sign-in page by the security
 * configuration. Not part of the command-line tools (create-admin, migrate, ...).
 */
@Controller
@ConditionalOnWebApplication
public class PageController {

    private static final String REPORT_NUMBER = "[1-9][0-9]{0,8}";
    /** Labels of the server's own security log events (as the desktop app's model.client.LogEntry). */
    private static final Map<String, String> SERVER_EVENT_LABELS = Map.of(
            ServerEventType.PASSWORD_CHANGED.name(), "Password changed",
            ServerEventType.SESSION_REVOKED.name(), "Signed out everywhere",
            ServerEventType.RATE_LIMITED.name(), "Rate limited",
            ServerEventType.IMPORTED.name(), "Imported");

    private final DenialThrottle access;
    private final ReportsService reports;
    private final TileProvider tiles;
    private final WebAssets assets;
    private final PrivacyNotice privacy;
    private final CwcProperties properties;
    private final String tileAttribution;
    /** The security log's event types and their labels (JSON), as the desktop app shows them. */
    private final String eventLabels;

    public PageController(DenialThrottle access, ReportsService reports, TileProvider tiles, JsonMapper json,
                          WebAssets assets, PrivacyNotice privacy, CwcProperties properties) {
        this.access = access;
        this.privacy = privacy;
        this.properties = properties;
        this.reports = reports;
        this.assets = assets;
        this.tiles = tiles;
        this.tileAttribution = json.writeValueAsString(tiles.attribution());
        Map<String, String> labels = new LinkedHashMap<>();
        for (SecurityEventType type : SecurityEventType.values()) {
            labels.put(type.name(), type.label());
        }
        labels.putAll(SERVER_EVENT_LABELS);
        this.eventLabels = json.writeValueAsString(labels);
    }

    @GetMapping("/")
    String home() {
        return "redirect:/map";
    }

    @GetMapping(WebPages.SIGN_IN)
    String signIn(@RequestParam(required = false) String reason, HttpServletRequest request, Model model) {
        if (PageModel.session() != null) {
            return "redirect:/map";
        }
        model.addAllAttributes(PageModel.common(request, "", assets));
        model.addAttribute("notice", SignInNotice.of(reason));
        return "signin";
    }

    @GetMapping("/register")
    String register(HttpServletRequest request, Model model) {
        if (PageModel.session() != null) {
            return "redirect:/map";
        }
        model.addAllAttributes(PageModel.common(request, "", assets));
        model.addAttribute("accountTypes", AccountType.selfRegistrable());
        return "register";
    }

    /**
     * The privacy notice, signed in or not: what the server keeps, why and for how long, from
     * its real settings, and the operator's statements ({@link PrivacyNotice}). With
     * CWC_PRIVACY_URL it redirects to the operator's own notice.
     */
    @GetMapping("/privacy")
    String privacy(HttpServletRequest request, Model model) {
        if (privacy.redirect() != null) {
            return "redirect:" + privacy.redirect();
        }
        model.addAllAttributes(PageModel.common(request, "", assets));
        model.addAttribute("privacy", privacy);
        CwcProperties.Sessions sessions = properties.getSessions();
        model.addAttribute("webIdle", PrivacyNotice.words(sessions.getWebIdle()));
        model.addAttribute("webAbsolute", PrivacyNotice.words(sessions.getWebAbsolute()));
        model.addAttribute("desktopIdle", PrivacyNotice.words(sessions.getDesktopIdle()));
        model.addAttribute("desktopAbsolute", PrivacyNotice.words(sessions.getDesktopAbsolute()));
        // Revocations are pruned after the longest a session can live (MaintenanceJob).
        model.addAttribute("revocationsKept", PrivacyNotice.words(sessions.getDesktopAbsolute()));
        model.addAttribute("loginFailuresKept", PrivacyNotice.words(JdbcSecurityLogRepository.LOGIN_FAILURE_RETENTION));
        model.addAttribute("securityLogDays", properties.getSecurityLog().getRetentionDays());
        model.addAttribute("sessionCookie", properties.getWeb().sessionCookieName());
        model.addAttribute("csrfCookie", properties.getWeb().csrfCookieName());
        URI tileOrigin = URI.create(tiles.origin());
        model.addAttribute("tileHost", tileOrigin.getPort() == -1 ? tileOrigin.getHost()
                : tileOrigin.getHost() + ":" + tileOrigin.getPort());
        return "privacy";
    }

    @GetMapping("/map")
    String map(HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.MAP, Permission.VIEW_SOURCE_REPORTS);
        model.addAttribute("withPurity", session.account().hasPermission(Permission.VIEW_PURITY_REPORTS));
        model.addAttribute("canFileSource", session.account().hasPermission(Permission.SUBMIT_SOURCE_REPORT));
        model.addAttribute("canFilePurity", session.account().hasPermission(Permission.SUBMIT_PURITY_REPORT));
        withTiles(model);
        return "map";
    }

    @GetMapping("/reports/source")
    String sourceReports(HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.SOURCE_REPORTS, Permission.VIEW_SOURCE_REPORTS);
        model.addAttribute("kind", "source");
        model.addAttribute("canFile", session.account().hasPermission(Permission.SUBMIT_SOURCE_REPORT));
        return "reports";
    }

    /** Filing a water source report: Users, Workers and Managers ({@code SUBMIT_SOURCE_REPORT}). */
    @GetMapping("/reports/source/new")
    String newSourceReport(HttpServletRequest request, Model model) {
        page(request, model, NavItem.SOURCE_REPORTS, Permission.SUBMIT_SOURCE_REPORT);
        model.addAttribute("kind", "source");
        model.addAttribute("heading", "File a water source report");
        model.addAttribute("waterTypes", WaterSourceType.values());
        model.addAttribute("conditions", WaterSourceCondition.values());
        model.addAttribute("messages", Map.of(
                "latitude", Validation.MSG_INVALID_LATITUDE,
                "longitude", Validation.MSG_INVALID_LONGITUDE,
                "waterType", Validation.MSG_TYPE_REQUIRED,
                "waterCondition", Validation.MSG_CONDITION_REQUIRED));
        withTiles(model);
        return "report-form";
    }

    @GetMapping("/reports/source/{number}")
    String sourceReport(@PathVariable String number, @RequestParam(required = false) String filed,
                        HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.SOURCE_REPORTS, Permission.VIEW_SOURCE_REPORTS);
        return report("source", number, "1".equals(filed), session, model);
    }

    @GetMapping("/reports/purity")
    String purityReports(HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.PURITY_REPORTS, Permission.VIEW_PURITY_REPORTS);
        model.addAttribute("kind", "purity");
        model.addAttribute("canFile", session.account().hasPermission(Permission.SUBMIT_PURITY_REPORT));
        return "reports";
    }

    /** Filing a water purity report: Workers and Managers ({@code SUBMIT_PURITY_REPORT}). */
    @GetMapping("/reports/purity/new")
    String newPurityReport(HttpServletRequest request, Model model) {
        page(request, model, NavItem.PURITY_REPORTS, Permission.SUBMIT_PURITY_REPORT);
        model.addAttribute("kind", "purity");
        model.addAttribute("heading", "File a water purity report");
        model.addAttribute("conditions", WaterPurityCondition.values());
        model.addAttribute("messages", Map.of(
                "latitude", Validation.MSG_INVALID_LATITUDE,
                "longitude", Validation.MSG_INVALID_LONGITUDE,
                "overallCondition", Validation.MSG_PURITY_CONDITION_REQUIRED,
                "virusPpm", Validation.MSG_INVALID_VIRUS_PPM,
                "contaminantPpm", Validation.MSG_INVALID_CONTAMINANT_PPM));
        withTiles(model);
        return "report-form";
    }

    @GetMapping("/reports/purity/{number}")
    String purityReport(@PathVariable String number, @RequestParam(required = false) String filed,
                        HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.PURITY_REPORTS, Permission.VIEW_PURITY_REPORTS);
        return report("purity", number, "1".equals(filed), session, model);
    }

    @GetMapping("/history")
    String history(HttpServletRequest request, Model model) {
        page(request, model, NavItem.PURITY_HISTORY, Permission.VIEW_PURITY_HISTORY);
        return "history";
    }

    /**
     * The accounts (administrators, {@code MANAGE_USERS}): the API's {@code /api/v1/admin}
     * list, ban, unban, delete and "sign out everywhere". There is no role change or unlock:
     * the API has neither.
     */
    @GetMapping("/admin/accounts")
    String adminAccounts(HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.ACCOUNTS, Permission.MANAGE_USERS);
        model.addAttribute("selfId", session.accountId().toString());
        return "admin-accounts";
    }

    /** The security log (administrators, {@code MANAGE_USERS}), newest first. */
    @GetMapping("/admin/security-log")
    String securityLog(HttpServletRequest request, Model model) {
        page(request, model, NavItem.SECURITY_LOG, Permission.MANAGE_USERS);
        model.addAttribute("eventLabels", eventLabels);
        return "security-log";
    }

    /**
     * The signed-in account's profile and password: every account type (the API's
     * {@code PATCH /api/v1/me} and {@code POST /api/v1/auth/password} need no permission).
     */
    @GetMapping("/profile")
    String profile(HttpServletRequest request, Model model) {
        signedIn();
        model.addAllAttributes(PageModel.common(request, "profile", assets));
        model.addAttribute("messages", Map.of(
                "name", Validation.MSG_INVALID_NAME,
                "email", Validation.MSG_INVALID_EMAIL,
                "currentPassword", PasswordChangeService.MSG_WRONG_CURRENT_PASSWORD,
                "newPassword", Validation.MSG_INVALID_PASSWORD,
                "confirmPassword", Validation.MSG_PASSWORD_MISMATCH));
        return "profile";
    }

    private static CurrentSession signedIn() {
        CurrentSession session = PageModel.session();
        if (session == null) {
            // Not reached: the security configuration only lets signed-in requests through.
            throw new IllegalStateException("A page needs a signed-in session");
        }
        return session;
    }

    /**
     * Checks the permission and fills the layout's attributes.
     *
     * @return the signed-in session
     */
    private CurrentSession page(HttpServletRequest request, Model model, NavItem item, Permission permission) {
        CurrentSession session = signedIn();
        access.require(session, permission);
        model.addAllAttributes(PageModel.common(request, item.id(), assets));
        return session;
    }

    /** The map settings of a page with a map (Leaflet's files, the tile provider). */
    private void withTiles(Model model) {
        model.addAttribute("withMap", true);
        model.addAttribute("tileUrl", tiles.url());
        model.addAttribute("tileMaxZoom", tiles.maxZoom());
        model.addAttribute("tileAttribution", tileAttribution);
    }

    /**
     * A report's page; 404 for a number that is malformed or names no report.
     *
     * @param filed whether the page follows filing the report (it then says so)
     */
    private String report(String kind, String number, boolean filed, CurrentSession session, Model model) {
        if (!number.matches(REPORT_NUMBER)) {
            throw new PageExceptionResolver.PageNotFoundException();
        }
        int n = Integer.parseInt(number);
        boolean exists = "purity".equals(kind) ? reports.getPurity(session, n).isPresent()
                : reports.getSource(session, n).isPresent();
        if (!exists) {
            throw new PageExceptionResolver.PageNotFoundException(PageExceptionResolver.MSG_NO_REPORT);
        }
        model.addAttribute("kind", kind);
        model.addAttribute("number", n);
        model.addAttribute("filed", filed);
        model.addAttribute("withHistory", session.account().hasPermission(Permission.VIEW_PURITY_HISTORY));
        model.addAttribute("canFilePurity", session.account().hasPermission(Permission.SUBMIT_PURITY_REPORT));
        return "report";
    }
}
