package server.cli;

import model.service.AuthService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Administration commands run from the command line (see {@code server.ServerApplication}).
 */
@Configuration(proxyBeanMethods = false)
public class CliConfiguration {

    @Bean
    CreateAdminCommand createAdminCommand(AuthService auth) {
        return new CreateAdminCommand(auth);
    }
}
