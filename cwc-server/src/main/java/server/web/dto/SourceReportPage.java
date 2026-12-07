package server.web.dto;

import java.util.List;

/**
 * One page of water source reports, in ascending number order.
 *
 * @param items     the reports
 * @param nextAfter pass as {@code after} for the next page; null on the last page
 */
public record SourceReportPage(List<SourceReportResponse> items, Integer nextAfter) {
}
