package server.web.dto;

import model.WaterPurityCondition;
import model.WaterPurityReport;
import server.persistence.StoredPurityReport;

import java.time.Instant;
import java.util.UUID;

/**
 * A water purity report.
 *
 * @param number           the report number (per kind, from 1, no gaps)
 * @param reporter         the reporter's username when the report was filed
 * @param reporterId       the reporter's account id (null if unknown)
 * @param reportedAt       when the server received it
 * @param latitude         latitude
 * @param longitude        longitude
 * @param overallCondition Safe, Treatable or Unsafe
 * @param virusPpm         virus concentration in PPM
 * @param contaminantPpm   contaminant concentration in PPM
 */
public record PurityReportResponse(int number, String reporter, UUID reporterId, Instant reportedAt,
                                   double latitude, double longitude, WaterPurityCondition overallCondition,
                                   double virusPpm, double contaminantPpm) {

    public static PurityReportResponse of(StoredPurityReport stored) {
        WaterPurityReport r = stored.report();
        return new PurityReportResponse(r.getReportNumber(), r.getReporter(), stored.reporterId(), r.getReportedAt(),
                r.getLocation().latitude(), r.getLocation().longitude(), r.getCondition(), r.getVirusPpm(),
                r.getContaminantPpm());
    }
}
