package de.prgrm.quarkus.neo4j.ogm.runtime.repository.util;

/**
 * A page request: the zero-based page number and the page size.
 *
 * @param page the zero-based page number, not negative
 * @param size the number of elements per page, between 1 and {@link #MAX_SIZE}
 */
public record Pageable(int page, int size) {

    /** The largest allowed page size. Larger results are read with the unpaged methods. */
    public static final int MAX_SIZE = 10_000;

    public Pageable {
        if (page < 0) {
            throw new IllegalArgumentException("Page must not be negative");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new IllegalArgumentException("Page size must be between 1 and " + MAX_SIZE);
        }
    }

    public static Pageable of(int page, int size) {
        return new Pageable(page, size);
    }

    /** The number of elements before this page. */
    public long skip() {
        return (long) page * size;
    }
}
