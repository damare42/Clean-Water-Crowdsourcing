package server.persistence;

import model.BoundingBox;
import model.persistence.ReportRepository;

import java.util.List;
import java.util.Optional;

/**
 * The core's water source report repository plus what the API needs: reporter ids,
 * bounding-box filters and keyset paging. {@link #add} links the report to the (not
 * deleted) account whose username is the draft's reporter, and keeps that username as the
 * reporter's name even if the account is deleted later.
 */
public interface ServerReportRepository extends ReportRepository {

    /**
     * @param box only reports inside this box (it may cross the 180th meridian)
     * @param after only reports with a higher number (0 for the first page)
     * @param limit the most reports to return, at least 1
     * @return the reports in ascending number order
     */
    List<StoredSourceReport> page(BoundingBox box, int after, int limit);

    /**
     * @return the report with this number, if any
     */
    Optional<StoredSourceReport> find(int number);
}
