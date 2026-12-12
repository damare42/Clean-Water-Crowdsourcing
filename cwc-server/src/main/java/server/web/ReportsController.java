package server.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import model.BoundingBox;
import model.GeoPoint;
import model.PurityMetric;
import model.Validation;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import server.auth.CurrentSession;
import server.reports.Page;
import server.reports.ReportsService;
import server.persistence.StoredPurityReport;
import server.persistence.StoredSourceReport;
import server.web.dto.PurityHistoryResponse;
import server.web.dto.PurityReportPage;
import server.web.dto.PurityReportRequest;
import server.web.dto.PurityReportResponse;
import server.web.dto.SourceReportPage;
import server.web.dto.SourceReportRequest;
import server.web.dto.SourceReportResponse;

import java.net.URI;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Water source reports, water purity reports and the purity history ({@code /api/v1}).
 * What each account type may do is the core's permission matrix: everyone signed in may
 * view source reports; Users, Workers and Managers may file them; Workers and Managers may
 * file and view purity reports; Managers may view the history. Denials are 403 and are
 * recorded in the security log.
 */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Reports", description = "Water source and purity reports, purity history")
public class ReportsController {

    /** Reports per page unless {@code limit} says otherwise. */
    static final int DEFAULT_PAGE = 100;
    /** Digits only; the value is then range-checked as an int (up to 2147483647). */
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,20}");
    private static final String MSG_AFTER = "after must be a report number from 0 to " + Integer.MAX_VALUE;
    private static final String MSG_LIMIT = "limit must be a whole number from 1 to " + ReportsService.MAX_PAGE;
    private static final String MSG_METRIC = "metric must be Virus or Contaminant";
    private static final String MSG_ZONE = "zone must be a time zone id such as Europe/Berlin or UTC";
    private static final String MSG_NO_REPORT = "There is no report with this number";
    private static final String MSG_NUMBER_RANGE = "Report numbers go up to " + Integer.MAX_VALUE;

    private final ReportsService reports;
    private final RateLimiter reportLimiter;

    public ReportsController(ReportsService reports, @Qualifier("reportRateLimiter") RateLimiter reportLimiter) {
        this.reports = reports;
        this.reportLimiter = reportLimiter;
    }

    // Water source reports

    @PostMapping("/source-reports")
    @Operation(summary = "File a water source report",
            description = "Users, Workers and Managers. The reporter and the time are set by the server. "
                    + "At most 30 new reports per minute and account.")
    @ApiResponse(responseCode = "201", description = "Filed")
    @ApiResponse(responseCode = "400", description = "Invalid report")
    @ApiResponse(responseCode = "403", description = "This account type may not file source reports")
    @ApiResponse(responseCode = "429", description = "Too many new reports")
    @ApiResponse(responseCode = "503", description = "Busy (an import is running): try again after Retry-After seconds")
    ResponseEntity<SourceReportResponse> createSource(@Parameter(hidden = true) @AuthenticationPrincipal
                                                      CurrentSession session, @RequestBody SourceReportRequest form) {
        reportLimiter.acquire(session.accountId().toString());
        StoredSourceReport stored = userError(() -> reports.createSource(session,
                required(form.latitude(), Validation.MSG_INVALID_LATITUDE),
                required(form.longitude(), Validation.MSG_INVALID_LONGITUDE),
                form.waterType(), form.waterCondition()));
        return ResponseEntity.created(URI.create("/api/v1/source-reports/" + stored.report().getReportNumber()))
                .body(SourceReportResponse.of(stored));
    }

    @GetMapping("/source-reports")
    @Operation(summary = "List water source reports",
            description = "Ascending by number, keyset paged: pass the page's nextAfter as after for the next one.")
    @ApiResponse(responseCode = "200", description = "One page")
    @ApiResponse(responseCode = "400", description = "Invalid bbox, after or limit")
    @ApiResponse(responseCode = "403", description = "This account type may not view source reports")
    SourceReportPage listSource(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                @Parameter(description = "minLat,minLon,maxLat,maxLon; minLon > maxLon crosses the "
                                        + "180th meridian") @RequestParam(required = false) String bbox,
                                @Parameter(description = "Only reports with a higher number (default 0)")
                                @RequestParam(required = false) String after,
                                @Parameter(description = "Page size, 1 to 500 (default 100)")
                                @RequestParam(required = false) String limit) {
        Page<StoredSourceReport> page = userError(() -> reports.listSource(session, box(bbox),
                after(after), limit(limit)));
        return new SourceReportPage(page.items().stream().map(SourceReportResponse::of).toList(), page.nextAfter());
    }

    @GetMapping("/source-reports/{number}")
    @Operation(summary = "One water source report")
    @ApiResponse(responseCode = "200", description = "The report")
    @ApiResponse(responseCode = "404", description = "No such report")
    SourceReportResponse getSource(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                   @PathVariable String number) {
        int n = reportNumber(number);
        return reports.getSource(session, n).map(SourceReportResponse::of)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, MSG_NO_REPORT));
    }

    // Water purity reports

    @PostMapping("/purity-reports")
    @Operation(summary = "File a water purity report",
            description = "Workers and Managers. The reporter and the time are set by the server. "
                    + "At most 30 new reports per minute and account.")
    @ApiResponse(responseCode = "201", description = "Filed")
    @ApiResponse(responseCode = "400", description = "Invalid report")
    @ApiResponse(responseCode = "403", description = "This account type may not file purity reports")
    @ApiResponse(responseCode = "429", description = "Too many new reports")
    @ApiResponse(responseCode = "503", description = "Busy (an import is running): try again after Retry-After seconds")
    ResponseEntity<PurityReportResponse> createPurity(@Parameter(hidden = true) @AuthenticationPrincipal
                                                      CurrentSession session, @RequestBody PurityReportRequest form) {
        reportLimiter.acquire(session.accountId().toString());
        StoredPurityReport stored = userError(() -> reports.createPurity(session,
                new GeoPoint(required(form.latitude(), Validation.MSG_INVALID_LATITUDE),
                        required(form.longitude(), Validation.MSG_INVALID_LONGITUDE)),
                form.overallCondition(),
                required(form.virusPpm(), Validation.MSG_INVALID_VIRUS_PPM),
                required(form.contaminantPpm(), Validation.MSG_INVALID_CONTAMINANT_PPM)));
        return ResponseEntity.created(URI.create("/api/v1/purity-reports/" + stored.report().getReportNumber()))
                .body(PurityReportResponse.of(stored));
    }

    @GetMapping("/purity-reports")
    @Operation(summary = "List water purity reports", description = "Workers and Managers; paged like source reports.")
    @ApiResponse(responseCode = "200", description = "One page")
    @ApiResponse(responseCode = "400", description = "Invalid bbox, after or limit")
    @ApiResponse(responseCode = "403", description = "This account type may not view purity reports")
    PurityReportPage listPurity(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                @Parameter(description = "minLat,minLon,maxLat,maxLon; minLon > maxLon crosses the "
                                        + "180th meridian") @RequestParam(required = false) String bbox,
                                @Parameter(description = "Only reports with a higher number (default 0)")
                                @RequestParam(required = false) String after,
                                @Parameter(description = "Page size, 1 to 500 (default 100)")
                                @RequestParam(required = false) String limit) {
        Page<StoredPurityReport> page = userError(() -> reports.listPurity(session, box(bbox),
                after(after), limit(limit)));
        return new PurityReportPage(page.items().stream().map(PurityReportResponse::of).toList(), page.nextAfter());
    }

    @GetMapping("/purity-reports/{number}")
    @Operation(summary = "One water purity report", description = "Workers and Managers.")
    @ApiResponse(responseCode = "200", description = "The report")
    @ApiResponse(responseCode = "403", description = "This account type may not view purity reports")
    @ApiResponse(responseCode = "404", description = "No such report")
    PurityReportResponse getPurity(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                   @PathVariable String number) {
        int n = reportNumber(number);
        return reports.getPurity(session, n).map(PurityReportResponse::of)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, MSG_NO_REPORT));
    }

    // Purity history

    @GetMapping("/purity-history")
    @Operation(summary = "Purity history near a location",
            description = "Managers. Monthly averages of virus or contaminant PPM over the purity reports within "
                    + "radiusKm (great-circle distance) of lat/lon, filed in the given year in the given time zone's "
                    + "calendar. The same computation as the desktop app's chart.")
    @ApiResponse(responseCode = "200", description = "The averages; months without reports are left out")
    @ApiResponse(responseCode = "400", description = "Invalid location, radius, year, metric or zone")
    @ApiResponse(responseCode = "403", description = "Only Managers may view the purity history")
    PurityHistoryResponse history(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                  @Parameter(description = "Latitude, -90 to 90") @RequestParam(required = false)
                                  String lat,
                                  @Parameter(description = "Longitude, -180 to 180") @RequestParam(required = false)
                                  String lon,
                                  @Parameter(description = "Radius in km, more than 0 and at most 20000")
                                  @RequestParam(required = false) String radiusKm,
                                  @Parameter(description = "Calendar year, 1900 to 9999")
                                  @RequestParam(required = false) String year,
                                  @Parameter(description = "Virus or Contaminant") @RequestParam(required = false)
                                  String metric,
                                  @Parameter(description = "Time zone id for the calendar months (default UTC)")
                                  @RequestParam(required = false) String zone) {
        String zoneId = zone == null ? "UTC" : zone;
        return userError(() -> PurityHistoryResponse.of(reports.history(session,
                GeoPoint.parse(lat, lon), Validation.parseRadiusKm(radiusKm), Validation.parseYear(year),
                metric(metric), zone(zoneId)), zoneId));
    }

    private static double required(Double value, String message) {
        if (value == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, message);
        }
        return value;
    }

    private static BoundingBox box(String bbox) {
        return bbox == null ? BoundingBox.WORLD : BoundingBox.parse(bbox);
    }

    private static int after(String after) {
        if (after == null) {
            return 0;
        }
        if (!NUMBER.matcher(after).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_AFTER);
        }
        return toInt(after, MSG_AFTER);
    }

    private static int limit(String limit) {
        if (limit == null) {
            return DEFAULT_PAGE;
        }
        if (!NUMBER.matcher(limit).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_LIMIT);
        }
        int value = toInt(limit, MSG_LIMIT);
        if (value < 1 || value > ReportsService.MAX_PAGE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_LIMIT);
        }
        return value;
    }

    private static int reportNumber(String number) {
        if (!NUMBER.matcher(number).matches()) {
            throw new ApiException(HttpStatus.NOT_FOUND, MSG_NO_REPORT);
        }
        int value = toInt(number, MSG_NUMBER_RANGE);
        if (value < 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, MSG_NO_REPORT);
        }
        return value;
    }

    /**
     * @param digits one or more ASCII digits
     * @return the value, if it fits in an int
     * @throws ApiException (400) with the message if it does not
     */
    private static int toInt(String digits, String message) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, message);
        }
    }

    private static PurityMetric metric(String metric) {
        for (PurityMetric m : PurityMetric.values()) {
            if (m.name().equals(metric)) {
                return m;
            }
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, MSG_METRIC);
    }

    private static ZoneId zone(String zone) {
        if (!InputRules.isPlainText(zone) || zone.length() > 64) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_ZONE);
        }
        try {
            return ZoneId.of(zone);
        } catch (DateTimeException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_ZONE);
        }
    }

    /**
     * Runs a call whose IllegalArgumentExceptions carry messages for the user (core validation).
     */
    private static <T> T userError(Supplier<T> call) {
        try {
            return call.get();
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
