package server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * The Clean Water Crowdsourcing server: a JSON API under {@code /api/v1} for accounts,
 * sessions and (later) reports, backed by PostgreSQL.
 */
@SpringBootApplication
public class ServerApplication {

    /**
     * Starts the web server.
     *
     * @param args Spring Boot arguments, e.g. {@code --server.port=8081}
     */
    public static void main(String[] args) {
        SpringApplication.run(ServerApplication.class, args);
    }
}
