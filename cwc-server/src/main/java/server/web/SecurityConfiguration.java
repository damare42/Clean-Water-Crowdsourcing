package server.web;

import jakarta.servlet.DispatcherType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.session.DisableEncodeUrlFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import server.auth.SessionService;
import server.config.CwcProperties;
import server.persistence.ClientType;
import server.persistence.Revocation;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.Set;

/**
 * Web security (§3.4 of the Phase 4 plan):
 * <ul>
 *     <li>no HTTP session: requests are authenticated by a server-side session token
 *         ({@link SessionAuthenticationFilter});</li>
 *     <li>CSRF tokens for every state-changing web (cookie) request; desktop (Bearer)
 *         requests are exempt (see {@link RequestClient});</li>
 *     <li>strict security headers on every response;</li>
 *     <li>401 and 403 as problem responses;</li>
 *     <li>request bodies limited to 16 KB; the client address resolved once per request;</li>
 *     <li>the web client's pages ({@link WebPages}) send signed-out visitors to the sign-in
 *         page instead of answering 401.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
public class SecurityConfiguration {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    @Bean
    ProblemWriter problemWriter(JsonMapper json) {
        return new ProblemWriter(json);
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, SessionService sessions, CwcProperties properties,
                                    ClientAddressResolver addresses, CookieCsrfTokenRepository csrfTokens,
                                    ProblemWriter problems, SecurityHeaders headers) throws Exception {
        RequestMatcher csrfRequired = request -> !SAFE_METHODS.contains(request.getMethod())
                && RequestClient.of(request) == ClientType.WEB;
        return http
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(b -> b.disable())
                .formLogin(f -> f.disable())
                .logout(l -> l.disable())
                .requestCache(c -> c.disable())
                // The CSRF token is renewed at sign-in (AuthController), not on every signed-in
                // request: without a session, Spring's default strategy would see each request as
                // a new authentication and replace the token, so a browser's token would stop
                // working after its next request.
                .csrf(c -> c.csrfTokenRepository(csrfTokens).requireCsrfProtectionMatcher(csrfRequired)
                        .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy())
                        .csrfTokenRequestHandler(new HeaderOnlyCsrfTokenRequestHandler()))
                .headers(h -> {
                    h.defaultsDisabled();
                    headers.writers().forEach(h::addHeaderWriter);
                })
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login", "/api/v1/auth/register").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/csrf").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        // The web client: its files, and the pages a signed-out visitor needs.
                        .requestMatchers(HttpMethod.GET, "/assets/**", "/signin", "/register", "/privacy").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((request, response, ex) -> {
                            if (WebPages.isPage(request)) {
                                // A web page: to the sign-in page, which says why if a session ended.
                                response.sendRedirect(WebPages.signInLocation(request));
                                return;
                            }
                            // A token whose session the server ended: say why (e.g. the ban message).
                            if (request.getAttribute(SessionAuthenticationFilter.REVOCATION)
                                    instanceof Revocation reason) {
                                problems.write(response, HttpStatus.UNAUTHORIZED, reason.message(),
                                        Map.of("reason", reason.code()));
                            } else {
                                problems.write(response, HttpStatus.UNAUTHORIZED, "You need to log in");
                            }
                        })
                        .accessDeniedHandler((request, response, ex) -> problems.write(response,
                                HttpStatus.FORBIDDEN, ex instanceof CsrfException
                                        ? "The CSRF token is missing or not valid"
                                        : "You are not allowed to do this")))
                .addFilterBefore(new ClientAddressFilter(addresses), DisableEncodeUrlFilter.class)
                .addFilterAfter(new ErrorGuardFilter(problems), HeaderWriterFilter.class)
                .addFilterBefore(new SessionAuthenticationFilter(sessions, properties.getWeb().sessionCookieName()),
                        AnonymousAuthenticationFilter.class)
                .build();
    }

    @Bean
    SecurityHeaders securityHeaders(CwcProperties properties) {
        return new SecurityHeaders(properties);
    }

    /**
     * The body size limit runs first, before Spring Security and before anything that could
     * read a request body.
     */
    @Bean
    FilterRegistrationBean<BodySizeLimitFilter> bodySizeLimitFilter(ProblemWriter problems, SecurityHeaders headers) {
        FilterRegistrationBean<BodySizeLimitFilter> registration =
                new FilterRegistrationBean<>(new BodySizeLimitFilter(problems, headers));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.setDispatcherTypes(DispatcherType.REQUEST);
        return registration;
    }

    /**
     * Requests the firewall rejects (e.g. "//", ";" or "/./" in the path) get a problem
     * response with the usual security headers.
     */
    @Bean
    RequestRejectedHandler requestRejectedHandler(ProblemWriter problems, SecurityHeaders headers) {
        return (request, response, ex) -> {
            headers.write(request, response);
            problems.write(response, HttpStatus.BAD_REQUEST, "The request URL is not allowed");
        };
    }
}
