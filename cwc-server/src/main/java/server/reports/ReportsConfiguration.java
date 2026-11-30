package server.reports;

import model.service.AccessControl;
import model.service.PurityReportService;
import model.service.ReportService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import server.config.CwcProperties;
import server.persistence.ServerEventLog;
import server.persistence.ServerPurityReportRepository;
import server.persistence.ServerReportRepository;
import server.web.RateLimiter;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;

/**
 * The core report services on the server's repositories, and the per-account limit on
 * new reports.
 */
@Configuration(proxyBeanMethods = false)
public class ReportsConfiguration {

    @Bean
    ReportService reportService(ServerReportRepository reports, Clock clock, AccessControl access) {
        return new ReportService(reports, clock, access);
    }

    /** The zone is only used by the core's own history method; the API passes a zone per request. */
    @Bean
    PurityReportService purityReportService(ServerPurityReportRepository reports, Clock clock, AccessControl access) {
        return new PurityReportService(reports, clock, ZoneOffset.UTC, access);
    }

    /** Denials are recorded at most once per account, permission and minute. */
    @Bean
    DenialThrottle denialThrottle(AccessControl access, ServerEventLog events, Clock clock) {
        return new DenialThrottle(access, events, clock, Duration.ofMinutes(1));
    }

    @Bean
    ReportsService reportsService(ReportService sourceReports, PurityReportService purityReports,
                                  ServerReportRepository sourceRepository, ServerPurityReportRepository purityRepository,
                                  DenialThrottle denials) {
        return new ReportsService(sourceReports, purityReports, sourceRepository, purityRepository, denials);
    }

    /** New reports (of either kind) per account and minute. */
    @Bean
    RateLimiter reportRateLimiter(CwcProperties properties, Clock clock, ServerEventLog events) {
        return new RateLimiter("report", properties.getRateLimits().getReportsPerMinute(), Duration.ofMinutes(1),
                clock, events);
    }
}
