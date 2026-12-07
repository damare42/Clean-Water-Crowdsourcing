package server.reports;

import java.util.List;
import java.util.function.ToIntFunction;

/**
 * One page of a keyset-paged list, in ascending number order.
 *
 * @param items     the items
 * @param nextAfter the {@code after} value for the next page, or null if this is the last page
 */
public record Page<T>(List<T> items, Integer nextAfter) {

    public Page {
        items = List.copyOf(items);
    }

    /**
     * @param fetched up to {@code limit} + 1 items; one more than the limit means there is a next page
     * @param limit the page size
     * @param number the number of an item
     */
    static <T> Page<T> of(List<T> fetched, int limit, ToIntFunction<T> number) {
        if (fetched.size() <= limit) {
            return new Page<>(fetched, null);
        }
        List<T> items = fetched.subList(0, limit);
        return new Page<>(items, number.applyAsInt(items.get(limit - 1)));
    }
}
