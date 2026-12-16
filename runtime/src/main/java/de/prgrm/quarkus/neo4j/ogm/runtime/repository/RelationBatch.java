package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.ArrayList;
import java.util.List;

import org.neo4j.driver.SimpleQueryRunner;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.ReactiveRelationLoader;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationLoader;
import io.smallrye.mutiny.Uni;

/**
 * Helpers used by the generated relation loaders for batched, breadth-first relationship loading.
 */
public final class RelationBatch {

    /**
     * Maximum number of source ids sent in one relationship query. Larger batches are split.
     */
    public static final int MAX_IDS_PER_QUERY = 1000;

    private RelationBatch() {
    }

    /**
     * Normalises an id for use as a grouping key, so that the value returned by the database and the
     * value held by the entity compare equal (Neo4j returns every integral number as {@code Long}).
     */
    public static Object key(Object id) {
        if (id instanceof Number number && !(id instanceof Double) && !(id instanceof Float)) {
            return number.longValue();
        }
        return id instanceof java.util.UUID ? id.toString() : id;
    }

    /**
     * Splits ids into chunks of at most {@link #MAX_IDS_PER_QUERY}.
     */
    public static List<List<Object>> chunks(List<Object> ids) {
        if (ids.size() <= MAX_IDS_PER_QUERY) {
            return List.of(ids);
        }
        List<List<Object>> chunks = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += MAX_IDS_PER_QUERY) {
            chunks.add(ids.subList(i, Math.min(i + MAX_IDS_PER_QUERY, ids.size())));
        }
        return chunks;
    }

    /**
     * Loads the next traversal level for related entities of one type and applies their post-load
     * converters afterwards.
     */
    public static <R> void loadNested(Repository<R> repository, List<R> items, int depth, SimpleQueryRunner runner) {
        if (items.isEmpty()) {
            return;
        }
        RelationLoader<R> loader = repository.getRelationLoader();
        if (loader != null) {
            loader.loadRelations(items, depth, runner);
        }
        for (R item : items) {
            repository.getEntityMapper().applyPostLoadConverters(item);
        }
    }

    /**
     * Reactive variant of {@link #loadNested(Repository, List, int, SimpleQueryRunner)}.
     */
    public static <R> Uni<Void> loadNested(ReactiveRepository<R> repository, List<R> items, int depth,
            ReactiveRelationVisitor.VisitorContext ctx) {
        if (items.isEmpty()) {
            return Uni.createFrom().voidItem();
        }
        ReactiveRelationLoader<R> loader = repository.getRelationLoader();
        Uni<List<R>> loaded = (loader != null)
                ? loader.loadRelations(items, depth, ctx)
                : Uni.createFrom().item(items);
        return loaded
                .invoke(list -> list.forEach(item -> repository.getEntityMapper().applyPostLoadConverters(item)))
                .replaceWithVoid();
    }
}
