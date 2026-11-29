package server.cli;

import model.Account;
import model.service.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code create-admin --id <id> --email <address> [--first-name <name>] [--last-name <name>]}:
 * creates the first administrator account. It works only while no administrator exists
 * (checking and creating are atomic); afterwards it refuses. The password comes from the
 * file named by {@code CWC_ADMIN_PASSWORD_FILE}, or from stdin (asked twice without echo on
 * a terminal, otherwise the first line). The password is never echoed or logged.
 */
public class CreateAdminCommand {

    private static final Logger LOGGER = LoggerFactory.getLogger(CreateAdminCommand.class);

    /** The command name, the first program argument. */
    public static final String NAME = "create-admin";
    /** Created. */
    public static final int EXIT_CREATED = 0;
    /** Refused: an administrator exists, or the id, names, e-mail or password are invalid. */
    public static final int EXIT_REFUSED = 1;
    /** Wrong arguments, or the password could not be read. */
    public static final int EXIT_USAGE = 2;

    static final String USAGE = "Usage: create-admin --id <id> --email <address> [--first-name <name>]"
            + " [--last-name <name>]; the password is read from CWC_ADMIN_PASSWORD_FILE or stdin";
    private static final Set<String> OPTIONS = Set.of("--id", "--email", "--first-name", "--last-name");

    private final AuthService auth;

    public CreateAdminCommand(AuthService auth) {
        this.auth = auth;
    }

    /**
     * @param args the arguments after the command name
     * @param passwords where the password comes from
     * @return the exit code: {@link #EXIT_CREATED}, {@link #EXIT_REFUSED} or {@link #EXIT_USAGE}
     */
    public int run(List<String> args, PasswordSource passwords) {
        Map<String, String> options = parse(args);
        if (options == null || !options.containsKey("--id") || !options.containsKey("--email")) {
            LOGGER.error(USAGE);
            return EXIT_USAGE;
        }
        String id = options.get("--id");
        if (auth.hasAdministrator()) {
            LOGGER.error("Refused: {}", AuthService.MSG_ADMIN_EXISTS);
            return EXIT_REFUSED;
        }
        char[] password;
        try {
            password = passwords.read(id);
        } catch (IOException e) {
            LOGGER.error("Could not read the password: {}", e.getMessage());
            return EXIT_USAGE;
        }
        try {
            String email = options.get("--email");
            Account admin = auth.createFirstAdministrator(id, options.getOrDefault("--first-name", "Server"),
                    options.getOrDefault("--last-name", "Administrator"), email, email, password, password);
            LOGGER.info("Created the administrator account {}", admin.getId());
            return EXIT_CREATED;
        } catch (IllegalArgumentException e) {
            // Core messages: user-facing, never containing the password.
            LOGGER.error("Refused: {}", e.getMessage());
            return EXIT_REFUSED;
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    /**
     * @return the options, or null if the arguments are malformed
     */
    private static Map<String, String> parse(List<String> args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            String name;
            String value;
            int eq = arg.indexOf('=');
            if (arg.startsWith("--") && eq > 0) {
                name = arg.substring(0, eq);
                value = arg.substring(eq + 1);
            } else if (i + 1 < args.size()) {
                name = arg;
                value = args.get(++i);
            } else {
                return null;
            }
            if (!OPTIONS.contains(name) || options.putIfAbsent(name, value) != null) {
                return null;
            }
        }
        return options;
    }
}
