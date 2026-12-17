package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.ArrayList;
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
 * Execution within one transaction: while {@link #existenceQuery()} returns a statement, run it and pass the
 * keys of the nodes it found to {@link #markExisting(Set)} (one round trip per level of new related nodes,
 * usually one in all); then run {@link #writes()} in order. The writes are packed into as few statements as
 * possible: typically one for a single entity with all its relationships. If the transaction is retried,
 * {@link #restart()} the plan first.
 *
 * <p>
 * Concurrent saves are serializable as far as the database allows it with the unique constraint on the id:
 * <ul>
 * <li>{@link #existenceQuery()} creates the missing related nodes ({@code MERGE}) instead of only looking for
 * them, so two transactions cannot both take a node for new; the second waits for the first and then finds
 * it. It locks the related nodes that exist, so they cannot be deleted before they are linked (the link
 * would silently be missing).</li>
 * <li>The roots are written first, which locks them: a concurrent save of the same root waits before it reads
 * the edges it reconciles.</li>
 * </ul>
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
    public record Statement(String cypher, Map<String, Object> parameters, long expectedCount,
            boolean missingIsConflict) {
    }

    /**
     * Column of {@link #existenceQuery()}: whether a node it found still exists once locked. If not, a
     * concurrent transaction deleted it meanwhile: a conflict, the transaction must be retried.
     */
    public static final String PRESENT = "present";

    /** Marks the nodes {@link #existenceQuery()} created, within its statement only. */
    static final String CREATED_MARKER = "`__ogm_created`";

    /** Rows per UNWIND part; larger batches are split into several parts. */
    static final int MAX_ROWS_PER_STATEMENT = 1000;

    /** Rows packed into one statement (of several UNWIND parts) at most. */
    static final int MAX_ROWS_PER_PACKED_STATEMENT = 5000;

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
    /** Related nodes seen so far (whether existing or not); the first instance seen of a node wins. */
    private final Map<String, NodeRef> seen = new LinkedHashMap<>();
    /** Related nodes whose existence is not checked yet. */
    private List<NodeRef> frontier = List.of();
    /** Related nodes that do not exist: created, with their relationships added. */
    private final List<NodeRef> created = new ArrayList<>();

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
        plan.restart();
        return plan;
    }

    /**
     * Forgets what the database told so far ({@link #markExisting(Set)}): call at the start of every attempt
     * of the transaction, as a retried one must check the database again. Validation (missing ids) happens
     * when the plan is made, before any transaction.
     */
    public void restart() {
        seen.clear();
        created.clear();
        frontier = withRelationships ? unseenTargets(roots.values()) : List.of();
    }

    /**
     * The not yet seen targets of the relationships of the given nodes. Only roots and created nodes are
     * expanded: whatever lies behind an existing node is not touched, so it is not created either (it would
     * end up unconnected).
     */
    private List<NodeRef> unseenTargets(Iterable<NodeRef> sources) {
        List<NodeRef> targets = new ArrayList<>();
        for (NodeRef source : sources) {
            for (RelationshipData rel : relationships(source)) {
                NodeRef ref = nodeRef(rel.getTarget());
                String key = ref.key();
                if (!roots.containsKey(key) && !seen.containsKey(key)) {
                    seen.put(key, ref);
                    targets.add(ref);
                }
            }
        }
        return targets;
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
     * The query creating the related nodes not checked yet that do not exist, and returning, in columns
     * {@code label} and {@code id}, those that did (one part per label); {@code null} once all are known.
     * <p>
     * It creates rather than reads: with the unique constraint on the id, {@code MERGE} locks the id, so a
     * node a concurrent transaction is creating is waited for and found, never taken for new by both. Whether
     * {@code MERGE} created a node is told by a marker property, set on creation and removed again in the same
     * statement. Setting and removing it on every node also write-locks the existing ones until the transaction
     * ends (neither {@code MERGE} finding a node nor removing an absent property does), so a concurrent delete
     * waits instead of removing a node between this query and its linking. A delete that held the lock already
     * is waited for, after which the locked node may be gone without Neo4j reporting it: hence the
     * {@link #PRESENT} column, read again after locking.
     */
    public Statement existenceQuery() {
        if (frontier.isEmpty()) {
            return null;
        }
        Map<String, List<Map<String, Object>>> rowsByLabel = new LinkedHashMap<>();
        Map<String, String> idPropertyByLabel = new HashMap<>();
        for (NodeRef ref : frontier) {
            rowsByLabel.computeIfAbsent(ref.label(), l -> new ArrayList<>()).add(ref.data().getProperties());
            idPropertyByLabel.put(ref.label(), ref.idProperty());
        }
        StringBuilder cypher = new StringBuilder();
        Map<String, Object> parameters = new HashMap<>();
        rowsByLabel.forEach((label, rows) -> {
            String parameter = "rows" + parameters.size();
            String idProperty = idPropertyByLabel.get(label);
            if (!cypher.isEmpty()) {
                cypher.append(" UNION ALL ");
            }
            cypher.append("UNWIND $").append(parameter).append(" AS props MERGE (n:").append(label).append(" {")
                    .append(idProperty).append(": props.").append(idProperty).append("}) ON CREATE SET n += props, n.")
                    .append(CREATED_MARKER).append(" = true WITH n, props, n.").append(CREATED_MARKER)
                    .append(" IS NOT NULL AS created SET n.").append(CREATED_MARKER).append(" = true REMOVE n.")
                    .append(CREATED_MARKER)
                    .append(" WITH props, created WHERE NOT created OPTIONAL MATCH (still:").append(label)
                    .append(" {").append(idProperty).append(": props.").append(idProperty).append("}) RETURN '")
                    .append(label).append("' AS label, props.").append(idProperty).append(" AS id, still IS NOT NULL AS ")
                    .append(PRESENT);
            parameters.put(parameter, rows);
        });
        return new Statement(cypher.toString(), parameters, -1, false);
    }

    /**
     * Records the result of {@link #existenceQuery()}: the related nodes it did not find were created by it;
     * their relationships are added, and their own related nodes are checked next.
     *
     * @param existing keys ({@link #existingKey(String, Object)}) of the nodes the query found
     */
    public void markExisting(Set<String> existing) {
        List<NodeRef> newlyCreated = new ArrayList<>();
        for (NodeRef ref : frontier) {
            if (!existing.contains(ref.key())) {
                newlyCreated.add(ref);
            }
        }
        created.addAll(newlyCreated);
        frontier = unseenTargets(newlyCreated);
    }

    /**
     * Key of an existing node as reported by {@link #existenceQuery()}, for the set passed to
     * {@link #markExisting(Set)}.
     */
    public static String existingKey(String label, Object id) {
        return NodeRef.key(label, id);
    }

    /**
     * The write statements, in execution order. Call after {@link #existenceQuery()} returned {@code null}.
     */
    public List<Statement> writes() {
        if (!frontier.isEmpty()) {
            throw new IllegalStateException("existence of related nodes not checked yet");
        }
        List<Part> parts = new ArrayList<>();
        // First, as writing a node locks it: a concurrent save of the same root waits here, before its edges
        // are read for reconciliation. (The related nodes to create exist already, see existenceQuery.)
        writeRoots(parts);

        if (withRelationships) {
            // Roots: their edges are reconciled with the fields (new roots have none to delete).
            // Created related nodes: edges are added.
            Map<EdgeGroup, Map<Object, Set<Object>>> diff = new LinkedHashMap<>();
            Map<EdgeGroup, Map<Object, Set<Object>>> additions = new LinkedHashMap<>();
            for (NodeRef root : roots.values()) {
                collectEdges(root, diff, true);
            }
            for (NodeRef node : created) {
                collectEdges(node, additions, false);
            }
            boolean reconcile = mode != Mode.CREATE;
            diff.forEach((group, rows) -> parts.addAll(edgeParts(group, rows, reconcile)));
            additions.forEach((group, rows) -> parts.addAll(edgeParts(group, rows, false)));
        }
        if (mode != Mode.CREATE) {
            // Last, as a counting part ends its statement: the number of roots, which must all exist (else
            // the transaction is rolled back, edges written before included). Updated roots must exist
            // before; merged ones are gone only if a concurrent delete held them when they were written (a
            // write that waited for a delete is not reported failed by Neo4j): a conflict.
            countRoots(parts);
        }
        return pack(parts);
    }

    /**
     * One {@code UNWIND $rows AS ...} part of a statement. A counting part returns the {@code count} of the
     * rows it matched, which must equal the number of its rows; it ends its statement.
     */
    private record Part(String cypher, List<?> rows, String countExpression) {
    }

    /**
     * Joins consecutive parts into statements of at most {@link #MAX_ROWS_PER_PACKED_STATEMENT} rows. Parts
     * are separated by {@code WITH count(*) AS ...}: an aggregation without grouping key always yields one
     * row, so every part runs exactly once, also when the one before matched nothing.
     */
    private List<Statement> pack(List<Part> parts) {
        List<Statement> statements = new ArrayList<>();
        int i = 0;
        while (i < parts.size()) {
            StringBuilder cypher = new StringBuilder();
            Map<String, Object> parameters = new HashMap<>();
            long expected = -1;
            int rows = 0;
            int index = 0;
            while (i < parts.size() && expected < 0
                    && (index == 0 || rows + parts.get(i).rows().size() <= MAX_ROWS_PER_PACKED_STATEMENT)) {
                Part part = parts.get(i++);
                String parameter = "rows" + index;
                if (index > 0) {
                    cypher.append(" WITH count(*) AS __part").append(index).append(' ');
                }
                cypher.append(part.cypher().replace("$rows", "$" + parameter));
                parameters.put(parameter, part.rows());
                if (part.countExpression() != null) {
                    cypher.append(" RETURN count(").append(part.countExpression()).append(") AS count");
                    expected = part.rows().size();
                }
                rows += part.rows().size();
                index++;
            }
            statements.add(new Statement(cypher.toString(), parameters, expected, mode == Mode.MERGE));
        }
        return statements;
    }

    private void writeRoots(List<Part> parts) {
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
            case CREATE -> "UNWIND $rows AS props CREATE (n:" + label + ") SET n = props";
            case UPDATE -> "UNWIND $rows AS props MATCH (n:" + label + " {" + idProperty + ": props." + idProperty
                    + "}) SET n += props";
            case MERGE -> "UNWIND $rows AS props MERGE (n:" + label + " {" + idProperty + ": props." + idProperty
                    + "}) SET n += props";
        };
        for (List<Map<String, Object>> chunk : chunks(batch)) {
            parts.add(new Part(cypher, chunk, null));
        }
    }

    private void countRoots(List<Part> parts) {
        List<Object> ids = new ArrayList<>(roots.size());
        String label = null;
        String idProperty = null;
        for (NodeRef root : roots.values()) {
            ids.add(root.id());
            label = root.label();
            idProperty = root.idProperty();
        }
        if (!ids.isEmpty()) {
            // one part with all ids: a statement has one count
            parts.add(new Part("UNWIND $rows AS id MATCH (n:" + label + " {" + idProperty + ": id})", ids, "n"));
        }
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

    /**
     * The parts writing the edges of one group: missing edges are merged; with {@code reconcile}, edges to
     * targets not in the row are deleted first (also for rows with no targets at all).
     */
    private static List<Part> edgeParts(EdgeGroup g, Map<Object, Set<Object>> rows, boolean reconcile) {
        String merge = switch (g.direction()) {
            case OUTGOING -> "MERGE (a)-[:" + g.type() + "]->(b)";
            case INCOMING -> "MERGE (a)<-[:" + g.type() + "]-(b)";
            case UNDIRECTED -> "MERGE (a)-[:" + g.type() + "]-(b)";
            case BOTH -> "MERGE (a)-[:" + g.type() + "]->(b) MERGE (a)<-[:" + g.type() + "]-(b)";
        };
        String source = "UNWIND $rows AS row MATCH (a:" + g.sourceLabel() + " {" + g.sourceIdProperty()
                + ": row.from}) ";
        String link = "UNWIND row.to AS toId MATCH (b:" + g.targetLabel() + " {" + g.targetIdProperty()
                + ": toId}) " + merge;
        String cypher;
        if (reconcile) {
            String pattern = switch (g.direction()) {
                case OUTGOING -> "-[r:" + g.type() + "]->";
                case INCOMING -> "<-[r:" + g.type() + "]-";
                case UNDIRECTED, BOTH -> "-[r:" + g.type() + "]-";
            };
            cypher = source + "OPTIONAL MATCH (a)" + pattern + "(old:" + g.targetLabel() + ") WHERE NOT old."
                    + g.targetIdProperty() + " IN row.to DELETE r WITH DISTINCT a, row " + link;
        } else {
            cypher = source + link;
        }
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        rows.forEach((from, to) -> {
            if (reconcile || !to.isEmpty()) {
                list.add(Map.of("from", from, "to", List.copyOf(to)));
            }
        });
        List<Part> parts = new ArrayList<>();
        for (List<Map<String, Object>> chunk : chunks(list)) {
            parts.add(new Part(cypher, chunk, null));
        }
        return parts;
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
