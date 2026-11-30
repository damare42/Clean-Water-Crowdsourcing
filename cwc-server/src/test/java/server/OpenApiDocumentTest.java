package server;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import server.support.ApiClient;
import server.support.HermeticServerTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The committed OpenAPI document ({@code docs/api/openapi.json}) must match the one the
 * server generates, so the build fails when the API changes without the document. To
 * update it: {@code ./mvnw -pl cwc-server -am test -Dtest=OpenApiDocumentTest
 * -Dsurefire.failIfNoSpecifiedTests=false -Dcwc.openapi.write=true}.
 */
@HermeticServerTest
class OpenApiDocumentTest {

    static final Path DOCUMENT = Path.of(System.getProperty("user.dir")).resolve("../docs/api/openapi.json")
            .normalize();

    @LocalServerPort
    int port;

    @Test
    void committedDocumentMatchesTheGeneratedOne() throws IOException {
        ApiClient.Response response = ApiClient.desktop(port, "203.0.113.1").get("/v3/api-docs");
        assertEquals(200, response.status(), response::toString);
        String generated = normalize(response.body());
        assertTrue(generated.contains("\"/api/v1/auth/login\""), generated);
        // Enums are documented (and written) by constant name, never by a toString() label.
        assertTrue(generated.contains("\"enum\" : [ \"Virus\", \"Contaminant\" ]"), "metric enum");
        assertTrue(!generated.contains("Virus PPM") && !generated.contains("Login succeeded"), "a label leaked");
        if (Boolean.getBoolean("cwc.openapi.write")) {
            Files.createDirectories(DOCUMENT.getParent());
            Files.writeString(DOCUMENT, generated, StandardCharsets.UTF_8);
        }
        String committed = Files.exists(DOCUMENT) ? normalize(Files.readString(DOCUMENT, StandardCharsets.UTF_8)) : "";
        assertEquals(committed, generated, "docs/api/openapi.json is out of date; regenerate it with "
                + "-Dcwc.openapi.write=true (see this test's comment)");
    }

    private static String normalize(String json) {
        return json.replace("\r\n", "\n").strip() + "\n";
    }
}
