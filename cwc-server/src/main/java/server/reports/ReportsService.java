package server.reports;

import model.BoundingBox;
import model.GeoPoint;
import model.MonthlyAverage;
import model.Permission;
import model.PurityHistory;
import model.PurityMetric;
import model.Validation;
import model.WaterPurityCondition;
import model.WaterPurityReport;
import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceType;
import model.service.AccessControl;
import model.service.PurityReportService;
import model.service.ReportService;
import server.auth.CurrentSession;
import server.persistence.ServerPurityReportRepository;
import server.persistence.ServerReportRepository;
import server.persistence.StoredPurityReport;
import server.persistence.StoredSourceReport;

import java.time.Instant;
import java.time.Year;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Reports and the purity history for the API. Permissions are the core's
 * ({@code AccountType} → {@link Permission}), checked here through {@link DenialThrottle}:
 * denials are recorded in the security log by the core {@link AccessControl}, at most once
 * per account, permission and minute. Creating a report goes through the core
 * {@link ReportService} and {@link PurityReportService} (same validation, server clock); the
 * history uses the core's exact computation ({@link PurityReportService#monthlyAverages}) on
 * the candidates of a bounding-box query.
 */
public class ReportsService {

    /** The most reports one page may hold. */
    public static final int MAX_PAGE = 500;

    private final ReportService sourceReports;
    private final PurityReportService purityReports;
    private final ServerReportRepository sourceRepository;
    private final ServerPurityReportRepository purityRepository;
    private final DenialThrottle access;

    public ReportsService(ReportService sourceReports, PurityReportService purityReports,
                          ServerReportRepository sourceRepository, ServerPurityReportRepository purityRepository,
                          DenialThrottle access) {
        this.sourceReports = Objects.requireNonNull(sourceReports, "sourceReports");
        this.purityReports = Objects.requireNonNull(purityReports, "purityReports");
        this.sourceRepository = Objects.requireNonNull(sourceRepository, "sourceRepository");
        this.purityRepository = Objects.requireNonNull(purityRepository, "purityRepository");
        this.access = Objects.requireNonNull(access, "access");
    }

    /**
     * @throws model.service.PermissionDeniedException without {@link Permission#SUBMIT_SOURCE_REPORT}
     * @throws IllegalArgumentException with a user-facing message for invalid data
     */
    public StoredSourceReport createSource(CurrentSession session, double latitude, double longitude,
                                           WaterSourceType type, WaterSourceCondition condition) {
        access.require(session, Permission.SUBMIT_SOURCE_REPORT);
        WaterSourceReport report = sourceReports.submit(session.account(), latitude, longitude, type, condition);
        return new StoredSourceReport(report, session.accountId());
    }

    /**
     * @throws model.service.PermissionDeniedException without {@link Permission#VIEW_SOURCE_REPORTS}
     */
    public Page<StoredSourceReport> listSource(CurrentSession viewer, BoundingBox box, int after, int limit) {
        access.require(viewer, Permission.VIEW_SOURCE_REPORTS);
        return Page.of(sourceRepository.page(box, after, checkLimit(limit) + 1), limit,
                r -> r.report().getReportNumber());
    }

    /**
     * @throws model.service.PermissionDeniedException without {@link Permission#VIEW_SOURCE_REPORTS}
     */
    public Optional<StoredSourceReport> getSource(CurrentSession viewer, int number) {
        access.require(viewer, Permission.VIEW_SOURCE_REPORTS);
        return sourceRepository.find(number);
    }

    /**
     * @throws model.service.PermissionDeniedException without {@link Permission#SUBMIT_PURITY_REPORT}
     * @throws IllegalArgumentException with a user-facing message for invalid data
     */
    public StoredPurityReport createPurity(CurrentSession session, GeoPoint location, WaterPurityCondition condition,
                                           double virusPpm, double contaminantPpm) {
        access.require(session, Permission.SUBMIT_PURITY_REPORT);
        WaterPurityReport report = purityReports.submit(session.account(), location, condition, virusPpm,
                contaminantPpm);
        return new StoredPurityReport(report, session.accountId());
    }

    /**
     * @throws model.service.PermissionDeniedException without {@link Permission#VIEW_PURITY_REPORTS}
     */
    public Page<StoredPurityReport> listPurity(CurrentSession viewer, BoundingBox box, int after, int limit) {
        access.require(viewer, Permission.VIEW_PURITY_REPORTS);
        return Page.of(purityRepository.page(box, after, checkLimit(limit) + 1), limit,
                r -> r.report().getReportNumber());
    }

    /**
     * @throws model.service.PermissionDeniedException without {@link Permission#VIEW_PURITY_REPORTS}
     */
    public Optional<StoredPurityReport> getPurity(CurrentSession viewer, int number) {
        access.require(viewer, Permission.VIEW_PURITY_REPORTS);
        return purityRepository.find(number);
    }

    /**
     * The monthly averages of one purity value over the reports within {@code radiusKm} of
     * {@code center} filed in {@code year} (calendar months of {@code zone}); the same result
     * as the desktop app's chart for the same reports.
     *
     * @throws model.service.PermissionDeniedException without {@link Permission#VIEW_PURITY_HISTORY}
     * @throws IllegalArgumentException with a user-facing message for an invalid radius or year
     */
    public PurityHistory history(CurrentSession viewer, GeoPoint center, double radiusKm, int year, PurityMetric metric,
                                 ZoneId zone) {
        access.require(viewer, Permission.VIEW_PURITY_HISTORY);
        Objects.requireNonNull(center, "center");
        Objects.requireNonNull(metric, "metric");
        Objects.requireNonNull(zone, "zone");
        if (!Validation.isValidRadiusKm(radiusKm)) {
            throw new IllegalArgumentException(Validation.MSG_INVALID_RADIUS);
        }
        if (!Validation.isValidYear(year)) {
            throw new IllegalArgumentException(Validation.MSG_INVALID_YEAR);
        }
        Instant from = Year.of(year).atDay(1).atStartOfDay(zone).toInstant();
        Instant until = Year.of(year + 1).atDay(1).atStartOfDay(zone).toInstant();
        List<WaterPurityReport> candidates = purityRepository.findForHistory(from, until,
                BoundingBox.around(center, radiusKm));
        List<MonthlyAverage> months = PurityReportService.monthlyAverages(candidates, center, radiusKm, year,
                metric, zone);
        return new PurityHistory(center, radiusKm, year, metric, months);
    }

    private static int checkLimit(int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be from 1 to " + MAX_PAGE);
        }
        return limit;
    }
}
