package server.web.dto;

import model.WaterPurityCondition;

/**
 * A new water purity report (workers and managers). The reporter and the time are the
 * server's.
 *
 * @param latitude         -90 to 90
 * @param longitude        -180 to 180
 * @param overallCondition Safe, Treatable or Unsafe
 * @param virusPpm         0 to 1000000
 * @param contaminantPpm   0 to 1000000
 */
public record PurityReportRequest(Double latitude, Double longitude, WaterPurityCondition overallCondition,
                                  Double virusPpm, Double contaminantPpm) {
}
