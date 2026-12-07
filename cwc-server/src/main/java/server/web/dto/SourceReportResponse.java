package server.web.dto;

import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceType;
import server.persistence.StoredSourceReport;

import java.time.Instant;
import java.util.UUID;

/**
 * A water source report.
 *
 * @param number         the report number (per kind, from 1, no gaps)
 * @param reporter       the reporter's username when the report was filed
 * @param reporterId     the reporter's account id (null if unknown)
 * @param reportedAt     when the server received it
 * @param latitude       latitude
 * @param longitude      longitude
 * @param waterType      the kind of source
 * @param waterCondition its condition
 */
public record SourceReportResponse(int number, String reporter, UUID reporterId, Instant reportedAt,
                                   double latitude, double longitude, WaterSourceType waterType,
                                   WaterSourceCondition waterCondition) {

    public static SourceReportResponse of(StoredSourceReport stored) {
        WaterSourceReport r = stored.report();
        return new SourceReportResponse(r.getReportNumber(), r.getReporter(), stored.reporterId(), r.getReportedAt(),
                r.getLatitude(), r.getLongitude(), r.getType(), r.getCondition());
    }
}
