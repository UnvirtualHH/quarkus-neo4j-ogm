package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.neo4j.driver.Value;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.ReactiveRelationLoader;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationLoader;

/**
 * Loads relationships from a relationship tree: everything reachable from the roots up to the depth limits,
 * read together with the roots in one query instead of one query per traversal level. The tree is a Cypher
 * expression generated at build time (see {@link RelationLoader#relationTree()}): a map with one entry per
 * relationship field ({@code __r0}, {@code __r1}, ...), each a list of the related nodes' properties with
 * their own relationship entries, nested as deep as the depth limits allow.
 *
 * <p>
 * The relationships are assigned exactly as the breadth-first load ({@link RelationBatch}) assigns them:
 * depth by depth, every entity expanded on its shortest path from a root, entities already expanded skipped
 * (cycle detection), entities of one type and depth sharing an id expanded together and sharing their related
 * objects, post-load converters deepest first. Only the queries differ: the generated loaders read the related
 * entities from the tree instead of querying them.
 */
public final class RelationTree {

    /** The column of the root query that holds the tree of the root. */
    public static final String COLUMN = "__tree";

    private RelationTree() {
    }

    /**
     * The traversal decisions of the operation: which entities are expanded and which relationships loaded.
     */
    interface Visit {

        /** True if the entity is expanded at this depth; marks it as expanded. */
        boolean visit(Object entity, int depth);

        /** True if a relationship with this depth limit is loaded at this depth. */
        boolean loads(int depth, int maxDepth);
    }

    /**
     * One traversal depth: decides which entities are expanded and collects the related entities of the next
     * depth. Used by the generated loaders.
     */
    public static final class Level {

        private final Visit visit;
        private final List<Entry> next = new ArrayList<>();

        Level(Visit visit) {
            this.visit = visit;
        }

        /**
         * True if the entity is expanded at this depth (within the depth limit and not expanded before);
         * marks it as expanded.
         */
        public boolean visit(Object entity, int depth) {
            return visit.visit(entity, depth);
        }

        /** True if a relationship declared with {@code maxDepth} is loaded at {@code depth}. */
        public boolean loads(int depth, int maxDepth) {
            return visit.loads(depth, maxDepth);
        }

        /**
         * Adds a related entity, to be expanded at the next depth with its part of the tree.
         *
         * @param repository the (blocking or reactive) repository of the entity's type
         */
        public void add(Object repository, Object entity, Value tree) {
            next.add(new Entry(repository, entity, tree));
        }
    }

    private record Entry(Object repository, Object entity, Value tree) {
    }

    /**
     * The related entities of one relationship field in a tree: the list under {@code key}, empty if the tree
     * has none (the node did not exist when it was read).
     */
    public static List<Value> field(Value tree, String key) {
        if (tree == null || tree.isNull()) {
            return List.of();
        }
        Value related = tree.get(key);
        return related == null || related.isNull() ? List.of() : related.asList(value -> value);
    }

    /**
     * Assigns the relationships of the roots from their trees ({@code trees.get(i)} belongs to
     * {@code roots.get(i)}), then applies the post-load converters.
     *
     * @param repository the (blocking or reactive) repository of the roots
     */
    static void load(Object repository, List<?> roots, List<Value> trees, Visit visit) {
        List<RelationBatch.Pending> loaded = new ArrayList<>();
        List<Entry> level = new ArrayList<>(roots.size());
        for (int i = 0; i < roots.size(); i++) {
            level.add(new Entry(repository, roots.get(i), trees.get(i)));
        }
        for (int depth = 0; !level.isEmpty(); depth++) {
            Level next = new Level(visit);
            // one batch per type, in the order the types were reached, as the breadth-first load batches them
            Map<Object, List<Entry>> byRepository = new LinkedHashMap<>();
            for (Entry entry : level) {
                byRepository.computeIfAbsent(entry.repository(), r -> new ArrayList<>()).add(entry);
            }
            for (var batch : byRepository.entrySet()) {
                List<Object> entities = new ArrayList<>(batch.getValue().size());
                List<Value> batchTrees = new ArrayList<>(batch.getValue().size());
                for (Entry entry : batch.getValue()) {
                    entities.add(entry.entity());
                    batchTrees.add(entry.tree());
                }
                loaded.add(new RelationBatch.Pending(batch.getKey(), entities, depth));
                assign(batch.getKey(), entities, batchTrees, depth, next);
            }
            level = next.next;
        }
        RelationBatch.applyPostLoadConverters(loaded);
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void assign(Object repository, List<Object> entities, List<Value> trees, int depth, Level next) {
        if (repository instanceof Repository<?> blocking) {
            RelationLoader loader = blocking.getRelationLoader();
            if (loader != null) {
                loader.assignTree(entities, trees, depth, next);
            }
        } else {
            ReactiveRelationLoader loader = ((ReactiveRepository<?>) repository).getRelationLoader();
            if (loader != null) {
                loader.assignTree(entities, trees, depth, next);
            }
        }
    }

    /**
     * The query that reads the trees of existing entities by id, for entities read by a query of the caller.
     * Returns {@code __src} (the id) and the tree.
     */
    static String treesById(String label, String idProperty, String tree) {
        return "UNWIND $ids AS __id MATCH (n:" + label + " {" + idProperty + ": __id}) RETURN n." + idProperty
                + " AS __src, " + tree + " AS " + COLUMN;
    }
}
