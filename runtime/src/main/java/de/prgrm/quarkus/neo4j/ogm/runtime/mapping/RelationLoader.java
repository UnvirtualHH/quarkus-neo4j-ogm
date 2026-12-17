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

    /**
     * The relationships of the entity bound to {@code n}, as one Cypher expression to return with it (see
     * {@link de.prgrm.quarkus.neo4j.ogm.runtime.repository.RelationTree}), or {@code null} if they are loaded
     * level by level: when the related types form a cycle, or the tree would get too large. Generated at
     * build time.
     */
    default String relationTree() {
        return null;
    }

    /**
     * Assigns the relationships of entities of this type at one traversal depth from their trees and adds the
     * related entities to the next depth. Generated at build time; does not query.
     *
     * @param entities the entities of this type at this depth
     * @param trees their trees, {@code trees.get(i)} belongs to {@code entities.get(i)}
     * @param currentDepth the traversal depth of {@code entities} (roots are depth 0)
     * @param level decides which entities are expanded and collects the next depth
     */
    default void assignTree(List<T> entities, List<org.neo4j.driver.Value> trees, int currentDepth,
            de.prgrm.quarkus.neo4j.ogm.runtime.repository.RelationTree.Level level) {
        // no relationships to load
    }
}
