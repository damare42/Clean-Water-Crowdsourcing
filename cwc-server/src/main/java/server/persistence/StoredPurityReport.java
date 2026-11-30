package server.persistence;

import model.WaterPurityReport;

import java.util.Objects;
import java.util.UUID;

/**
 * A stored water purity report and the stable id of the account that filed it.
 *
 * @param report     the report; its reporter is the username when it was filed
 * @param reporterId the reporter's account id, or null if unknown (e.g. imported)
 */
public record StoredPurityReport(WaterPurityReport report, UUID reporterId) {

    public StoredPurityReport {
        Objects.requireNonNull(report, "report");
    }
}
