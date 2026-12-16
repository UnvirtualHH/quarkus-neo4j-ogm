package de.prgrm.quarkus.neo4j.ogm.runtime.mapping;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.repository.ReactiveRelationVisitor;
import io.smallrye.mutiny.Uni;

/**
 * Reactive counterpart of {@link RelationLoader}. Implementations are generated at compile time.
 *
 * <p>
 * Loading is breadth-first and batched: one query per relationship field and traversal level for the
 * whole batch, instead of one query per entity (N+1).
 *
 * @param <T> entity type
 */
public interface ReactiveRelationLoader<T> {

    /**
     * Loads the relationships of all given entities, recursing into the related entities up to the
     * declared depth limits.
     *
     * @param entities the entities whose relationships are loaded; mutated in place
     * @param currentDepth the traversal depth of {@code entities} (roots are depth 0)
     * @param ctx traversal context of this operation (depth limit, cycle detection)
     * @return the same list once all relationships are loaded
     */
    Uni<List<T>> loadRelations(List<T> entities, int currentDepth, ReactiveRelationVisitor.VisitorContext ctx);
}
