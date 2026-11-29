package server.auth;

import model.Permission;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Objects;

/**
 * A request authenticated by a session token. Its authorities are the account type's
 * permissions ({@code PERM_<name>}); the token itself is not kept here.
 */
public final class SessionAuthentication extends AbstractAuthenticationToken {

    private final transient CurrentSession session;

    public SessionAuthentication(CurrentSession session) {
        super(session.account().getPermissions().stream()
                .map(SessionAuthentication::authority)
                .map(SimpleGrantedAuthority::new)
                .toList());
        this.session = Objects.requireNonNull(session, "session");
        setAuthenticated(true);
    }

    /**
     * @return the authority name of a permission, e.g. {@code PERM_MANAGE_USERS}
     */
    public static String authority(Permission permission) {
        return "PERM_" + permission.name();
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public CurrentSession getPrincipal() {
        return session;
    }

    @Override
    public String getName() {
        return session.account().getId();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SessionAuthentication other && other.session.equals(session);
    }

    @Override
    public int hashCode() {
        return session.hashCode();
    }
}
