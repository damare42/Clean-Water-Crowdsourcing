package server.web;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.session.DisableEncodeUrlFilter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import server.auth.SessionService;
import server.config.CwcProperties;
import server.persistence.ClientType;
import tools.jackson.databind.json.JsonMapper;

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
 *     <li>request bodies limited to 16 KB; the client address resolved once per request.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
public class SecurityConfiguration {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    /** Permissions-Policy for every response. */
    static final String PERMISSIONS_POLICY = "geolocation=(self), camera=(), microphone=()";

    @Bean
    ProblemWriter problemWriter(JsonMapper json) {
        return new ProblemWriter(json);
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, SessionService sessions, CwcProperties properties,
                                    ClientAddressResolver addresses, CookieCsrfTokenRepository csrfTokens,
                                    ProblemWriter problems) throws Exception {
        RequestMatcher csrfRequired = request -> !SAFE_METHODS.contains(request.getMethod())
                && RequestClient.of(request) == ClientType.WEB;
        return http
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(b -> b.disable())
                .formLogin(f -> f.disable())
                .logout(l -> l.disable())
                .requestCache(c -> c.disable())
                .csrf(c -> c.csrfTokenRepository(csrfTokens).requireCsrfProtectionMatcher(csrfRequired))
                .headers(h -> h
                        .contentSecurityPolicy(csp -> csp.policyDirectives(contentSecurityPolicy(properties)))
                        .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN))
                        .frameOptions(f -> f.deny())
                        .httpStrictTransportSecurity(hsts -> {
                            hsts.includeSubDomains(true).maxAgeInSeconds(31_536_000);
                            if (properties.getWeb().isSecureCookies()) {
                                // Production runs behind a TLS proxy, so the request itself may look
                                // like plain http; browsers ignore HSTS on real http anyway.
                                hsts.requestMatcher(AnyRequestMatcher.INSTANCE);
                            }
                        })
                        .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy", PERMISSIONS_POLICY)))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login", "/api/v1/auth/register").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/csrf").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((request, response, ex) ->
                                problems.write(response, HttpStatus.UNAUTHORIZED, "You need to log in"))
                        .accessDeniedHandler((request, response, ex) -> problems.write(response,
                                HttpStatus.FORBIDDEN, ex instanceof CsrfException
                                        ? "The CSRF token is missing or not valid"
                                        : "You are not allowed to do this")))
                .addFilterBefore(new ClientAddressFilter(addresses), DisableEncodeUrlFilter.class)
                .addFilterAfter(new ErrorGuardFilter(problems), HeaderWriterFilter.class)
                .addFilterAfter(new BodySizeLimitFilter(problems), ErrorGuardFilter.class)
                .addFilterBefore(new SessionAuthenticationFilter(sessions, properties.getWeb().sessionCookieName()),
                        AnonymousAuthenticationFilter.class)
                .build();
    }

    /**
     * @return the Content-Security-Policy: same-origin only, plus the configured map tile host
     */
    static String contentSecurityPolicy(CwcProperties properties) {
        String tileHost = properties.getWeb().getTileHost();
        String images = tileHost.isEmpty() ? "'self' data:" : "'self' data: https://" + tileHost;
        return "default-src 'self'; script-src 'self'; style-src 'self'; img-src " + images
                + "; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self';"
                + " object-src 'none'";
    }
}
