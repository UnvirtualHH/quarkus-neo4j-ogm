package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.jboss.logging.Logger;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;
import org.neo4j.driver.reactive.ReactiveQueryRunner;
import org.neo4j.driver.reactive.ReactiveResult;
import org.neo4j.driver.reactive.ReactiveSession;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityWithRelations;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.ReactiveRelationLoader;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.ToDbCycleGuard;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.Neo4jExceptionTranslator;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.NotFoundRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.CypherIdentifier;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Paged;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.Neo4jSessions;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager.ReactiveTxContext;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;

/**
 * Reactive repository base class for Neo4j OGM.
 *
 * <p>
 * Every operation runs in exactly one transaction, together with the loading or writing of its relationships:
 * <ul>
 * <li>without a {@link ReactiveTxContext} as a managed transaction ({@code executeRead}/{@code executeWrite},
 * retried on transient errors), so a write is atomic and a read sees one consistent snapshot;</li>
 * <li>with a context (see {@link ReactiveTransactionManager#inTransaction(Function)}) in that transaction.</li>
 * </ul>
 * Results are collected before they are emitted: a {@link Multi} is a convenience, not a cursor. Nothing is
 * executed before subscription, and invalid arguments are reported as a failure, never thrown.
 */
public abstract class ReactiveRepository<T> {

    private static final Logger LOG = Logger.getLogger(ReactiveRepository.class);

    protected final Driver driver;
    protected final String label;
    protected final EntityMapper<T> entityMapper;
    protected final ReactiveRepositoryRegistry reactiveRegistry;
    protected final ReactiveRelationLoader<T> relationLoader;
    protected final ReactiveRelationVisitor relationVisitor;
    protected final ReactiveTransactionManager txManager;

    /**
     * No-args constructor for CDI proxy generation only.
     * Do not use directly - use the constructor with dependencies.
     */
    protected ReactiveRepository() {
        this.driver = null;
        this.label = null;
        this.entityMapper = null;
        this.reactiveRegistry = null;
        this.relationLoader = null;
        this.relationVisitor = null;
        this.txManager = null;
    }

    public ReactiveRepository(Driver driver, String label, EntityMapper<T> entityMapper,
            ReactiveRepositoryRegistry reactiveRegistry, ReactiveTransactionManager txManager) {
        this(driver, label, entityMapper, reactiveRegistry, null, null, txManager);
    }

    public ReactiveRepository(Driver driver, String label, EntityMapper<T> entityMapper,
            ReactiveRepositoryRegistry reactiveRegistry,
            ReactiveRelationVisitor relationVisitor, ReactiveTransactionManager txManager) {
        this(driver, label, entityMapper, reactiveRegistry, null, relationVisitor, txManager);
    }

    public ReactiveRepository(Driver driver, String label, EntityMapper<T> entityMapper,
            ReactiveRepositoryRegistry reactiveRegistry,
            ReactiveRelationLoader<T> relationLoader,
            ReactiveRelationVisitor relationVisitor, ReactiveTransactionManager txManager) {
        this.driver = driver;
        this.label = CypherIdentifier.requireValidIdentifier(label);
        this.entityMapper = entityMapper;
        this.reactiveRegistry = reactiveRegistry;
        this.relationLoader = relationLoader;
        this.relationVisitor = relationVisitor;
        this.txManager = txManager;
    }

    protected abstract Class<T> getEntityType();

    // ----------------------------------------------------------
    // Ids
    // ----------------------------------------------------------

    /**
     * Converts an ID object to the value stored in Neo4j: UUIDs are stored as strings, every other
     * type (String, Long, Integer, ...) is passed through unchanged so that numeric ids still match.
     */
    protected Object convertId(Object id) {
        if (id instanceof java.util.UUID uuid) {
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

    /** {@code {id: <converted id>}}; a {@code null} id matches no node. */
    private Map<String, Object> idParameter(Object id) {
        return Collections.singletonMap("id", convertId(id));
    }

    private String matchById() {
        return "MATCH (n:" + label + " {" + idProperty() + ": $id}) ";
    }

    // ----------------------------------------------------------
    // Reads
    // ----------------------------------------------------------

    /**
     * Finds the entity with the given id, with its relationships.
     *
     * @throws NotFoundRepositoryException (as failure) if there is none
     */
    public Uni<T> findById(Object id) {
        return findById(null, id);
    }

    public Uni<T> findById(ReactiveTxContext ctx, Object id) {
        return findByIdOptional(ctx, id).map(found -> found.orElseThrow(
                () -> new NotFoundRepositoryException(getEntityType().getSimpleName() + " not found")));
    }

    public Uni<Optional<T>> findByIdOptional(Object id) {
        return findByIdOptional(null, id);
    }

    public Uni<Optional<T>> findByIdOptional(ReactiveTxContext ctx, Object id) {
        return readList(ctx, () -> matchById() + returnNodes(), () -> idParameter(id), true)
                .map(list -> list.isEmpty() ? Optional.<T> empty() : Optional.of(list.getFirst()));
    }

    public Multi<T> findAll() {
        return findAll((ReactiveTxContext) null);
    }

    public Multi<T> findAll(ReactiveTxContext ctx) {
        return toMulti(readList(ctx, () -> "MATCH (n:" + label + ") " + returnNodes(), Map::of, true));
    }

    public Multi<T> findAll(Pageable pageable, Sortable sortable) {
        return findAll(null, pageable, sortable);
    }

    public Multi<T> findAll(ReactiveTxContext ctx, Pageable pageable, Sortable sortable) {
        return toMulti(readList(ctx,
                // the page first, then the relationships of its entities only
                () -> "MATCH (n:" + label + ") WITH n " + sortClause(sortable) + " SKIP $skip LIMIT $limit "
                        + returnNodes(),
                () -> pageParameters(Map.of(), pageable), true));
    }

    public Uni<Paged<T>> findAllPaged(Pageable pageable, Sortable sortable) {
        return findAllPaged(null, pageable, sortable);
    }

    public Uni<Paged<T>> findAllPaged(ReactiveTxContext ctx, Pageable pageable, Sortable sortable) {
        return paged(ctx, () -> PagedCypher.of("MATCH (n:" + label + ")", null, Map.of(), pageable, sortable,
                entityMapper.getPropertyNames()), pageable);
    }

    public Uni<Long> count() {
        return count(null);
    }

    public Uni<Long> count(ReactiveTxContext ctx) {
        return queryScalar(ctx, "MATCH (n:" + label + ") RETURN count(n) AS count", Map.of(),
                r -> r.get("count").asLong());
    }

    public Uni<Boolean> existsById(Object id) {
        return existsById(null, id);
    }

    public Uni<Boolean> existsById(ReactiveTxContext ctx, Object id) {
        return Uni.createFrom().deferred(() -> queryScalar(ctx,
                matchById() + "RETURN count(n) > 0 AS exists", idParameter(id), r -> r.get("exists").asBoolean()));
    }

    public Uni<Boolean> exists(T entity) {
        return exists(null, entity);
    }

    public Uni<Boolean> exists(ReactiveTxContext ctx, T entity) {
        return Uni.createFrom().deferred(() -> existsById(ctx, entityMapper.getNodeId(requireEntity(entity))));
    }

    public Multi<T> query(String cypher) {
        return query(null, cypher, Map.of());
    }

    public Multi<T> query(String cypher, Map<String, Object> params) {
        return query(null, cypher, params);
    }

    public Multi<T> query(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return toMulti(readList(ctx, () -> cypher, () -> params, true));
    }

    public Uni<T> querySingle(String cypher) {
        return querySingle(null, cypher, Map.of());
    }

    public Uni<T> querySingle(String cypher, Map<String, Object> params) {
        return querySingle(null, cypher, params);
    }

    /**
     * The first entity returned by the query, with relationships, or a {@code null} item if there is none.
     */
    public Uni<T> querySingle(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return readList(ctx, () -> cypher, () -> params, true).map(list -> list.isEmpty() ? null : list.getFirst());
    }

    public Uni<Optional<T>> querySingleOptional(String cypher) {
        return querySingleOptional(cypher, Map.of());
    }

    public Uni<Optional<T>> querySingleOptional(String cypher, Map<String, Object> params) {
        return querySingleOptional(null, cypher, params);
    }

    public Uni<Optional<T>> querySingleOptional(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return querySingle(ctx, cypher, params).map(Optional::ofNullable);
    }

    public Multi<T> query(String cypher, Pageable pageable, Sortable sortable) {
        return query(cypher, Map.of(), pageable, sortable);
    }

    public Multi<T> query(String cypher, Map<String, Object> parameters, Pageable pageable, Sortable sortable) {
        return query(null, cypher, parameters, pageable, sortable);
    }

    public Multi<T> query(ReactiveTxContext ctx, String cypher, Map<String, Object> parameters, Pageable pageable,
            Sortable sortable) {
        return toMulti(readList(ctx, () -> cypher + " " + sortClause(sortable) + " SKIP $skip LIMIT $limit",
                () -> pageParameters(parameters, pageable), true));
    }

    public Uni<Paged<T>> queryPaged(String baseCypher, Filter filter, Pageable pageable, Sortable sortable) {
        return queryPaged(baseCypher, filter, Map.of(), pageable, sortable);
    }

    /**
     * One page of the entities bound to {@code n} by the base query, filtered and sorted, with the total count,
     * both read in one transaction.
     *
     * @param baseCypher the base query, binding {@code n} and returning nothing, e.g. {@code MATCH (n:Person)}
     */
    public Uni<Paged<T>> queryPaged(String baseCypher, Filter filter, Map<String, Object> parameters,
            Pageable pageable, Sortable sortable) {
        return queryPaged(null, baseCypher, filter, parameters, pageable, sortable);
    }

    public Uni<Paged<T>> queryPaged(ReactiveTxContext ctx, String baseCypher, Filter filter,
            Map<String, Object> parameters, Pageable pageable, Sortable sortable) {
        return paged(ctx,
                () -> PagedCypher.of(baseCypher, filter, parameters, pageable, sortable, entityMapper.getPropertyNames()),
                pageable);
    }

    public Uni<Paged<T>> queryPaged(String baseCypher, Map<String, Object> parameters, Pageable pageable,
            Sortable sortable) {
        return queryPaged(baseCypher, null, parameters, pageable, sortable);
    }

    private Uni<Paged<T>> paged(ReactiveTxContext ctx, java.util.function.Supplier<PagedCypher> queries,
            Pageable pageable) {
        return Uni.createFrom().deferred(() -> {
            PagedCypher query = queries.get();
            return inRead(ctx, tx -> records(tx, query.countQuery(), query.countParameters())
                    .map(rows -> rows.getFirst().get("count").asLong())
                    .chain(total -> records(tx, query.contentQuery(returnNodes()), query.contentParameters())
                            .chain(rows -> withRelations(tx, rows))
                            .map(content -> new Paged<>(content, total, pageable.page(), pageable.size()))));
        });
    }

    /**
     * Runs a read query and maps the returned nodes <em>without</em> loading their relationships.
     *
     * @param cypher the query; must return the nodes as its first column
     * @param params the query parameters
     * @return the mapped entities, relationships not loaded
     */
    public Multi<T> queryWithoutRelations(String cypher, Map<String, Object> params) {
        return queryWithoutRelations(null, cypher, params);
    }

    public Multi<T> queryWithoutRelations(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return toMulti(Uni.createFrom().deferred(
                () -> inRead(ctx, tx -> records(tx, cypher, params).map(this::mapAll)
                        .invoke(list -> list.forEach(entityMapper::applyPostLoadConverters)))));
    }

    public <R> Uni<R> queryScalar(String cypher, Function<Record, R> mapper) {
        return queryScalar(null, cypher, Map.of(), mapper);
    }

    public <R> Uni<R> queryScalar(String cypher, Map<String, Object> parameters, Function<Record, R> mapper) {
        return queryScalar(null, cypher, parameters, mapper);
    }

    /**
     * Maps the first record of a read query, or emits a {@code null} item if there is none.
     */
    public <R> Uni<R> queryScalar(ReactiveTxContext ctx, String cypher, Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return Uni.createFrom().deferred(() -> inRead(ctx, tx -> records(tx, cypher, parameters)))
                .map(rows -> rows.isEmpty() ? null : mapper.apply(rows.getFirst()));
    }

    public <R> Uni<List<R>> queryScalarList(String cypher, Map<String, Object> parameters, Function<Record, R> mapper) {
        return queryScalarList(null, cypher, parameters, mapper);
    }

    public <R> Uni<List<R>> queryScalarList(ReactiveTxContext ctx, String cypher, Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return Uni.createFrom().deferred(() -> inRead(ctx, tx -> records(tx, cypher, parameters)))
                .map(rows -> mapRows(rows, mapper));
    }

    // ----------------------------------------------------------
    // Writes
    // ----------------------------------------------------------

    public Uni<Void> execute(String cypher, Map<String, Object> parameters) {
        return execute(null, cypher, parameters);
    }

    public Uni<Void> execute(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return Uni.createFrom().deferred(() -> inWrite(ctx, tx -> consume(tx, cypher, params)));
    }

    public Uni<T> executeReturning(String cypher, Map<String, Object> parameters) {
        return executeReturning(null, cypher, parameters);
    }

    /**
     * Runs a write query and returns the first entity it returns, with relationships loaded in the same
     * transaction, or a {@code null} item if it returns none.
     */
    public Uni<T> executeReturning(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return readList(ctx, () -> cypher, () -> params, false).map(list -> list.isEmpty() ? null : list.getFirst());
    }

    public Multi<T> executeQuery(String cypher, Map<String, Object> parameters) {
        return executeQuery(null, cypher, parameters);
    }

    public Multi<T> executeQuery(ReactiveTxContext ctx, String cypher, Map<String, Object> parameters) {
        return toMulti(readList(ctx, () -> cypher, () -> parameters, false));
    }

    /**
     * Maps the first record of a write query, or emits a {@code null} item if there is none. The whole result
     * is consumed before the transaction commits.
     */
    public <R> Uni<R> executeScalar(String cypher, Map<String, Object> parameters, Function<Record, R> mapper) {
        return executeScalar(null, cypher, parameters, mapper);
    }

    public <R> Uni<R> executeScalar(ReactiveTxContext ctx, String cypher, Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return Uni.createFrom().deferred(() -> inWrite(ctx, tx -> records(tx, cypher, parameters)))
                .map(rows -> rows.isEmpty() ? null : mapper.apply(rows.getFirst()));
    }

    public <R> Uni<List<R>> executeScalarList(String cypher, Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return executeScalarList(null, cypher, parameters, mapper);
    }

    public <R> Uni<List<R>> executeScalarList(ReactiveTxContext ctx, String cypher, Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return Uni.createFrom().deferred(() -> inWrite(ctx, tx -> records(tx, cypher, parameters)))
                .map(rows -> mapRows(rows, mapper));
    }

    /**
     * Creates the entity and its relationships in one transaction. Related entities that already exist are
     * only linked (see {@link GraphWritePlan}).
     *
     * @return the given entity, with its generated id set
     */
    public Uni<T> create(T entity) {
        return create(null, entity);
    }

    public Uni<T> create(ReactiveTxContext ctx, T entity) {
        return save(ctx, GraphWritePlan.Mode.CREATE, true, () -> List.of(requireEntity(entity)))
                .map(List::getFirst);
    }

    /**
     * Creates the entities in one transaction with batched statements. Relationships are NOT persisted - use
     * {@link #createAll(List)} for that.
     *
     * @return the given entities, with their generated ids set
     */
    public Uni<List<T>> createAllBatch(List<T> entities) {
        return createAllBatch(null, entities);
    }

    public Uni<List<T>> createAllBatch(ReactiveTxContext ctx, List<T> entities) {
        return save(ctx, GraphWritePlan.Mode.CREATE, false, () -> entities);
    }

    /**
     * Creates the entities with their relationships in one transaction with batched statements.
     *
     * @return the given entities, with their generated ids set
     */
    public Uni<List<T>> createAll(List<T> entities) {
        return createAll(null, entities);
    }

    public Uni<List<T>> createAll(ReactiveTxContext ctx, List<T> entities) {
        return save(ctx, GraphWritePlan.Mode.CREATE, true, () -> entities);
    }

    /**
     * Merges (creates or updates by id) the entities in one transaction. Relationships are NOT persisted.
     *
     * @return the given entities
     */
    public Uni<List<T>> mergeAllBatch(List<T> entities) {
        return mergeAllBatch(null, entities);
    }

    public Uni<List<T>> mergeAllBatch(ReactiveTxContext ctx, List<T> entities) {
        return save(ctx, GraphWritePlan.Mode.MERGE, false, () -> entities);
    }

    /**
     * Updates the entity and reconciles its relationships in one transaction, like the blocking
     * {@link Repository#update(Object)}.
     *
     * @return the given entity
     * @throws NotFoundRepositoryException (as failure) if no node with the entity's id exists
     */
    public Uni<T> update(T entity) {
        return update(null, entity);
    }

    public Uni<T> update(ReactiveTxContext ctx, T entity) {
        return save(ctx, GraphWritePlan.Mode.UPDATE, true, () -> List.of(requireId(entity))).map(List::getFirst);
    }

    /**
     * Creates or updates the entity (by id) and reconciles its relationships in one transaction.
     *
     * @return the given entity
     */
    public Uni<T> merge(T entity) {
        return merge(null, entity);
    }

    public Uni<T> merge(ReactiveTxContext ctx, T entity) {
        return save(ctx, GraphWritePlan.Mode.MERGE, true, () -> List.of(requireId(entity))).map(List::getFirst);
    }

    public Uni<Void> delete(T entity) {
        return delete(null, entity);
    }

    public Uni<Void> delete(ReactiveTxContext ctx, T entity) {
        return Uni.createFrom().deferred(() -> deleteById(ctx, entityMapper.getNodeId(requireEntity(entity))));
    }

    public Uni<Void> deleteById(Object id) {
        return deleteById(null, id);
    }

    public Uni<Void> deleteById(ReactiveTxContext ctx, Object id) {
        return Uni.createFrom().deferred(
                () -> inWrite(ctx, tx -> consume(tx, matchById() + "DETACH DELETE n", idParameter(id))));
    }

    /**
     * Deletes the entities with the given ids, with their relationships, in one transaction.
     */
    public Uni<Void> deleteAllByIds(List<Object> ids) {
        return deleteAllByIds(null, ids);
    }

    public Uni<Void> deleteAllByIds(ReactiveTxContext ctx, List<Object> ids) {
        if (ids == null || ids.isEmpty()) {
            return Uni.createFrom().voidItem();
        }
        return Uni.createFrom().deferred(() -> {
            List<Object> values = new ArrayList<>(ids.size());
            for (Object id : ids) {
                if (id != null) {
                    values.add(convertId(id));
                }
            }
            // MERGE, not MATCH: it locks every id until the transaction ends, also one that does not exist (whose
            // node it creates and the same statement deletes again, invisible to others). Otherwise a concurrent
            // transaction creating several of the nodes could be seen half: the ids are looked up one by one.
            String cypher = "UNWIND $ids AS id MERGE (n:" + label + " {" + idProperty() + ": id}) DETACH DELETE n";
            return inWrite(ctx, tx -> Multi.createFrom().iterable(RelationBatch.chunks(values))
                    .onItem().transformToUniAndConcatenate(chunk -> consume(tx, cypher, Map.of("ids", chunk)))
                    .collect().last());
        });
    }

    private T requireEntity(T entity) {
        if (entity == null) {
            throw new IllegalArgumentException("Entity must not be null");
        }
        return entity;
    }

    private T requireId(T entity) {
        if (entityMapper.getNodeId(requireEntity(entity)) == null) {
            throw new IllegalArgumentException("Entity ID must not be null");
        }
        return entity;
    }

    private Uni<List<T>> save(ReactiveTxContext ctx, GraphWritePlan.Mode mode, boolean withRelationships,
            java.util.function.Supplier<List<T>> entities) {
        return Uni.createFrom().deferred(() -> {
            List<T> input = entities.get();
            if (input == null || input.isEmpty()) {
                return Uni.createFrom().item(List.<T> of());
            }
            List<EntityWithRelations> data = new ArrayList<>(input.size());
            for (T entity : input) {
                requireEntity(entity);
                data.add(withRelationships ? entityMapper.toDb(entity)
                        : ToDbCycleGuard.propertiesOnly(() -> entityMapper.toDb(entity)));
            }
            // made (and validated) outside the transaction, restarted by every attempt of it
            GraphWritePlan plan = GraphWritePlan.of(mode, withRelationships, label, idProperty(), data,
                    reactiveRegistry.mappers());
            List<T> result = new ArrayList<>(input);
            return inWrite(ctx, tx -> Uni.createFrom().deferred(() -> {
                plan.restart();
                return execute(tx, plan);
            })).replaceWith(result);
        });
    }

    private Uni<Void> execute(ReactiveQueryRunner tx, GraphWritePlan plan) {
        GraphWritePlan.Statement query = plan.existenceQuery();
        if (query != null) {
            // one level of new related nodes at a time: the next level depends on this one
            return records(tx, query.cypher(), query.parameters())
                    .invoke(rows -> {
                        Set<String> existing = new HashSet<>();
                        for (var rec : rows) {
                            if (!rec.get(GraphWritePlan.PRESENT).asBoolean()) {
                                throw Neo4jExceptionTranslator
                                        .concurrentConflict("a related node was deleted concurrently");
                            }
                            existing.add(GraphWritePlan.existingKey(rec.get("label").asString(), rec.get("id").asObject()));
                        }
                        plan.markExisting(existing);
                    })
                    .chain(() -> execute(tx, plan));
        }
        Uni<Void> writes = Uni.createFrom().voidItem();
        for (GraphWritePlan.Statement statement : plan.writes()) {
            if (statement.expectedCount() >= 0) {
                writes = writes.chain(() -> records(tx, statement.cypher(), statement.parameters())
                        .invoke(rows -> {
                            if (rows.getFirst().get("count").asLong() < statement.expectedCount()) {
                                throw statement.missingIsConflict()
                                        ? Neo4jExceptionTranslator.concurrentConflict(
                                                getEntityType().getSimpleName() + " deleted concurrently")
                                        : new NotFoundRepositoryException(getEntityType().getSimpleName() + " not found");
                            }
                        })
                        .replaceWithVoid());
            } else {
                writes = writes.chain(() -> consume(tx, statement.cypher(), statement.parameters()));
            }
        }
        return writes;
    }

    // ----------------------------------------------------------
    // Relations
    // ----------------------------------------------------------

    /**
     * Loads the relationships of the given entities in the given transaction, breadth-first and batched (one
     * query per relationship field and traversal level), then applies the post-load converters.
     */
    private Uni<List<T>> loadRelations(ReactiveQueryRunner tx, List<T> entities) {
        if (entities.isEmpty()) {
            return Uni.createFrom().item(entities);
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
            return Multi.createFrom().iterable(RelationBatch.chunks(ids))
                    .onItem().transformToUniAndConcatenate(chunk -> records(tx, cypher, Map.of("ids", chunk)))
                    .invoke(rows -> rows.forEach(rec -> trees.put(RelationBatch.key(rec.get("__src").asObject()),
                            rec.get(RelationTree.COLUMN))))
                    .collect().last()
                    .map(ignored -> {
                        List<Value> ordered = new ArrayList<>(entities.size());
                        for (T entity : entities) {
                            Object id = entityMapper.getNodeId(entity);
                            ordered.add(id == null ? Values.NULL
                                    : trees.getOrDefault(RelationBatch.key(id), Values.NULL));
                        }
                        RelationTree.load(this, entities, ordered, treeVisit());
                        return entities; // post-load converters included
                    });
        }
        if (relationLoader != null && relationVisitor != null) {
            ReactiveRelationVisitor.VisitorContext context = relationVisitor.newContext();
            context.runner = tx;
            // post-load converters included
            return RelationBatch.loadBreadthFirst(this, entities, context).replaceWith(entities);
        }
        entities.forEach(entityMapper::applyPostLoadConverters);
        return Uni.createFrom().item(entities);
    }

    /**
     * Runs a relationship query for a batch of source ids and groups the mapped targets by source id, in a
     * transaction of its own. Used by generated relation loaders compiled against an older version.
     */
    public Uni<Map<Object, List<T>>> queryRelated(String cypher, List<Object> sourceIds) {
        return queryRelated(cypher, sourceIds, null);
    }

    /**
     * Runs a relationship query for a batch of source ids and groups the mapped targets by source id. Used by
     * the generated relation loaders.
     *
     * @param cypher the query; takes {@code $ids} and returns {@code __src} (source id) and {@code node}
     * @param sourceIds the ids of the source entities
     * @param context the traversal context; its transaction is used if it has one
     * @return the related entities per source id key (see {@link RelationBatch#key(Object)})
     */
    public Uni<Map<Object, List<T>>> queryRelated(String cypher, List<Object> sourceIds,
            ReactiveRelationVisitor.VisitorContext context) {
        ReactiveQueryRunner runner = context != null ? context.runner : null;
        if (runner == null) {
            return inRead(null, tx -> queryRelatedIn(tx, cypher, sourceIds));
        }
        return queryRelatedIn(runner, cypher, sourceIds);
    }

    /**
     * Runs the relationship queries of several fields of this entity type as one query for a batch of
     * source ids. Used by the generated relation loaders.
     *
     * @return per field index, the mapped targets per source id key (see {@link RelationBatch#key(Object)})
     */
    public Uni<Map<Integer, Map<Object, List<Object>>>> queryRelated(List<RelationBatch.Query> queries,
            List<Object> sourceIds, ReactiveRelationVisitor.VisitorContext context) {
        ReactiveQueryRunner runner = context != null ? context.runner : null;
        if (runner == null) {
            return inRead(null, tx -> queryRelatedIn(tx, queries, sourceIds));
        }
        return queryRelatedIn(runner, queries, sourceIds);
    }

    private Uni<Map<Integer, Map<Object, List<Object>>>> queryRelatedIn(ReactiveQueryRunner tx,
            List<RelationBatch.Query> queries, List<Object> sourceIds) {
        String cypher = RelationBatch.union(queries);
        Map<Integer, RelationBatch.Query> byField = RelationBatch.byField(queries);
        Map<Integer, Map<Object, List<Object>>> results = new HashMap<>();
        return Multi.createFrom().iterable(RelationBatch.chunks(sourceIds))
                .onItem().transformToUniAndConcatenate(chunk -> records(tx, cypher, Map.of("ids", chunk)))
                .invoke(rows -> rows.forEach(rec -> RelationBatch.collect(rec, byField, results)))
                .collect().last()
                .replaceWith(results);
    }

    private Uni<Map<Object, List<T>>> queryRelatedIn(ReactiveQueryRunner tx, String cypher, List<Object> sourceIds) {
        Map<Object, List<T>> related = new HashMap<>();
        return Multi.createFrom().iterable(RelationBatch.chunks(sourceIds))
                .onItem().transformToUniAndConcatenate(chunk -> records(tx, cypher, Map.of("ids", chunk)))
                .invoke(rows -> rows.forEach(rec -> related
                        .computeIfAbsent(RelationBatch.key(rec.get("__src").asObject()), k -> new ArrayList<>())
                        .add(entityMapper.map(rec, "node"))))
                .collect().last()
                .replaceWith(related);
    }

    // ----------------------------------------------------------
    // Execution
    // ----------------------------------------------------------

    /**
     * Runs the query in one transaction, maps the returned nodes and loads their relationships in the same
     * transaction.
     */
    private Uni<List<T>> readList(ReactiveTxContext ctx, java.util.function.Supplier<String> cypher,
            java.util.function.Supplier<Map<String, Object>> parameters, boolean readOnly) {
        return Uni.createFrom().deferred(() -> {
            String query = cypher.get();
            Map<String, Object> params = parameters.get();
            Function<ReactiveQueryRunner, Uni<List<T>>> work = tx -> records(tx, query, params)
                    .chain(rows -> withRelations(tx, rows));
            return readOnly ? inRead(ctx, work) : inWrite(ctx, work);
        });
    }

    private <R> Uni<R> inRead(ReactiveTxContext ctx, Function<ReactiveQueryRunner, Uni<R>> work) {
        return inTransaction(ctx, work, true);
    }

    private <R> Uni<R> inWrite(ReactiveTxContext ctx, Function<ReactiveQueryRunner, Uni<R>> work) {
        return inTransaction(ctx, work, false);
    }

    /**
     * Runs the work in the context's transaction or, without one, in a managed transaction of its own
     * session. The work may run more than once (retries), so it must only depend on its transaction.
     * Exceptions are translated outside the callback, otherwise the driver could no longer recognise
     * retryable errors.
     */
    private static <R> Uni<R> retryableOnConflict(Uni<R> work) {
        return work.onFailure().transform(Neo4jExceptionTranslator::retryableOnConflict);
    }

    private <R> Uni<R> inTransaction(ReactiveTxContext ctx, Function<ReactiveQueryRunner, Uni<R>> work,
            boolean readOnly) {
        Uni<R> result;
        if (ctx != null) {
            result = Uni.createFrom().deferred(() -> work.apply(ctx.getTx()));
        } else {
            result = Multi.createFrom().resource(
                    () -> driver.session(ReactiveSession.class,
                            readOnly ? Neo4jSessions.read(driver) : Neo4jSessions.write(driver)),
                    session -> readOnly
                            ? session.executeRead(tx -> retryableOnConflict(work.apply(tx)).toMulti())
                            : session.executeWrite(tx -> retryableOnConflict(work.apply(tx)).toMulti()))
                    .withFinalizer((Function<ReactiveSession, Uni<Void>>) ReactiveRepository::closeSession)
                    // collect, never cancel: cancelling a managed transaction rolls it back
                    .collect().asList()
                    .map(items -> items.isEmpty() ? null : items.getFirst());
        }
        return result.onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, readOnly ? "read" : "write"));
    }

    private static Uni<Void> closeSession(ReactiveSession session) {
        return Uni.createFrom().publisher(session.close())
                .replaceWithVoid()
                .onFailure().invoke(t -> LOG.debug("Failed to close Neo4j session", t))
                .onFailure().recoverWithNull();
    }

    private static Uni<List<Record>> records(ReactiveQueryRunner tx, String cypher, Map<String, Object> params) {
        return Multi.createFrom().publisher(tx.run(cypher, params))
                .onItem().transformToMultiAndConcatenate(ReactiveResult::records)
                .collect().asList();
    }

    private static Uni<Void> consume(ReactiveQueryRunner tx, String cypher, Map<String, Object> params) {
        return Multi.createFrom().publisher(tx.run(cypher, params))
                .onItem().transformToUniAndConcatenate(result -> Uni.createFrom().publisher(result.consume()))
                .collect().last()
                .replaceWithVoid();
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
     * {@link ReactiveRelationLoader#relationTree()}) and {@code quarkus.neo4j-ogm.load-relationships-in-one-query}
     * is not disabled. Otherwise they load level by level, one query per traversal depth.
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
     * Maps the rows of a query of the entities with their relationships: from the trees returned with them
     * (see {@link #returnNodes()}), otherwise loaded.
     */
    private Uni<List<T>> withRelations(ReactiveQueryRunner tx, List<Record> rows) {
        List<T> entities = mapAll(rows);
        if (entities.isEmpty() || !rows.getFirst().containsKey(RelationTree.COLUMN)) {
            return loadRelations(tx, entities);
        }
        List<Value> trees = new ArrayList<>(rows.size());
        for (Record rec : rows) {
            trees.add(rec.get(RelationTree.COLUMN));
        }
        RelationTree.load(this, entities, trees, treeVisit());
        return Uni.createFrom().item(entities); // post-load converters included
    }

    private RelationTree.Visit treeVisit() {
        ReactiveRelationVisitor.VisitorContext context = relationVisitor.newContext();
        return new RelationTree.Visit() {
            @Override
            public boolean visit(Object entity, int depth) {
                return relationVisitor.visit(entity, depth, context);
            }

            @Override
            public boolean loads(int depth, int maxDepth) {
                return relationVisitor.allowsRelationship(depth, maxDepth, context);
            }
        };
    }

    private List<T> mapAll(List<Record> records) {
        List<T> entities = new ArrayList<>(records.size());
        for (Record rec : records) {
            entities.add(entityMapper.map(rec, resolveAlias(rec)));
        }
        return entities;
    }

    private static <R> List<R> mapRows(List<Record> rows, Function<Record, R> mapper) {
        List<R> result = new ArrayList<>(rows.size());
        for (Record rec : rows) {
            result.add(mapper.apply(rec));
        }
        return result;
    }

    private static <E> Multi<E> toMulti(Uni<List<E>> list) {
        return list.onItem().transformToMulti(items -> Multi.createFrom().iterable(items));
    }

    /** The ORDER BY clause on {@code n}; only mapped properties are accepted. */
    private String sortClause(Sortable sortable) {
        PagedCypher.requireMapped(null, sortable, entityMapper.getPropertyNames());
        return sortable != null ? sortable.toCypher("n") : "";
    }

    private static Map<String, Object> pageParameters(Map<String, Object> parameters, Pageable pageable) {
        return PagedCypher.pageParameters(parameters, pageable);
    }

    // ----------------------------------------------------------
    // Accessors
    // ----------------------------------------------------------

    public EntityMapper<T> getEntityMapper() {
        return entityMapper;
    }

    public ReactiveRelationLoader<T> getRelationLoader() {
        return relationLoader;
    }

    protected String resolveAlias(Record rec) {
        if (rec == null || rec.keys().isEmpty()) {
            return "node";
        }
        return rec.keys().getFirst();
    }
}
