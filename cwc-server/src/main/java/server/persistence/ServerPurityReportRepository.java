package server.persistence;

import model.BoundingBox;
import model.WaterPurityReport;
import model.persistence.PurityReportRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The core's water purity report repository plus reporter ids, bounding-box filters,
 * keyset paging and the purity history's candidate query. Reporters are linked as in
 * {@link ServerReportRepository}.
 */
public interface ServerPurityReportRepository extends PurityReportRepository {

    /**
     * @param box only reports inside this box (it may cross the 180th meridian)
     * @param after only reports with a higher number (0 for the first page)
     * @param limit the most reports to return, at least 1
     * @return the reports in ascending number order
     */
    List<StoredPurityReport> page(BoundingBox box, int after, int limit);

    /**
     * @return the report with this number, if any
     */
    Optional<StoredPurityReport> find(int number);

    /**
     * The candidates of the purity history: reports filed in [from, until) inside the box.
     * The exact distance check is left to the caller.
     *
     * @return the reports in ascending number order
     */
    List<WaterPurityReport> findForHistory(Instant from, Instant until, BoundingBox box);
}
