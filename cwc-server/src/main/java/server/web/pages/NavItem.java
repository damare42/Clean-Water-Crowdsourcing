package server.web.pages;

import model.Account;
import model.Permission;

import java.util.ArrayList;
import java.util.List;

/**
 * An entry of the web client's main navigation. Which entries an account sees follows the
 * permission matrix ({@link model.AccountType#permissions()}); the pages check the same
 * permissions, so a hidden entry is never the only protection.
 *
 * @param id    a short name, e.g. "map"; the page that is shown marks its entry as current
 * @param href  the page
 * @param label the link text
 */
public record NavItem(String id, String href, String label) {

    /** The map with the reports panel. */
    public static final NavItem MAP = new NavItem("map", "/map", "Map");
    /** The water source reports. */
    public static final NavItem SOURCE_REPORTS = new NavItem("source", "/reports/source", "Water sources");
    /** The water purity reports. */
    public static final NavItem PURITY_REPORTS = new NavItem("purity", "/reports/purity", "Purity reports");
    /** The purity history chart. */
    public static final NavItem PURITY_HISTORY = new NavItem("history", "/history", "Purity history");
    /** The accounts: ban, unban, delete, sign out everywhere (administrators). */
    public static final NavItem ACCOUNTS = new NavItem("accounts", "/admin/accounts", "Accounts");
    /** The security log (administrators). */
    public static final NavItem SECURITY_LOG = new NavItem("security-log", "/admin/security-log", "Security log");

    /**
     * @param account the signed-in account, or null
     * @return the entries the account may use, in order
     */
    public static List<NavItem> forAccount(Account account) {
        List<NavItem> items = new ArrayList<>();
        if (account == null) {
            return items;
        }
        if (account.hasPermission(Permission.VIEW_SOURCE_REPORTS)) {
            items.add(MAP);
            items.add(SOURCE_REPORTS);
        }
        if (account.hasPermission(Permission.VIEW_PURITY_REPORTS)) {
            items.add(PURITY_REPORTS);
        }
        if (account.hasPermission(Permission.VIEW_PURITY_HISTORY)) {
            items.add(PURITY_HISTORY);
        }
        if (account.hasPermission(Permission.MANAGE_USERS)) {
            items.add(ACCOUNTS);
            items.add(SECURITY_LOG);
        }
        return List.copyOf(items);
    }
}
