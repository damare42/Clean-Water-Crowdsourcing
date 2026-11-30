package server.persistence;

import model.WaterSourceReport;

import java.util.Objects;
import java.util.UUID;

/**
 * A stored water source report and the stable id of the account that filed it.
 *
 * @param report     the report; its reporter is the username when it was filed
 * @param reporterId the reporter's account id, or null if unknown (e.g. imported)
 */
public record StoredSourceReport(WaterSourceReport report, UUID reporterId) {

    public StoredSourceReport {
        Objects.requireNonNull(report, "report");
    }
}
