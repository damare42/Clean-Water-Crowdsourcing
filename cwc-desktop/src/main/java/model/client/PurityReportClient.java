package model.client;

import model.Account;
import model.GeoPoint;
import model.PurityHistory;
import model.PurityMetric;
import model.WaterPurityCondition;
import model.WaterPurityReport;

import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Water purity reports and the purity history.
 */
public interface PurityReportClient {

    List<WaterPurityReport> list(Account viewer);

    Optional<WaterPurityReport> find(Account viewer, int number);

    WaterPurityReport submit(Account reporter, GeoPoint location, WaterPurityCondition condition, double virusPpm,
                             double contaminantPpm);

    OptionalInt nextNumber(Account actor);

    /**
     * @throws IllegalArgumentException with a message for the user for an invalid radius or year
     */
    PurityHistory history(Account viewer, GeoPoint center, double radiusKm, int year, PurityMetric metric);

    /**
     * @return the time zone whose calendar months the history uses
     */
    ZoneId zone();
}
