package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

import org.neo4j.driver.*;
import org.neo4j.driver.Record;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityWithRelations;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationLoader;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.ToDbCycleGuard;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.Neo4jExceptionTranslator;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.NotFoundRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.CypherIdentifier;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Paged;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.Neo4jSessions;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.TransactionManager;

public abstract class Repository<T> {

    protected final Driver driver;
    protected final String label;
    protected final EntityMapper<T> entityMapper;
    protected final RepositoryRegistry registry;
    protected final RelationLoader<T> relationLoader;
    protected final RelationVisitor relationVisitor;
    protected final TransactionManager txManager;

    /**
     * No-args constructor for CDI proxy generation only.
     * Do not use directly - use the constructor with dependencies.
     */
    protected Repository() {
        this.driver = null;
        this.label = null;
        this.entityMapper = null;
        this.registry = null;
        this.relationLoader = null;
        this.relationVisitor = null;
        this.txManager = null;
    }

    public Repository(Driver driver, String label, EntityMapper<T> entityMapper, RepositoryRegistry registry,
            TransactionManager txManager) {
        this.driver = driver;
        this.label = CypherIdentifier.requireValidIdentifier(label);
        this.entityMapper = entityMapper;
        this.registry = registry;
        this.relationLoader = null;
        this.relationVisitor = null;
        this.txManager = txManager;
    }

    public Repository(Driver driver, String label, EntityMapper<T> entityMapper, RepositoryRegistry registry,
            RelationVisitor relationVisitor, TransactionManager txManager) {
        this.driver = driver;
        this.label = CypherIdentifier.requireValidIdentifier(label);
        this.entityMapper = entityMapper;
        this.registry = registry;
        this.relationLoader = null;
        this.relationVisitor = relationVisitor;
        this.txManager = txManager;
    }

    public Repository(Driver driver, String label, EntityMapper<T> entityMapper, RepositoryRegistry registry,
            RelationLoader<T> relationLoader, RelationVisitor relationVisitor, TransactionManager txManager) {
        this.driver = driver;
        this.label = CypherIdentifier.requireValidIdentifier(label);
        this.entityMapper = entityMapper;
        this.registry = registry;
        this.relationLoader = relationLoader;
        this.relationVisitor = relationVisitor;
        this.txManager = txManager;
    }

    protected abstract Class<T> getEntityType();

    public RelationLoader<T> getRelationLoader() {
        return relationLoader;
    }

    // ========================= Transaction Helpers =========================

    /*
     * Outside a @Transactional method every operation runs as a managed transaction
     * (Session#executeRead / #executeWrite):
     * - reads are sent with access mode READ, so a cluster can route them to followers/read replicas;
     * - transient failures (leader switch, deadlock, lost connection) are retried by the driver.
     * The work may therefore run more than once. It must only depend on its transaction; the per-operation
     * traversal state is reset at the start of every attempt (see beginAttempt). Exceptions are translated
     * outside the callback, otherwise the driver could no longer recognise retryable errors.
     *
     * Inside a @Transactional method the work joins the surrounding transaction and is not retried:
     * retrying is only safe for the whole method, which the interceptor does not do.
     */

    private <R> R inWriteTx(Function<SimpleQueryRunner, R> work) {
        try {
            if (txManager != null && txManager.isTransactionActive()) {
                return work.apply(txManager.getOrCreateTransaction());
            }
            try (Session session = driver.session(Neo4jSessions.write(driver))) {
                return session.executeWrite(tx -> {
                    beginAttempt();
                    try {
                        return work.apply(tx);
                    } catch (RuntimeException e) {
                        throw Neo4jExceptionTranslator.retryableOnConflict(e);
                    }
                });
            }
        } catch (Exception e) {
            throw Neo4jExceptionTranslator.translate(e, "write-tx");
        }
    }

    private void inWriteTxVoid(Consumer<SimpleQueryRunner> work) {
        inWriteTx(tx -> {
            work.accept(tx);
            return null;
        });
    }

    private <R> R inReadTx(Function<SimpleQueryRunner, R> work) {
        try {
            if (txManager != null && txManager.isTransactionActive()) {
                return work.apply(txManager.getOrCreateTransaction());
            }
            try (Session session = driver.session(Neo4jSessions.read(driver))) {
                return session.executeRead(tx -> {
                    beginAttempt();
                    try {
                        return work.apply(tx);
                    } catch (RuntimeException e) {
                        throw Neo4jExceptionTranslator.retryableOnConflict(e);
                    }
                });
            }
        } catch (Exception e) {
            throw Neo4jExceptionTranslator.translate(e, "read-tx");
        }
    }

    /**
     * Resets the traversal state (visited and persisted entities) before an attempt of a managed
     * transaction. A retried attempt must not see the state of the failed one: relationships would be
     * skipped as "already loaded" or "already persisted".
     */
    private void beginAttempt() {
        if (relationVisitor != null) {
            relationVisitor.reset();
        }
    }

    // ========================= Helper Methods =========================

    /**
     * Converts an ID object to a value suitable for Neo4j queries.
     * All ID types (UUID, String, Long, etc.) are converted via toString().
     *
     * @param id the ID object
     * @return the ID as a string representation
     * @deprecated stringifies numeric ids, which then no longer match; use {@link #convertId(Object)}
     */
    @Deprecated(since = "1.0.11", forRemoval = true)
    protected String convertIdToString(Object id) {
        if (id == null) {
            return null;
        }
        return id.toString();
    }

    /**
     * Converts an ID object to the value stored in Neo4j: UUIDs are stored as strings, every other
     * type (String, Long, Integer, ...) is passed through unchanged so that numeric ids still match.
     *
     * @param id the ID object
     * @return the ID as stored in the database
     */
    protected Object convertId(Object id) {
        if (id instanceof UUID uuid) {
            return uuid.toString();
        }
        return id;
    }

    /**
     * The validated property name of this entity's {@code @NodeId}.
     */
    protected String idProperty() {
        return CypherIdentifier.requireValidProperty(entityMapper.getNodeIdPropertyName());
    }

    // ========================= Core Repository Methods =========================

    public T findById(Object id) {
        try {
            return inReadTx(tx -> {
                List<T> entities = readWithRelations(tx,
                        "MATCH (n:" + label + " {" + idProperty() + ": $id}) " + returnNodes(),
                        Values.parameters("id", convertId(id)));
                if (entities.isEmpty()) {
                    throw new NotFoundRepositoryException(
                            getEntityType().getSimpleName() + " not found");
                }
                return entities.getFirst();
            });
        } finally {
            resetVisitor();
        }
    }

    public Optional<T> findByIdOptional(Object id) {
        try {
            return inReadTx(tx -> readWithRelations(tx,
                    "MATCH (n:" + label + " {" + idProperty() + ": $id}) " + returnNodes(),
                    Values.parameters("id", convertId(id))).stream().findFirst());
        } finally {
            resetVisitor();
        }
    }

    public List<T> findAll() {
        try {
            return inReadTx(tx -> readWithRelations(tx, "MATCH (n:" + label + ") " + returnNodes(), Values.EmptyMap));
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public List<T> findAll(Pageable pageable, Sortable sortable) {
        // validated before the transaction, so invalid arguments are reported as they are
        // the page first, then the relationships of its entities only
        String cypher = "MATCH (n:" + label + ") WITH n " + sortClause(sortable) + " SKIP $skip LIMIT $limit "
                + returnNodes();
        Map<String, Object> parameters = PagedCypher.pageParameters(Map.of(), pageable);
        try {
            return inReadTx(tx -> readWithRelations(tx, cypher, Values.value(parameters)));
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public Paged<T> findAllPaged(Pageable pageable, Sortable sortable) {
        return paged(
                PagedCypher.of("MATCH (n:" + label + ")", null, Map.of(), pageable, sortable, entityMapper.getPropertyNames()),
                pageable);
    }

    public long count() {
        try {
            return inReadTx(tx -> {
                var result = tx.run("MATCH (n:" + label + ") RETURN count(n) AS count");
                return result.hasNext() ? result.next().get("count").asLong() : 0L;
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    /**
     * Creates the entity and its relationships in one transaction. Related entities that already exist are
     * only linked (see {@link GraphWritePlan}).
     *
     * @return the given entity, with its generated id set
     */
    public T create(T entity) {
        return save(GraphWritePlan.Mode.CREATE, true, List.of(requireEntity(entity))).getFirst();
    }

    /**
     * Batch create multiple entities in a single transaction. Relationships are NOT persisted - use
     * {@link #createAll(List)} for that.
     *
     * @param entities the entities to create
     * @return the given entities, with their generated ids set
     */
    public List<T> createAllBatch(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return List.of();
        }
        return save(GraphWritePlan.Mode.CREATE, false, entities);
    }

    /**
     * Creates multiple entities with their relationships in one transaction, with batched statements.
     *
     * @param entities the entities to create
     * @return the given entities, with their generated ids set
     */
    public List<T> createAll(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return List.of();
        }
        return save(GraphWritePlan.Mode.CREATE, true, entities);
    }

    /**
     * Deletes the entities with the given ids, with their relationships, in one transaction.
     *
     * @param ids the IDs of entities to delete
     */
    public void deleteAllByIds(List<Object> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }

        try {
            List<Object> idValues = ids.stream()
                    .filter(id -> id != null)
                    .map(this::convertId)
                    .toList();

            // MERGE, not MATCH: it locks every id until the transaction ends, also one that does not exist (whose
            // node it creates and the same statement deletes again, invisible to others). Otherwise a concurrent
            // transaction creating several of the nodes could be seen half: the ids are looked up one by one.
            String cypher = "UNWIND $ids AS id MERGE (n:" + label + " {" + idProperty() + ": id}) DETACH DELETE n";
            inWriteTxVoid(tx -> {
                for (List<Object> chunk : RelationBatch.chunks(idValues)) {
                    tx.run(cypher, Values.parameters("ids", chunk)).consume();
                }
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    /**
     * Batch merge multiple entities (create or update by id) in a single transaction. Relationships are NOT
     * persisted.
     *
     * @param entities the entities to merge
     * @return the given entities
     */
    public List<T> mergeAllBatch(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return List.of();
        }
        return save(GraphWritePlan.Mode.MERGE, false, entities);
    }

    /**
     * Updates the entity and reconciles its relationships in one transaction: a property set to
     * {@code null} is removed, edges of a loaded or set relationship field are added and removed to match the
     * field. Related entities that already exist are only linked, not updated.
     *
     * @return the given entity
     * @throws NotFoundRepositoryException if no node with the entity's id exists
     */
    public T update(T entity) {
        requireId(entity);
        return save(GraphWritePlan.Mode.UPDATE, true, List.of(entity)).getFirst();
    }

    /**
     * Creates or updates the entity (by id) and reconciles its relationships, like {@link #update(Object)}.
     *
     * @return the given entity
     */
    public T merge(T entity) {
        requireId(entity);
        return save(GraphWritePlan.Mode.MERGE, true, List.of(entity)).getFirst();
    }

    /** The ORDER BY clause on {@code n}; only mapped properties are accepted. */
    private String sortClause(Sortable sortable) {
        PagedCypher.requireMapped(null, sortable, entityMapper.getPropertyNames());
        return sortable != null ? sortable.toCypher("n") : "";
    }

    private T requireEntity(T entity) {
        if (entity == null) {
            throw new IllegalArgumentException("Entity must not be null");
        }
        return entity;
    }

    private void requireId(T entity) {
        if (entityMapper.getNodeId(requireEntity(entity)) == null) {
            throw new IllegalArgumentException("Entity ID must not be null");
        }
    }

    private List<T> save(GraphWritePlan.Mode mode, boolean withRelationships, List<T> entities) {
        try {
            List<EntityWithRelations> data = new ArrayList<>(entities.size());
            for (T entity : entities) {
                requireEntity(entity);
                data.add(withRelationships ? entityMapper.toDb(entity)
                        : ToDbCycleGuard.propertiesOnly(() -> entityMapper.toDb(entity)));
            }
            // made (and validated) outside the transaction, restarted by every attempt of it
            GraphWritePlan plan = GraphWritePlan.of(mode, withRelationships, label, idProperty(), data,
                    registry.mappers());
            inWriteTxVoid(tx -> {
                plan.restart();
                execute(tx, plan);
            });
            return new ArrayList<>(entities);
        } finally {
            resetVisitor();
        }
    }

    private void execute(SimpleQueryRunner tx, GraphWritePlan plan) {
        for (GraphWritePlan.Statement query = plan.existenceQuery(); query != null; query = plan.existenceQuery()) {
            Set<String> existing = new HashSet<>();
            tx.run(query.cypher(), query.parameters()).forEachRemaining(rec -> {
                if (!rec.get(GraphWritePlan.PRESENT).asBoolean()) {
                    throw Neo4jExceptionTranslator.concurrentConflict("a related node was deleted concurrently");
                }
                existing.add(GraphWritePlan.existingKey(rec.get("label").asString(), rec.get("id").asObject()));
            });
            plan.markExisting(existing);
        }
        for (GraphWritePlan.Statement statement : plan.writes()) {
            var result = tx.run(statement.cypher(), statement.parameters());
            if (statement.expectedCount() >= 0) {
                if (result.single().get("count").asLong() < statement.expectedCount()) {
                    throw missing(statement);
                }
            } else {
                result.consume();
            }
        }
    }

    private RuntimeException missing(GraphWritePlan.Statement statement) {
        return statement.missingIsConflict()
                ? Neo4jExceptionTranslator.concurrentConflict(getEntityType().getSimpleName() + " deleted concurrently")
                : new NotFoundRepositoryException(getEntityType().getSimpleName() + " not found");
    }

    public void delete(T entity) {
        deleteById(entityMapper.getNodeId(entity));
    }

    public void deleteById(Object id) {
        try {
            if (id == null)
                throw new IllegalArgumentException("ID cannot be null");
            inWriteTxVoid(
                    tx -> tx.run("MATCH (n:" + label + " {" + idProperty() + ": $id}) DETACH DELETE n",
                            Values.parameters("id", convertId(id)))
                            .consume());
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public boolean existsById(Object id) {
        try {
            return inReadTx(tx -> {
                var result = tx.run("MATCH (n:" + label + " {" + idProperty() + ": $id}) RETURN count(n) > 0 AS exists",
                        Values.parameters("id", convertId(id)));
                return result.single().get("exists").asBoolean();
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public boolean exists(T entity) {
        return existsById(entityMapper.getNodeId(entity));
    }

    // ========================= Query Methods =========================

    public List<T> query(String cypher) {
        return query(cypher, Map.of());
    }

    public List<T> query(String cypher, Pageable pageable, Sortable sortable) {
        return query(cypher, Map.of(), pageable, sortable);
    }

    public List<T> query(String cypher, Map<String, Object> parameters) {
        try {
            return inReadTx(tx -> {
                List<T> results = tx.run(cypher, Values.value(parameters))
                        .list(rec -> {
                            String alias = resolveAlias(rec);
                            return entityMapper.map(rec, alias);
                        });
                loadRelations(results, tx);
                return results;
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    /**
     * Runs a read query and maps the returned nodes <em>without</em> loading their relationships and
     * without touching the traversal state.
     *
     * @param cypher the query; must return the nodes as its first column
     * @param parameters the query parameters
     * @return the mapped entities, relationships not loaded
     */
    public List<T> queryWithoutRelations(String cypher, Map<String, Object> parameters) {
        return inReadTx(tx -> tx.run(cypher, Values.value(parameters))
                .list(rec -> entityMapper.map(rec, resolveAlias(rec))));
    }

    public List<T> query(String cypher, Map<String, Object> parameters, Pageable pageable, Sortable sortable) {
        Map<String, Object> params = PagedCypher.pageParameters(parameters, pageable);
        String sortClause = sortClause(sortable);
        return query(cypher + " " + sortClause + " SKIP $skip LIMIT $limit", params);
    }

    public Paged<T> queryPaged(String baseCypher, Filter filter, Pageable pageable, Sortable sortable) {
        return queryPaged(baseCypher, filter, Map.of(), pageable, sortable);
    }

    /**
     * One page of the entities bound to {@code n} by the base query, filtered and sorted, with the total count,
     * both read in one transaction.
     *
     * @param baseCypher the base query, binding {@code n} and returning nothing, e.g. {@code MATCH (n:Person)}
     */
    public Paged<T> queryPaged(String baseCypher, Filter filter, Map<String, Object> parameters,
            Pageable pageable, Sortable sortable) {
        return paged(PagedCypher.of(baseCypher, filter, parameters, pageable, sortable, entityMapper.getPropertyNames()),
                pageable);
    }

    public Paged<T> queryPaged(String baseCypher, Map<String, Object> parameters, Pageable pageable, Sortable sortable) {
        return queryPaged(baseCypher, null, parameters, pageable, sortable);
    }

    private Paged<T> paged(PagedCypher query, Pageable pageable) {
        try {
            return inReadTx(tx -> {
                long total = tx.run(query.countQuery(), query.countParameters()).single().get("count").asLong();
                List<T> entities = readWithRelations(tx, query.contentQuery(returnNodes()),
                        Values.value(query.contentParameters()));
                return new Paged<>(entities, total, pageable.page(), pageable.size());
            });
        } finally {
            resetVisitor();
        }
    }

    public T querySingle(String cypher) {
        return querySingle(cypher, Map.of());
    }

    public T querySingle(String cypher, Map<String, Object> parameters) {
        try {
            return inReadTx(tx -> {
                var result = tx.run(cypher, Values.value(parameters));
                if (!result.hasNext())
                    return null;
                Record rec = result.next();
                String alias = resolveAlias(rec);
                T entity = entityMapper.map(rec, alias);
                loadRelations(List.of(entity), tx);
                return entity;
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public Optional<T> querySingleOptional(String cypher) {
        return querySingleOptional(cypher, Map.of());
    }

    public Optional<T> querySingleOptional(String cypher, Map<String, Object> parameters) {
        try {
            return inReadTx(tx -> {
                var result = tx.run(cypher, Values.value(parameters));
                if (!result.hasNext())
                    return Optional.empty();
                Record rec = result.next();
                String alias = resolveAlias(rec);
                T entity = entityMapper.map(rec, alias);
                loadRelations(List.of(entity), tx);
                return Optional.of(entity);
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public void execute(String cypher, Map<String, Object> parameters) {
        inWriteTxVoid(tx -> tx.run(cypher, Values.value(parameters)).consume());
    }

    public T executeReturning(String cypher, Map<String, Object> parameters) {
        try {
            return inWriteTx(tx -> {
                var result = tx.run(cypher, Values.value(parameters));
                if (!result.hasNext())
                    return null;
                Record rec = result.next();
                String alias = resolveAlias(rec);
                T entity = entityMapper.map(rec, alias);
                loadRelations(List.of(entity), tx);
                return entity;
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public List<T> executeQuery(String cypher, Map<String, Object> parameters) {
        try {
            return inWriteTx(tx -> {
                var result = tx.run(cypher, Values.value(parameters));
                List<T> entities = result.list(rec -> {
                    String alias = resolveAlias(rec);
                    return entityMapper.map(rec, alias);
                });
                loadRelations(entities, tx);
                return entities;
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public <R> R queryScalar(String cypher, Function<Record, R> mapper) {
        return queryScalar(cypher, Map.of(), mapper);
    }

    public <R> R queryScalar(String cypher, Map<String, Object> parameters, Function<Record, R> mapper) {
        return inReadTx(tx -> {
            var result = tx.run(cypher, Values.value(parameters));
            if (!result.hasNext()) {
                return null;
            }
            return mapper.apply(result.next());
        });
    }

    public <R> List<R> queryScalarList(String cypher, Map<String, Object> parameters, Function<Record, R> mapper) {
        return inReadTx(tx -> tx.run(cypher, Values.value(parameters)).list(mapper::apply));
    }

    public <R> R executeScalar(String cypher, Map<String, Object> parameters, Function<Record, R> mapper) {
        return inWriteTx(tx -> {
            var result = tx.run(cypher, Values.value(parameters));
            if (!result.hasNext()) {
                return null;
            }
            return mapper.apply(result.next());
        });
    }

    public <R> List<R> executeScalarList(String cypher, Map<String, Object> parameters, Function<Record, R> mapper) {
        return inWriteTx(tx -> tx.run(cypher, Values.value(parameters)).list(mapper::apply));
    }

    // ========================= Relation Loading mit CDI Visitor =========================

    /**
     * Loads the relationships of the given root entities in batches (one query per relationship field
     * and traversal level) inside the given transaction, then applies the post-load converters.
     */
    protected void loadRelations(List<T> entities, SimpleQueryRunner runner) {
        if (entities.isEmpty()) {
            return;
        }
        String tree = relationTree();
        if (tree != null) {
            // one query for the trees of all entities, by id
            Map<Object, Value> trees = new HashMap<>();
            List<Object> ids = new ArrayList<>();
            for (T entity : entities) {
                Object id = entityMapper.getNodeId(entity);
                if (id != null && trees.putIfAbsent(RelationBatch.key(id), Values.NULL) == null) {
                    ids.add(convertId(id));
                }
            }
            String cypher = RelationTree.treesById(label, idProperty(), tree);
            for (List<Object> chunk : RelationBatch.chunks(ids)) {
                runner.run(cypher, Values.parameters("ids", chunk)).forEachRemaining(
                        rec -> trees.put(RelationBatch.key(rec.get("__src").asObject()), rec.get(RelationTree.COLUMN)));
            }
            List<Value> ordered = new ArrayList<>(entities.size());
            for (T entity : entities) {
                Object id = entityMapper.getNodeId(entity);
                ordered.add(id == null ? Values.NULL : trees.getOrDefault(RelationBatch.key(id), Values.NULL));
            }
            RelationTree.load(this, entities, ordered, treeVisit());
            return; // post-load converters included
        }
        if (relationLoader != null && relationVisitor != null) {
            RelationBatch.loadBreadthFirst(this, entities, runner);
            return; // post-load converters included
        }
        for (T entity : entities) {
            entityMapper.applyPostLoadConverters(entity);
        }
    }

    /**
     * Loads the relationships of the given entities level by level (one query per type and traversal depth),
     * also if they could load in one query with the entities (see {@link RelationTree}): both load the same.
     * For comparisons in tests and for diagnostics; the find and query methods choose the faster way.
     *
     * @param entities entities mapped without relationships, e.g. by {@link #queryWithoutRelations}; mutated
     * @return the same entities, with their relationships
     */
    public List<T> loadRelationsLevelByLevel(List<T> entities) {
        if (entities.isEmpty() || relationLoader == null || relationVisitor == null) {
            return entities;
        }
        try {
            inReadTx(tx -> {
                RelationBatch.loadBreadthFirst(this, entities, tx);
                return null;
            });
            return entities;
        } finally {
            resetVisitor();
        }
    }

    /**
     * The relationship tree of {@code n} (see {@link RelationTree}), or {@code null} if the relationships are
     * loaded level by level.
     */
    private String relationTree() {
        return loadsRelationshipsInOneQuery() ? relationLoader.relationTree() : null;
    }

    /**
     * Whether this repository loads relationships in one query with its entities: the model allows it (see
     * {@link RelationLoader#relationTree()}) and {@code quarkus.neo4j-ogm.load-relationships-in-one-query} is
     * not disabled. Otherwise they load level by level, one query per traversal depth.
     */
    public boolean loadsRelationshipsInOneQuery() {
        return relationLoader != null && relationVisitor != null && relationVisitor.loadsRelationshipsInOneQuery()
                && relationLoader.relationTree() != null;
    }

    /** The RETURN clause of a query of the entities bound to {@code n}: with their tree if there is one. */
    private String returnNodes() {
        String tree = relationTree();
        return tree == null ? "RETURN n AS node" : "RETURN n AS node, " + tree + " AS " + RelationTree.COLUMN;
    }

    /**
     * Runs a query of {@link #returnNodes()} and maps the entities with their relationships: from the trees
     * returned with them, otherwise loaded.
     */
    private List<T> readWithRelations(SimpleQueryRunner runner, String cypher, Value parameters) {
        List<Record> records = runner.run(cypher, parameters).list();
        List<T> entities = new ArrayList<>(records.size());
        List<Value> trees = new ArrayList<>(records.size());
        for (Record rec : records) {
            entities.add(entityMapper.map(rec, "node"));
            if (rec.containsKey(RelationTree.COLUMN)) {
                trees.add(rec.get(RelationTree.COLUMN));
            }
        }
        if (!entities.isEmpty() && trees.size() == entities.size()) {
            RelationTree.load(this, entities, trees, treeVisit());
        } else {
            loadRelations(entities, runner);
        }
        return entities;
    }

    private RelationTree.Visit treeVisit() {
        return new RelationTree.Visit() {
            @Override
            public boolean visit(Object entity, int depth) {
                if (!relationVisitor.shouldVisit(entity, depth)) {
                    return false;
                }
                relationVisitor.markVisited(entity);
                return true;
            }

            @Override
            public boolean loads(int depth, int maxDepth) {
                return relationVisitor.shouldLoadRelationship(depth, maxDepth);
            }
        };
    }

    /**
     * Runs a relationship query for a batch of source ids and groups the mapped targets by source id.
     * Used by the generated relation loaders.
     *
     * @param runner the transaction to run in
     * @param cypher the query; takes {@code $ids} and returns {@code __src} (source id) and {@code node}
     * @param sourceIds the ids of the source entities
     * @return the related entities per source id key (see {@link RelationBatch#key(Object)})
     */
    public Map<Object, List<T>> queryRelated(SimpleQueryRunner runner, String cypher, List<Object> sourceIds) {
        Map<Object, List<T>> related = new HashMap<>();
        for (List<Object> chunk : RelationBatch.chunks(sourceIds)) {
            runner.run(cypher, Values.parameters("ids", chunk)).forEachRemaining(rec -> related
                    .computeIfAbsent(RelationBatch.key(rec.get("__src").asObject()), k -> new ArrayList<>())
                    .add(entityMapper.map(rec, "node")));
        }
        return related;
    }

    /**
     * Runs the relationship queries of several fields of this entity type as one query for a batch of
     * source ids. Used by the generated relation loaders.
     *
     * @return per field index, the mapped targets per source id key (see {@link RelationBatch#key(Object)})
     */
    public Map<Integer, Map<Object, List<Object>>> queryRelated(SimpleQueryRunner runner,
            List<RelationBatch.Query> queries, List<Object> sourceIds) {
        String cypher = RelationBatch.union(queries);
        Map<Integer, RelationBatch.Query> byField = RelationBatch.byField(queries);
        Map<Integer, Map<Object, List<Object>>> results = new HashMap<>();
        for (List<Object> chunk : RelationBatch.chunks(sourceIds)) {
            runner.run(cypher, Values.parameters("ids", chunk))
                    .forEachRemaining(rec -> RelationBatch.collect(rec, byField, results));
        }
        return results;
    }

    protected void resetVisitor() {
        if (relationVisitor != null) {
            relationVisitor.reset();
        }
    }

    public EntityMapper<T> getEntityMapper() {
        return entityMapper;
    }

    // ========================= Monitoring =========================

    public RelationVisitor.VisitorStats getVisitorStats() {
        return relationVisitor != null
                ? relationVisitor.getStats()
                : null;
    }

    public List<RelationVisitor.TraversalStep> getTraversalPath() {
        return relationVisitor != null ? relationVisitor.getTraversalPath() : null;
    }

    // ========================= Alias Resolution Helper =========================

    protected String resolveAlias(Record rec) {
        if (rec == null || rec.keys().isEmpty()) {
            return "node";
        }
        return rec.keys().getFirst();
    }
}
