package de.prgrm.quarkus.neo4j.ogm.runtime.mapping;

import java.util.List;

import org.neo4j.driver.SimpleQueryRunner;

/**
 * Loads the relationships of entities of one type. Implementations are generated at compile time.
 *
 * <p>
 * Loading is breadth-first and batched: one query per relationship field and traversal level for the
 * whole batch, instead of one query per entity (N+1). All queries run on the given {@link SimpleQueryRunner},
 * i.e. inside the transaction of the calling repository operation.
 *
 * @param <T> entity type
 */
public interface RelationLoader<T> {

    /**
     * Loads the relationships of all given entities, recursing into the related entities up to the
     * declared depth limits.
     *
     * @param entities the entities whose relationships are loaded; mutated in place
     * @param currentDepth the traversal depth of {@code entities} (roots are depth 0)
     * @param runner the transaction to run the queries in
     */
    void loadRelations(List<T> entities, int currentDepth, SimpleQueryRunner runner);
}
