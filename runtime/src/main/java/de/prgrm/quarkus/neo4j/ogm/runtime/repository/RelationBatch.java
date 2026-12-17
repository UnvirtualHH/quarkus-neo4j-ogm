package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.neo4j.driver.SimpleQueryRunner;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper;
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

    // ------------------------------------------------------------------ one query per entity and level

    /**
     * The relationship query of one field, as generated: takes {@code $ids} and returns {@code __f} (the field
     * index), {@code __src} (the source id) and {@code node} (the target, mapped with {@code mapper}).
     */
    public record Query(int field, String cypher, EntityMapper<?> mapper) {
    }

    /** The queries of all fields combined into one. */
    static String union(List<Query> queries) {
        if (queries.size() == 1) {
            return queries.getFirst().cypher();
        }
        StringBuilder cypher = new StringBuilder();
        for (Query query : queries) {
            if (!cypher.isEmpty()) {
                cypher.append(" UNION ALL ");
            }
            cypher.append(query.cypher());
        }
        return cypher.toString();
    }

    /** Maps one row of the {@link #union(List) combined query} into the results. */
    static void collect(org.neo4j.driver.Record rec, Map<Integer, Query> byField,
            Map<Integer, Map<Object, List<Object>>> results) {
        int field = rec.get("__f").asInt();
        Query query = byField.get(field);
        results.computeIfAbsent(field, f -> new HashMap<>())
                .computeIfAbsent(key(rec.get("__src").asObject()), k -> new ArrayList<>())
                .add(query.mapper().map(rec, "node"));
    }

    static Map<Integer, Query> byField(List<Query> queries) {
        Map<Integer, Query> byField = new HashMap<>();
        for (Query query : queries) {
            byField.put(query.field(), query);
        }
        return byField;
    }

    /**
     * The targets of one field per source id key, from the results of a combined query.
     */
    @SuppressWarnings("unchecked")
    public static <R> Map<Object, List<R>> results(Map<Integer, Map<Object, List<Object>>> all, int field) {
        Map<Object, List<Object>> related = all.get(field);
        return related == null ? Map.of() : (Map<Object, List<R>>) (Map<?, ?>) related;
    }

    // ------------------------------------------------------------------ breadth-first loading

    /**
     * Related entities of one type waiting for their relationships to be loaded at a traversal depth.
     */
    record Pending(Object repository, List<?> items, int depth) {
    }

    /** The pending levels of the blocking load running on this thread, if any. */
    private static final ThreadLocal<ArrayDeque<Pending>> BLOCKING_LOAD = new ThreadLocal<>();

    /**
     * Loads the relationships of the roots and of everything reachable from them breadth-first: all entities
     * of one traversal depth are loaded before the next depth, so every entity is expanded on its shortest
     * path from a root (an entity first reached on a longer path would otherwise be cut off by the depth limit
     * and then skipped as already visited on the shorter one). Entities of the same type and depth reached
     * through different relationships are loaded together, with one query per relationship field.
     * Post-load converters run at the end, deepest entities first.
     */
    static <T> void loadBreadthFirst(Repository<T> repository, List<T> roots, SimpleQueryRunner runner) {
        ArrayDeque<Pending> outer = BLOCKING_LOAD.get();
        ArrayDeque<Pending> pending = new ArrayDeque<>();
        BLOCKING_LOAD.set(pending);
        List<Pending> loaded = new ArrayList<>();
        try {
            loaded.add(new Pending(repository, roots, 0));
            repository.getRelationLoader().loadRelations(roots, 0, runner);
            while (!pending.isEmpty()) {
                for (Pending level : nextLevel(pending)) {
                    loaded.add(level);
                    loadBlocking((Repository<?>) level.repository(), level.items(), level.depth(), runner);
                }
            }
        } finally {
            if (outer != null) {
                BLOCKING_LOAD.set(outer);
            } else {
                BLOCKING_LOAD.remove();
            }
        }
        applyPostLoadConverters(loaded);
    }

    @SuppressWarnings("unchecked")
    private static <R> void loadBlocking(Repository<R> repository, List<?> items, int depth, SimpleQueryRunner runner) {
        RelationLoader<R> loader = repository.getRelationLoader();
        if (loader != null) {
            loader.loadRelations((List<R>) items, depth, runner);
        }
    }

    /**
     * Removes the entries of the shallowest pending depth, merged per repository (one batch per entity type).
     */
    private static List<Pending> nextLevel(java.util.Deque<Pending> pending) {
        int depth = pending.peekFirst().depth();
        Map<Object, List<Object>> byRepository = new LinkedHashMap<>();
        while (!pending.isEmpty() && pending.peekFirst().depth() == depth) {
            Pending entry = pending.pollFirst();
            byRepository.computeIfAbsent(entry.repository(), r -> new ArrayList<>()).addAll(entry.items());
        }
        List<Pending> level = new ArrayList<>(byRepository.size());
        byRepository.forEach((repository, items) -> level.add(new Pending(repository, items, depth)));
        return level;
    }

    /** Deepest first, so that a context-aware converter sees converted related entities. */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void applyPostLoadConverters(List<Pending> loaded) {
        for (int i = loaded.size() - 1; i >= 0; i--) {
            Pending level = loaded.get(i);
            var mapper = level.repository() instanceof Repository<?> blocking
                    ? (de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper) blocking.getEntityMapper()
                    : (de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper) ((ReactiveRepository<?>) level
                            .repository()).getEntityMapper();
            for (Object item : level.items()) {
                mapper.applyPostLoadConverters(item);
            }
        }
    }

    /**
     * Called by the generated relation loaders for the next traversal level. Within a breadth-first load the
     * entities are queued; otherwise (loaders compiled against an older version used directly) they are loaded
     * at once.
     */
    public static <R> void loadNested(Repository<R> repository, List<R> items, int depth, SimpleQueryRunner runner) {
        if (items.isEmpty()) {
            return;
        }
        ArrayDeque<Pending> pending = BLOCKING_LOAD.get();
        if (pending != null) {
            pending.addLast(new Pending(repository, items, depth));
            return;
        }
        loadBlocking(repository, items, depth, runner);
        for (R item : items) {
            repository.getEntityMapper().applyPostLoadConverters(item);
        }
    }

    /**
     * Reactive variant of {@link #loadBreadthFirst(Repository, List, SimpleQueryRunner)}; the pending levels
     * live in the traversal context.
     */
    static <T> Uni<Void> loadBreadthFirst(ReactiveRepository<T> repository, List<T> roots,
            ReactiveRelationVisitor.VisitorContext ctx) {
        ctx.pending = new java.util.concurrent.ConcurrentLinkedDeque<>();
        List<Pending> loaded = new ArrayList<>();
        loaded.add(new Pending(repository, roots, 0));
        return repository.getRelationLoader().loadRelations(roots, 0, ctx)
                .chain(() -> drain(ctx, loaded))
                .invoke(() -> applyPostLoadConverters(loaded))
                .eventually(() -> ctx.pending = null);
    }

    private static Uni<Void> drain(ReactiveRelationVisitor.VisitorContext ctx, List<Pending> loaded) {
        if (ctx.pending.isEmpty()) {
            return Uni.createFrom().voidItem();
        }
        Uni<Void> level = Uni.createFrom().voidItem();
        for (Pending entry : nextLevel(ctx.pending)) {
            loaded.add(entry);
            level = level.chain(() -> loadReactive((ReactiveRepository<?>) entry.repository(), entry.items(),
                    entry.depth(), ctx));
        }
        return level.chain(() -> drain(ctx, loaded));
    }

    @SuppressWarnings("unchecked")
    private static <R> Uni<Void> loadReactive(ReactiveRepository<R> repository, List<?> items, int depth,
            ReactiveRelationVisitor.VisitorContext ctx) {
        ReactiveRelationLoader<R> loader = repository.getRelationLoader();
        return loader == null ? Uni.createFrom().voidItem()
                : loader.loadRelations((List<R>) items, depth, ctx).replaceWithVoid();
    }

    /**
     * Reactive variant of {@link #loadNested(Repository, List, int, SimpleQueryRunner)}.
     */
    public static <R> Uni<Void> loadNested(ReactiveRepository<R> repository, List<R> items, int depth,
            ReactiveRelationVisitor.VisitorContext ctx) {
        if (items.isEmpty()) {
            return Uni.createFrom().voidItem();
        }
        if (ctx != null && ctx.pending != null) {
            ctx.pending.addLast(new Pending(repository, items, depth));
            return Uni.createFrom().voidItem();
        }
        return loadReactive(repository, items, depth, ctx)
                .invoke(() -> items.forEach(item -> repository.getEntityMapper().applyPostLoadConverters(item)));
    }
}
