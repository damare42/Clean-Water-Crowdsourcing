package server.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import server.config.CwcProperties;

import java.util.List;
import java.util.Set;

/**
 * Describes the API for the generated OpenAPI document ({@code docs/api/openapi.json}). The
 * {@code /v3/api-docs} endpoint itself is off unless {@code CWC_OPENAPI_ENABLED=true}.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfiguration {

    /** Operations anyone may call. */
    private static final Set<String> PUBLIC = Set.of("POST /api/v1/auth/login", "POST /api/v1/auth/register",
            "GET /api/v1/auth/csrf");
    private static final String PROBLEM = "#/components/schemas/Problem";

    @Bean
    OpenAPI cwcOpenApi(CwcProperties properties) {
        return new OpenAPI()
                .info(new Info()
                        .title("Clean Water Crowdsourcing API")
                        .version("v1")
                        .description("JSON API of the Clean Water Crowdsourcing server. Errors are RFC 9457 "
                                + "problem details (application/problem+json). Desktop clients send "
                                + "X-CWC-Client: desktop when logging in and then Authorization: Bearer <token>; "
                                + "web clients use the HttpOnly session cookie and send X-CSRF-TOKEN with every "
                                + "state-changing request. Request bodies are limited to 16 KB; unknown fields "
                                + "are rejected and enum values must match exactly.")
                        .license(new License().name("MIT")))
                .servers(List.of(new Server().url("/")))
                .components(new Components()
                        .addSecuritySchemes("bearer", new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("bearer").description("Desktop session token"))
                        .addSecuritySchemes("cookie", new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.COOKIE).name(properties.getWeb().sessionCookieName())
                                .description("Web session cookie (plus X-CSRF-TOKEN on state-changing requests)")))
                .security(List.of(new SecurityRequirement().addList("bearer"),
                        new SecurityRequirement().addList("cookie")));
    }

    /**
     * Error responses as problem details; 401 and (for web clients) 403 on every protected
     * operation; no security requirement on the public ones.
     */
    @Bean
    OpenApiCustomizer problemResponses() {
        return api -> {
            api.getComponents().addSchemas("Problem", problemSchema());
            api.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
                if (PUBLIC.contains(method.name() + " " + path)) {
                    operation.setSecurity(List.of());
                } else {
                    operation.getResponses().putIfAbsent("401", new ApiResponse().description(
                            "Not logged in, or the session was ended by the server (see reason)"));
                }
                if (method != PathItem.HttpMethod.GET) {
                    operation.getResponses().putIfAbsent("403",
                            new ApiResponse().description("Web clients: the CSRF token is missing or not valid"));
                }
                operation.getResponses().forEach((code, response) -> {
                    if (code.startsWith("4") || code.startsWith("5")) {
                        response.setContent(new Content().addMediaType("application/problem+json",
                                new MediaType().schema(new Schema<>().$ref(PROBLEM))));
                    }
                });
            }));
        };
    }

    @SuppressWarnings("rawtypes")
    private static Schema problemSchema() {
        return new ObjectSchema()
                .description("RFC 9457 problem details")
                .addProperty("type", new StringSchema().example("about:blank"))
                .addProperty("title", new StringSchema().example("Unauthorized"))
                .addProperty("status", new IntegerSchema().example(401))
                .addProperty("detail", new StringSchema().example("Invalid log in. Please try again"))
                .addProperty("instance", new StringSchema())
                .addProperty("reason", new StringSchema()._enum(List.of("banned", "deleted", "password_changed",
                        "signed_out")).description("401 only: why the server ended the session of this token"));
    }
}
