package server.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import model.MonthlyAverage;
import model.PurityHistory;
import model.PurityMetric;

import java.util.List;

/**
 * The purity history: monthly averages of one value over the reports near a location in one
 * year. Months without reports are left out.
 *
 * @param latitude  the location's latitude
 * @param longitude the location's longitude
 * @param radiusKm  the radius in kilometres
 * @param year      the calendar year
 * @param metric    Virus or Contaminant
 * @param zone      the time zone whose calendar months are used
 * @param count     how many reports are counted in total
 * @param months    the averages in calendar order
 */
public record PurityHistoryResponse(double latitude, double longitude, double radiusKm, int year,
                                    // The constant names, as written (PurityMetric.toString() is a label).
                                    @Schema(allowableValues = {"Virus", "Contaminant"}) PurityMetric metric,
                                    String zone, int count, List<Month> months) {

    /**
     * @param month   1 (January) to 12
     * @param average the average in PPM
     * @param reports how many reports the average is taken over
     */
    public record Month(int month, double average, int reports) {
    }

    public static PurityHistoryResponse of(PurityHistory history, String zone) {
        List<Month> months = history.months().stream()
                .map(m -> new Month(m.month().getValue(), m.average(), m.reportCount())).toList();
        int count = history.months().stream().mapToInt(MonthlyAverage::reportCount).sum();
        return new PurityHistoryResponse(history.center().latitude(), history.center().longitude(),
                history.radiusKm(), history.year(), history.metric(), zone, count, months);
    }
}
