package de.prgrm.quarkus.neo4j.ogm.runtime.mapping;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Detects cycles while a generated mapper converts an object graph via {@code toDb()}.
 *
 * <p>
 * {@code toDb()} recurses into related entities. In a cyclic object graph ({@code a.friends = [b]},
 * {@code b.friends = [a]}) that recursion would never end. Generated mappers call {@link #enter(Object)}
 * first: if the entity is already being converted further up the stack, the mapper returns a reference
 * (properties only, no relationships) instead of recursing again. The repository then links to the
 * already persisted node by its id.
 *
 * <p>
 * State is kept per thread and by object identity; {@code toDb()} is fully synchronous.
 */
public final class ToDbCycleGuard {

    private static final ThreadLocal<Map<Object, Boolean>> IN_PROGRESS = new ThreadLocal<>();

    /** Set while converting the properties only: every entity then counts as already in progress. */
    private static final ThreadLocal<Boolean> PROPERTIES_ONLY = new ThreadLocal<>();

    private ToDbCycleGuard() {
    }

    /**
     * Marks the entity as "being converted".
     *
     * @param entity the entity about to be converted
     * @return {@code true} if the caller now owns the conversion and must call {@link #exit(Object)};
     *         {@code false} if the entity is already being converted further up the stack (cycle)
     */
    public static boolean enter(Object entity) {
        if (PROPERTIES_ONLY.get() != null) {
            return false;
        }
        Map<Object, Boolean> inProgress = IN_PROGRESS.get();
        if (inProgress == null) {
            inProgress = new IdentityHashMap<>();
            IN_PROGRESS.set(inProgress);
        }
        return inProgress.putIfAbsent(entity, Boolean.TRUE) == null;
    }

    /**
     * Ends the conversion of an entity previously passed to {@link #enter(Object)} with result
     * {@code true}. Clears the thread-local once the outermost conversion is done.
     */
    public static void exit(Object entity) {
        Map<Object, Boolean> inProgress = IN_PROGRESS.get();
        if (inProgress == null) {
            return;
        }
        inProgress.remove(entity);
        if (inProgress.isEmpty()) {
            IN_PROGRESS.remove();
        }
    }

    /**
     * Runs a conversion that skips the relationships of every entity: the mappers return the properties only,
     * without converting related entities.
     */
    public static <R> R propertiesOnly(java.util.function.Supplier<R> conversion) {
        if (PROPERTIES_ONLY.get() != null) {
            return conversion.get();
        }
        PROPERTIES_ONLY.set(Boolean.TRUE);
        try {
            return conversion.get();
        } finally {
            PROPERTIES_ONLY.remove();
        }
    }
}
