package model.client;

import model.Account;
import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceType;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Water source reports.
 */
public interface SourceReportClient {

    /**
     * @return all reports in ascending number order
     * @throws model.service.PermissionDeniedException if the viewer may not view them
     */
    List<WaterSourceReport> list(Account viewer);

    Optional<WaterSourceReport> find(Account viewer, int number);

    /**
     * @return the stored report
     * @throws IllegalArgumentException with a message for the user if the report is invalid
     * @throws model.service.PermissionDeniedException if the reporter may not file reports
     */
    WaterSourceReport submit(Account reporter, double latitude, double longitude, WaterSourceType type,
                             WaterSourceCondition condition);

    /**
     * @return the number the next report will get, or empty if only the server knows it
     */
    OptionalInt nextNumber(Account actor);
}
