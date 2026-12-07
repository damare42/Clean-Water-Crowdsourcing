package server.web.dto;

import model.WaterSourceCondition;
import model.WaterSourceType;

/**
 * A new water source report. The reporter and the time are the server's: the signed-in
 * account and the server clock.
 *
 * @param latitude       -90 to 90
 * @param longitude      -180 to 180
 * @param waterType      the kind of source (exact constant name, e.g. "Well")
 * @param waterCondition its condition (exact constant name, e.g. "Potable")
 */
public record SourceReportRequest(Double latitude, Double longitude, WaterSourceType waterType,
                                  WaterSourceCondition waterCondition) {
}
