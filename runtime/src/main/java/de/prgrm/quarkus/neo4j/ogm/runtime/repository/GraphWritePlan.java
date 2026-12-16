package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapperRegistry;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityWithRelations;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationshipData;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.CypherIdentifier;

/**
 * The statements that persist one or more entities (the roots) together with their relationships, shared by
 * the blocking and the reactive repository. All statements are batched with {@code UNWIND}: their number
 * depends on the number of labels and relationship types involved, not on the number of nodes or edges.
 *
 * <p>
 * Semantics:
 * <ul>
 * <li>Roots are written with all their properties: {@link Mode#CREATE created}, {@link Mode#UPDATE updated}
 * (they must exist) or {@link Mode#MERGE merged}.</li>
 * <li>Related entities reachable from the roots that already exist are <em>only linked</em>: neither their
 * properties nor their relationships are touched, so a stub carrying only the id, or a partially loaded
 * neighbour, can never overwrite data. Changes to a related entity are saved through its own repository.</li>
 * <li>Related entities that do not exist yet are created with their properties, and their relationships are
 * added, recursively.</li>
 * <li>For each declared (loaded or set) relationship of a root, edges to targets no longer in the field are
 * deleted and missing edges are created; unchanged edges are left alone.</li>
 * </ul>
 *
 * <p>
 * Execution is in two phases within one transaction: {@link #existenceQueries()} finds which related nodes
 * exist, then {@link #writes(Set)} returns the write statements in order.
 */
public final class GraphWritePlan {

    /** How the roots are written. */
    public enum Mode {
        CREATE,
        UPDATE,
        MERGE
    }

    /**
     * A statement to run. If {@code expectedCount} is not negative, the statement returns one row with a
     * column {@code count} that must equal it (used to detect missing nodes on update).
     */
    public record Statement(String cypher, Map<String, Object> parameters, long expectedCount) {
    }

    /** Rows per UNWIND statement; larger batches are split into several statements. */
    static final int MAX_ROWS_PER_STATEMENT = 1000;

    private record NodeRef(String label, String idProperty, Object id, EntityWithRelations data) {
        String key() {
            return key(label, id);
        }

        static String key(String label, Object id) {
            return label + ":" + RelationBatch.key(id);
        }
    }

    private record EdgeGroup(String sourceLabel, String sourceIdProperty, String type, Direction direction,
            String targetLabel, String targetIdProperty) {
    }

    private final Mode mode;
    private final boolean withRelationships;
    private final EntityMapperRegistry mappers;
    private final Map<String, NodeRef> roots = new LinkedHashMap<>();
    private final Map<String, NodeRef> related = new LinkedHashMap<>();

    private GraphWritePlan(Mode mode, boolean withRelationships, EntityMapperRegistry mappers) {
        this.mode = mode;
        this.withRelationships = withRelationships;
        this.mappers = mappers;
    }

    /**
     * Plans writing the given roots, all of the same entity type.
     *
     * @param mode how the roots are written
     * @param withRelationships whether relationships (and related entities) are written
     * @param rootLabel the label of the roots
     * @param rootIdProperty the id property of the roots
     * @param rootsData the roots, as returned by {@code EntityMapper#toDb}
     * @param mappers the mappers, to resolve labels and id properties of related entities
     */
    public static GraphWritePlan of(Mode mode, boolean withRelationships, String rootLabel, String rootIdProperty,
            List<EntityWithRelations> rootsData, EntityMapperRegistry mappers) {
        GraphWritePlan plan = new GraphWritePlan(mode, withRelationships, mappers);
        CypherIdentifier.requireValidIdentifier(rootLabel);
        CypherIdentifier.requireValidProperty(rootIdProperty);
        for (EntityWithRelations data : rootsData) {
            Object id = data.getProperties().get(rootIdProperty);
            if (id == null) {
                throw new IllegalArgumentException(data.getEntityType().getSimpleName()
                        + ": the @NodeId must be set (or generated with @GeneratedValue) before it can be saved");
            }
            NodeRef ref = new NodeRef(rootLabel, rootIdProperty, id, data);
            plan.roots.putIfAbsent(ref.key(), ref);
        }
        if (withRelationships) {
            plan.collectRelated();
        }
        return plan;
    }

    /** Breadth-first over the relationships of the roots; the first instance seen of a node wins. */
    private void collectRelated() {
        Deque<NodeRef> queue = new ArrayDeque<>(roots.values());
        while (!queue.isEmpty()) {
            NodeRef source = queue.poll();
            for (RelationshipData rel : relationships(source)) {
                EntityWithRelations target = rel.getTarget();
                NodeRef ref = nodeRef(target);
                String key = ref.key();
                if (!roots.containsKey(key) && !related.containsKey(key)) {
                    related.put(key, ref);
                    queue.add(ref);
                }
            }
        }
    }

    /** The persistable relationships of a node that point to an entity. */
    private static List<RelationshipData> relationships(NodeRef node) {
        List<RelationshipData> all = node.data().getRelationships();
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        List<RelationshipData> result = new ArrayList<>(all.size());
        for (RelationshipData rel : all) {
            if (rel != null && rel.getMode() != RelationshipMode.FETCH_ONLY && rel.getTarget() != null) {
                result.add(rel);
            }
        }
        return result;
    }

    private NodeRef nodeRef(EntityWithRelations data) {
        EntityMapper<?> mapper = mappers.get(data.getEntityType());
        String label = CypherIdentifier.requireValidIdentifier(mapper.getNodeLabel());
        String idProperty = CypherIdentifier.requireValidProperty(mapper.getNodeIdPropertyName());
        Object id = data.getProperties().get(idProperty);
        if (id == null) {
            throw new IllegalStateException("Related " + data.getEntityType().getSimpleName()
                    + " has no id: set its @NodeId (or generate it with @GeneratedValue) before saving");
        }
        return new NodeRef(label, idProperty, id, data);
    }

    /**
     * Queries returning, in a column {@code id}, the ids of the related nodes that already exist. Empty if
     * nothing is related.
     */
    public List<Statement> existenceQueries() {
        Map<String, List<Object>> idsByLabel = new LinkedHashMap<>();
        Map<String, String> idPropertyByLabel = new HashMap<>();
        for (NodeRef ref : related.values()) {
            idsByLabel.computeIfAbsent(ref.label(), l -> new ArrayList<>()).add(ref.id());
            idPropertyByLabel.put(ref.label(), ref.idProperty());
        }
        List<Statement> statements = new ArrayList<>();
        idsByLabel.forEach((label, ids) -> {
            String cypher = "UNWIND $ids AS id MATCH (n:" + label + " {" + idPropertyByLabel.get(label)
                    + ": id}) RETURN '" + label + "' AS label, id";
            for (List<Object> chunk : chunks(ids)) {
                statements.add(new Statement(cypher, Map.of("ids", chunk), -1));
            }
        });
        return statements;
    }

    /**
     * Key of an existing node as reported by {@link #existenceQueries()}, for the set passed to
     * {@link #writes(Set)}.
     */
    public static String existingKey(String label, Object id) {
        return NodeRef.key(label, id);
    }

    /**
     * The write statements, in execution order.
     *
     * @param existingRelated keys ({@link #existingKey(String, Object)}) of the related nodes that exist
     */
    public List<Statement> writes(Set<String> existingRelated) {
        List<Statement> statements = new ArrayList<>();
        writeRoots(statements);

        List<NodeRef> created = createdRelated(existingRelated);
        writeCreatedRelated(created, statements);

        if (withRelationships) {
            // Roots: their edges are reconciled with the fields. Created related nodes: edges are added.
            Map<EdgeGroup, Map<Object, Set<Object>>> diff = new LinkedHashMap<>();
            Map<EdgeGroup, Map<Object, Set<Object>>> additions = new LinkedHashMap<>();
            for (NodeRef root : roots.values()) {
                collectEdges(root, diff, true);
            }
            for (NodeRef node : created) {
                collectEdges(node, additions, false);
            }
            diff.forEach((group, rows) -> statements.addAll(deleteStatements(group, rows)));
            diff.forEach((group, rows) -> statements.addAll(mergeStatements(group, rows)));
            additions.forEach((group, rows) -> statements.addAll(mergeStatements(group, rows)));
        }
        return statements;
    }

    /**
     * The related nodes to create: those that do not exist and are reachable from a root through roots and
     * other created nodes only. Whatever lies behind an existing node is not touched, so it is not created
     * either (it would end up unconnected).
     */
    private List<NodeRef> createdRelated(Set<String> existingRelated) {
        Map<String, NodeRef> created = new LinkedHashMap<>();
        Deque<NodeRef> queue = new ArrayDeque<>(roots.values());
        while (!queue.isEmpty()) {
            for (RelationshipData rel : relationships(queue.poll())) {
                NodeRef target = nodeRef(rel.getTarget());
                String key = target.key();
                if (!roots.containsKey(key) && !existingRelated.contains(key) && !created.containsKey(key)) {
                    created.put(key, target);
                    queue.add(target);
                }
            }
        }
        return new ArrayList<>(created.values());
    }

    private void writeRoots(List<Statement> statements) {
        List<Map<String, Object>> batch = new ArrayList<>(roots.size());
        String label = null;
        String idProperty = null;
        for (NodeRef root : roots.values()) {
            batch.add(root.data().getProperties());
            label = root.label();
            idProperty = root.idProperty();
        }
        if (batch.isEmpty()) {
            return;
        }
        String cypher = switch (mode) {
            case CREATE -> "UNWIND $batch AS props CREATE (n:" + label + ") SET n = props";
            case UPDATE -> "UNWIND $batch AS props MATCH (n:" + label + " {" + idProperty + ": props." + idProperty
                    + "}) SET n += props RETURN count(n) AS count";
            case MERGE -> "UNWIND $batch AS props MERGE (n:" + label + " {" + idProperty + ": props." + idProperty
                    + "}) SET n += props";
        };
        for (List<Map<String, Object>> chunk : chunks(batch)) {
            statements.add(new Statement(cypher, Map.of("batch", chunk), mode == Mode.UPDATE ? chunk.size() : -1));
        }
    }

    private static void writeCreatedRelated(List<NodeRef> created, List<Statement> statements) {
        Map<String, List<Map<String, Object>>> byLabel = new LinkedHashMap<>();
        Map<String, String> idPropertyByLabel = new HashMap<>();
        for (NodeRef ref : created) {
            byLabel.computeIfAbsent(ref.label(), l -> new ArrayList<>()).add(ref.data().getProperties());
            idPropertyByLabel.put(ref.label(), ref.idProperty());
        }
        byLabel.forEach((label, batch) -> {
            String idProperty = idPropertyByLabel.get(label);
            // MERGE, not CREATE: a node created concurrently since the existence check is linked, not duplicated
            String cypher = "UNWIND $batch AS props MERGE (n:" + label + " {" + idProperty + ": props." + idProperty
                    + "}) ON CREATE SET n += props";
            for (List<Map<String, Object>> chunk : chunks(batch)) {
                statements.add(new Statement(cypher, Map.of("batch", chunk), -1));
            }
        });
    }

    private void collectEdges(NodeRef source, Map<EdgeGroup, Map<Object, Set<Object>>> groups, boolean declareAll) {
        if (declareAll) {
            // Every declared relationship gets a row, also when it is empty now: its edges are then deleted.
            for (String declared : source.data().getPersistableRelationshipKeys()) {
                String[] parts = declared.split("\\|", 3);
                String targetLabel = CypherIdentifier.requireValidIdentifier(parts[2]);
                EntityMapper<?> targetMapper = mappers.findByLabel(targetLabel);
                if (targetMapper == null) {
                    continue;
                }
                EdgeGroup group = new EdgeGroup(source.label(), source.idProperty(),
                        CypherIdentifier.requireValidIdentifier(parts[0]), Direction.valueOf(parts[1]), targetLabel,
                        CypherIdentifier.requireValidProperty(targetMapper.getNodeIdPropertyName()));
                groups.computeIfAbsent(group, g -> new LinkedHashMap<>())
                        .computeIfAbsent(source.id(), id -> new LinkedHashSet<>());
            }
        }
        for (RelationshipData rel : relationships(source)) {
            NodeRef target = nodeRef(rel.getTarget());
            EdgeGroup group = new EdgeGroup(source.label(), source.idProperty(),
                    CypherIdentifier.requireValidIdentifier(rel.getType()), rel.getDirection(), target.label(),
                    target.idProperty());
            groups.computeIfAbsent(group, g -> new LinkedHashMap<>())
                    .computeIfAbsent(source.id(), id -> new LinkedHashSet<>())
                    .add(target.id());
        }
    }

    private static List<Statement> deleteStatements(EdgeGroup g, Map<Object, Set<Object>> rows) {
        String pattern = switch (g.direction()) {
            case OUTGOING -> "-[r:" + g.type() + "]->";
            case INCOMING -> "<-[r:" + g.type() + "]-";
            case UNDIRECTED, BOTH -> "-[r:" + g.type() + "]-";
        };
        String cypher = "UNWIND $rows AS row MATCH (a:" + g.sourceLabel() + " {" + g.sourceIdProperty() + ": row.from})"
                + pattern + "(b:" + g.targetLabel() + ") WHERE NOT b." + g.targetIdProperty() + " IN row.to DELETE r";
        return rowStatements(cypher, rows);
    }

    private static List<Statement> mergeStatements(EdgeGroup g, Map<Object, Set<Object>> rows) {
        String merge = switch (g.direction()) {
            case OUTGOING -> "MERGE (a)-[:" + g.type() + "]->(b)";
            case INCOMING -> "MERGE (a)<-[:" + g.type() + "]-(b)";
            case UNDIRECTED -> "MERGE (a)-[:" + g.type() + "]-(b)";
            case BOTH -> "MERGE (a)-[:" + g.type() + "]->(b) MERGE (a)<-[:" + g.type() + "]-(b)";
        };
        Map<Object, Set<Object>> nonEmpty = new LinkedHashMap<>();
        rows.forEach((from, to) -> {
            if (!to.isEmpty()) {
                nonEmpty.put(from, to);
            }
        });
        String cypher = "UNWIND $rows AS row MATCH (a:" + g.sourceLabel() + " {" + g.sourceIdProperty() + ": row.from}) "
                + "UNWIND row.to AS toId MATCH (b:" + g.targetLabel() + " {" + g.targetIdProperty() + ": toId}) "
                + merge;
        return rowStatements(cypher, nonEmpty);
    }

    private static List<Statement> rowStatements(String cypher, Map<Object, Set<Object>> rows) {
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        rows.forEach((from, to) -> list.add(Map.of("from", from, "to", List.copyOf(to))));
        List<Statement> statements = new ArrayList<>();
        for (List<Map<String, Object>> chunk : chunks(list)) {
            statements.add(new Statement(cypher, Map.of("rows", chunk), -1));
        }
        return statements;
    }

    private static <E> List<List<E>> chunks(List<E> items) {
        if (items.size() <= MAX_ROWS_PER_STATEMENT) {
            return items.isEmpty() ? List.of() : List.of(items);
        }
        List<List<E>> chunks = new ArrayList<>();
        for (int i = 0; i < items.size(); i += MAX_ROWS_PER_STATEMENT) {
            chunks.add(items.subList(i, Math.min(i + MAX_ROWS_PER_STATEMENT, items.size())));
        }
        return chunks;
    }
}
