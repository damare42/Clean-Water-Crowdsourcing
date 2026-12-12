package server.web.dto;

import java.util.List;

/**
 * One page of accounts, in username order (byte-wise, ignoring case).
 *
 * @param items     the accounts
 * @param nextAfter pass as {@code after} for the next page; null on the last page
 */
public record AdminAccountPage(List<AdminAccountResponse> items, String nextAfter) {
}
