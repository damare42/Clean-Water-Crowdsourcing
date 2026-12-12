package server.web.dto;

import java.util.List;

/**
 * One page of the security log, newest first.
 *
 * @param items      the events
 * @param nextBefore pass as {@code before} for the next (older) page; null on the last page
 */
public record SecurityLogPage(List<SecurityLogEntry> items, Long nextBefore) {
}
