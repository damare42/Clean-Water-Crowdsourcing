package server.web.pages;

import jakarta.servlet.http.HttpServletRequest;
import model.AccountType;
import model.Permission;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import server.auth.CurrentSession;
import server.reports.DenialThrottle;
import server.reports.ReportsService;
import server.web.TileProvider;
import server.web.WebPages;
import tools.jackson.databind.json.JsonMapper;

/**
 * The web client's pages (P4.7a: read-only). Each page is a server-rendered shell: its
 * scripts (static/js) read the data from {@code /api/v1}, so the API's permission checks,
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

    private final DenialThrottle access;
    private final ReportsService reports;
    private final TileProvider tiles;
    private final WebAssets assets;
    private final String tileAttribution;

    public PageController(DenialThrottle access, ReportsService reports, TileProvider tiles, JsonMapper json,
                          WebAssets assets) {
        this.access = access;
        this.reports = reports;
        this.assets = assets;
        this.tiles = tiles;
        this.tileAttribution = json.writeValueAsString(tiles.attribution());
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

    @GetMapping("/map")
    String map(HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.MAP, Permission.VIEW_SOURCE_REPORTS);
        model.addAttribute("withMap", true);
        model.addAttribute("withPurity", session.account().hasPermission(Permission.VIEW_PURITY_REPORTS));
        model.addAttribute("tileUrl", tiles.url());
        model.addAttribute("tileMaxZoom", tiles.maxZoom());
        model.addAttribute("tileAttribution", tileAttribution);
        return "map";
    }

    @GetMapping("/reports/source")
    String sourceReports(HttpServletRequest request, Model model) {
        page(request, model, NavItem.SOURCE_REPORTS, Permission.VIEW_SOURCE_REPORTS);
        model.addAttribute("kind", "source");
        return "reports";
    }

    @GetMapping("/reports/source/{number}")
    String sourceReport(@PathVariable String number, HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.SOURCE_REPORTS, Permission.VIEW_SOURCE_REPORTS);
        return report("source", number, session, model);
    }

    @GetMapping("/reports/purity")
    String purityReports(HttpServletRequest request, Model model) {
        page(request, model, NavItem.PURITY_REPORTS, Permission.VIEW_PURITY_REPORTS);
        model.addAttribute("kind", "purity");
        return "reports";
    }

    @GetMapping("/reports/purity/{number}")
    String purityReport(@PathVariable String number, HttpServletRequest request, Model model) {
        CurrentSession session = page(request, model, NavItem.PURITY_REPORTS, Permission.VIEW_PURITY_REPORTS);
        return report("purity", number, session, model);
    }

    @GetMapping("/history")
    String history(HttpServletRequest request, Model model) {
        page(request, model, NavItem.PURITY_HISTORY, Permission.VIEW_PURITY_HISTORY);
        return "history";
    }

    /**
     * Checks the permission and fills the layout's attributes.
     *
     * @return the signed-in session
     */
    private CurrentSession page(HttpServletRequest request, Model model, NavItem item, Permission permission) {
        CurrentSession session = PageModel.session();
        if (session == null) {
            // Not reached: the security configuration only lets signed-in requests through.
            throw new IllegalStateException("A page needs a signed-in session");
        }
        access.require(session, permission);
        model.addAllAttributes(PageModel.common(request, item.id(), assets));
        return session;
    }

    /** A report's page; 404 for a number that is malformed or names no report. */
    private String report(String kind, String number, CurrentSession session, Model model) {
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
        model.addAttribute("number", Integer.parseInt(number));
        model.addAttribute("withHistory", session.account().hasPermission(Permission.VIEW_PURITY_HISTORY));
        return "report";
    }
}
