package de.prgrm.quarkus.neo4j.ogm.runtime.repository.util;

import java.util.List;

/**
 * One page of a result, with the total number of elements.
 */
public record Paged<T>(
        List<T> content,
        long totalElements,
        int page,
        int size) {

    public int totalPages() {
        if (size <= 0 || totalElements <= 0) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, (totalElements + size - 1) / size);
    }
}
