package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.jboss.logging.Logger;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Values;
import org.neo4j.driver.reactive.ReactiveResult;
import org.neo4j.driver.reactive.ReactiveSession;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityWithRelations;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.ReactiveRelationLoader;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationshipData;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.Neo4jExceptionTranslator;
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
 */
public abstract class ReactiveRepository<T> {

    private static final Logger LOG = Logger.getLogger(ReactiveRepository.class);

    /**
     * Number of root entities whose relationships are loaded together.
     */
    private static final int ROOT_BATCH_SIZE = 500;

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
    // Visitor context handling
    // ----------------------------------------------------------

    /**
     * Creates a fresh traversal context. The repository is application scoped and shared by all
     * concurrent callers, so traversal state must never live in a field: every load of a root entity
     * and every persist operation gets its own context.
     */
    private ReactiveRelationVisitor.VisitorContext newVisitorContext() {
        return relationVisitor != null ? relationVisitor.newContext() : null;
    }

    /**
     * @deprecated traversal state is per operation now; this method has no effect.
     */
    @Deprecated(since = "1.0.11", forRemoval = true)
    public void setVisitorContext(ReactiveRelationVisitor.VisitorContext ctx) {
        // no-op: a shared context leaked traversal state between concurrent callers
    }

    /**
     * @deprecated traversal state is per operation now; always returns {@code null}.
     */
    @Deprecated(since = "1.0.11", forRemoval = true)
    public ReactiveRelationVisitor.VisitorStats getVisitorStats() {
        return null;
    }

    /**
     * @deprecated traversal state is per operation now; always returns an empty list.
     */
    @Deprecated(since = "1.0.11", forRemoval = true)
    public List<ReactiveRelationVisitor.TraversalStep> getTraversalPath() {
        return List.of();
    }

    // ----------------------------------------------------------
    // Public Repository API (non-transactional: open/close per call)
    // ----------------------------------------------------------

    /**
     * Converts an ID object to a value suitable for Neo4j queries.
     * All ID types (UUID, String, Long, etc.) are converted via toString().
     *
     * @param id the ID object
     * @return the ID as a string representation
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

    public Uni<T> findById(Object id) {
        return runReadQuerySingle(null, "MATCH (n:" + label + " {" + idProperty() + ": $id}) RETURN n",
                Map.of("id", convertId(id)))
                .flatMap(this::loadRelations);
    }

    public Uni<Optional<T>> findByIdOptional(Object id) {
        return runReadQuerySingle(null, "MATCH (n:" + label + " {" + idProperty() + ": $id}) RETURN n",
                Map.of("id", convertId(id)))
                .flatMap(this::loadRelations)
                .map(Optional::ofNullable)
                .onItem().ifNull().continueWith(Optional.empty());
    }

    public Multi<T> findAll() {
        return runReadQuery(null, "MATCH (n:" + label + ") RETURN n", Map.of())
                .plug(this::withRelations);
    }

    public Multi<T> findAll(Pageable pageable, Sortable sortable) {
        String sortClause = (sortable != null) ? sortable.toCypher("n") : "";
        String cypher = String.format("MATCH (n:%s) RETURN n %s SKIP $skip LIMIT $limit", label, sortClause);
        Map<String, Object> params = Map.of(
                "skip", pageable.page() * pageable.size(),
                "limit", pageable.size());
        return runReadQuery(null, cypher, params)
                .plug(this::withRelations);
    }

    public Uni<Paged<T>> findAllPaged(Pageable pageable, Sortable sortable) {
        String sortClause = (sortable != null) ? sortable.toCypher("n") : "";
        String cypher = String.format("MATCH (n:%s) RETURN n %s SKIP $skip LIMIT $limit", label, sortClause);
        Map<String, Object> params = Map.of(
                "skip", pageable.page() * pageable.size(),
                "limit", pageable.size());

        Uni<Long> countUni = count();
        Uni<List<T>> contentUni = runReadQuery(null, cypher, params)
                .plug(this::withRelations)
                .collect().asList();

        return Uni.combine().all().unis(contentUni, countUni)
                .asTuple()
                .map(tuple -> new Paged<>(
                        tuple.getItem1(),
                        tuple.getItem2(),
                        pageable.page(),
                        pageable.size()));
    }

    public Uni<Void> execute(String cypher, Map<String, Object> parameters) {
        return runWriteQueryVoid(null, cypher, parameters);
    }

    public Uni<T> executeReturning(String cypher, Map<String, Object> parameters) {
        return runWriteQuerySingle(null, cypher, parameters)
                .flatMap(this::loadRelations);
    }

    public Multi<T> executeQuery(String cypher, Map<String, Object> parameters) {
        return runQueryInternal(null, cypher, parameters, false)
                .map(r -> entityMapper.map(r, resolveAlias(r)))
                .plug(this::withRelations);
    }

    public Uni<Long> count() {
        return runScalarReadQuery(null, "MATCH (n:" + label + ") RETURN count(n) AS count", Map.of(),
                r -> r.get("count").asLong());
    }

    public Uni<T> create(T entity) {
        EntityWithRelations data = entityMapper.toDb(entity);
        Object id = entityMapper.getNodeId(entity);

        return runWriteQuerySingle(null, "CREATE (n:" + label + " $props) RETURN n",
                Map.of("props", data.getProperties()))
                .flatMap(saved -> persistRelationships(null, label, id, data.getRelationships(),
                        data.getPersistableRelationshipKeys(), newVisitorContext()).replaceWith(saved));
    }

    /**
     * Batch create multiple entities in a single transaction using UNWIND for optimal performance.
     * Relationships are NOT persisted in batch mode.
     *
     * @param entities the entities to create
     * @return Uni with list of created entities
     */
    public Uni<List<T>> createAllBatch(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return Uni.createFrom().item(List.of());
        }

        List<Map<String, Object>> propsList = new java.util.ArrayList<>();
        for (T entity : entities) {
            EntityWithRelations data = entityMapper.toDb(entity);
            propsList.add(data.getProperties());
        }

        String cypher = "UNWIND $batch AS props CREATE (n:" + label + ") SET n = props RETURN n AS node";
        return runQueryInternal(null, cypher, Map.of("batch", propsList), false)
                .map(r -> entityMapper.map(r, resolveAlias(r)))
                .collect().asList();
    }

    /**
     * Create multiple entities with relationship persistence.
     * Uses a single transaction but creates entities sequentially.
     *
     * @param entities the entities to create
     * @return Uni with list of created entities
     */
    public Uni<List<T>> createAll(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return Uni.createFrom().item(List.of());
        }

        return Multi.createFrom().iterable(entities)
                .onItem().transformToUniAndConcatenate(this::create)
                .collect().asList();
    }

    /**
     * Batch delete multiple entities by their IDs in a single query.
     *
     * @param ids the IDs of entities to delete
     * @return Uni<Void>
     */
    public Uni<Void> deleteAllByIds(List<Object> ids) {
        if (ids == null || ids.isEmpty()) {
            return Uni.createFrom().voidItem();
        }

        List<Object> idValues = ids.stream()
                .filter(id -> id != null)
                .map(this::convertId)
                .toList();

        return runWriteQueryVoid(null,
                "MATCH (n:" + label + ") WHERE n." + idProperty() + " IN $ids DETACH DELETE n",
                Map.of("ids", idValues));
    }

    /**
     * Batch merge multiple entities using UNWIND for optimal performance.
     *
     * @param entities the entities to merge
     * @return Uni with list of merged entities
     */
    public Uni<List<T>> mergeAllBatch(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return Uni.createFrom().item(List.of());
        }

        String idProp = entityMapper.getNodeIdPropertyName();
        List<Map<String, Object>> propsList = new java.util.ArrayList<>();

        for (T entity : entities) {
            EntityWithRelations data = entityMapper.toDb(entity);
            propsList.add(data.getProperties());
        }

        String cypher = "UNWIND $batch AS props " +
                "MERGE (n:" + label + " {" + idProp + ": props." + idProp + "}) " +
                "SET n += props " +
                "RETURN n AS node";

        return runQueryInternal(null, cypher, Map.of("batch", propsList), false)
                .map(r -> entityMapper.map(r, resolveAlias(r)))
                .collect().asList();
    }

    public Uni<T> update(T entity) {
        Object id = entityMapper.getNodeId(entity);
        EntityWithRelations data = entityMapper.toDb(entity);

        return runWriteQuerySingle(null, "MATCH (n:" + label + " {" + idProperty() + ": $id}) SET n += $props RETURN n",
                Map.of("id", convertId(id), "props", data.getProperties()))
                .flatMap(updated -> persistRelationships(null, label, id, data.getRelationships(),
                        data.getPersistableRelationshipKeys(), newVisitorContext()).replaceWith(updated));
    }

    public Uni<T> merge(T entity) {
        Object id = entityMapper.getNodeId(entity);
        EntityWithRelations data = entityMapper.toDb(entity);

        return runWriteQuerySingle(null, "MERGE (n:" + label + " {" + idProperty() + ": $id}) SET n += $props RETURN n",
                Map.of("id", convertId(id), "props", data.getProperties()))
                .flatMap(merged -> persistRelationships(null, label, id, data.getRelationships(),
                        data.getPersistableRelationshipKeys(), newVisitorContext()).replaceWith(merged));
    }

    public Uni<Void> delete(T entity) {
        return deleteById(entityMapper.getNodeId(entity));
    }

    public Uni<Void> deleteById(Object id) {
        return runWriteQueryVoid(null, "MATCH (n:" + label + " {" + idProperty() + ": $id}) DETACH DELETE n",
                Map.of("id", convertId(id)));
    }

    public Uni<Boolean> existsById(Object id) {
        return runScalarReadQuery(null, "MATCH (n:" + label + " {" + idProperty() + ": $id}) RETURN count(n) > 0 AS exists",
                Map.of("id", convertId(id)), r -> r.get("exists").asBoolean());
    }

    public Uni<Boolean> exists(T entity) {
        return existsById(entityMapper.getNodeId(entity));
    }

    public Multi<T> query(String cypher) {
        return runReadQuery(null, cypher, Map.of())
                .plug(this::withRelations);
    }

    public Multi<T> query(String cypher, Map<String, Object> params) {
        return runReadQuery(null, cypher, params)
                .plug(this::withRelations);
    }

    public Uni<T> querySingle(String cypher) {
        return querySingle(cypher, Map.of());
    }

    public Uni<T> querySingle(String cypher, Map<String, Object> params) {
        return runReadQuerySingle(null, cypher, params)
                .flatMap(this::loadRelations);
    }

    public Uni<Optional<T>> querySingleOptional(String cypher) {
        return querySingleOptional(cypher, Map.of());
    }

    public Uni<Optional<T>> querySingleOptional(String cypher, Map<String, Object> params) {
        return runReadQuerySingle(null, cypher, params)
                .flatMap(this::loadRelations)
                .map(Optional::ofNullable)
                .onItem().ifNull().continueWith(Optional.empty());
    }

    public Multi<T> query(String cypher, Pageable pageable, Sortable sortable) {
        return query(cypher, Map.of(), pageable, sortable);
    }

    public Multi<T> query(String cypher, Map<String, Object> parameters, Pageable pageable, Sortable sortable) {
        String sortClause = (sortable != null) ? sortable.toCypher("n") : "";
        String pagedCypher = String.format("%s %s SKIP $skip LIMIT $limit", cypher, sortClause);
        Map<String, Object> params = new HashMap<>(parameters);
        params.put("skip", pageable.page() * pageable.size());
        params.put("limit", pageable.size());
        return runReadQuery(null, pagedCypher, params)
                .plug(this::withRelations);
    }

    public Uni<Paged<T>> queryPaged(String baseCypher, Filter filter, Pageable pageable, Sortable sortable) {
        return queryPaged(baseCypher, filter, Map.of(), pageable, sortable);
    }

    public Uni<Paged<T>> queryPaged(String baseCypher, Filter filter, Map<String, Object> parameters,
            Pageable pageable, Sortable sortable) {
        Filter.CypherFragment frag = (filter != null) ? filter.toCypher("n") : new Filter.CypherFragment("", Map.of());
        String sortClause = (sortable != null) ? sortable.toCypher("n") : "";

        Map<String, Object> allParams = new HashMap<>(parameters);
        allParams.putAll(frag.params());
        allParams.put("skip", pageable.page() * pageable.size());
        allParams.put("limit", pageable.size());

        // Single combined query for both count and content
        String countCypher = String.format("%s %s RETURN count(n) AS count", baseCypher, frag.clause());
        String pagedCypher = String.format("%s %s RETURN n AS node %s SKIP $skip LIMIT $limit",
                baseCypher, frag.clause(), sortClause);

        Uni<Long> countUni = runScalarReadQuery(null, countCypher, allParams, r -> r.get("count").asLong());
        Uni<List<T>> contentUni = runReadQuery(null, pagedCypher, allParams)
                .plug(this::withRelations)
                .collect().asList();

        return Uni.combine().all().unis(contentUni, countUni)
                .asTuple()
                .map(tuple -> new Paged<>(
                        tuple.getItem1(),
                        tuple.getItem2(),
                        pageable.page(),
                        pageable.size()));
    }

    public Uni<Paged<T>> queryPaged(String baseCypher, Map<String, Object> parameters, Pageable pageable, Sortable sortable) {
        String sortClause = (sortable != null) ? sortable.toCypher("n") : "";
        Map<String, Object> allParams = new HashMap<>(parameters);
        allParams.put("skip", pageable.page() * pageable.size());
        allParams.put("limit", pageable.size());

        String countCypher = baseCypher + " RETURN count(n) AS count";
        String pagedCypher = baseCypher + " RETURN n AS node " + sortClause + " SKIP $skip LIMIT $limit";

        Uni<Long> countUni = runScalarReadQuery(null, countCypher, parameters, r -> r.get("count").asLong());
        Uni<List<T>> contentUni = runReadQuery(null, pagedCypher, allParams)
                .plug(this::withRelations)
                .collect().asList();

        return Uni.combine().all().unis(contentUni, countUni)
                .asTuple()
                .map(tuple -> new Paged<>(
                        tuple.getItem1(),
                        tuple.getItem2(),
                        pageable.page(),
                        pageable.size()));
    }

    public <R> Uni<R> queryScalar(String cypher, Function<Record, R> mapper) {
        return queryScalar(null, cypher, Map.of(), mapper);
    }

    public <R> Uni<R> queryScalar(String cypher,
            Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return runScalarReadQuery(null, cypher, parameters, mapper);
    }

    public <R> Uni<List<R>> queryScalarList(String cypher,
            Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return runQueryInternal(null, cypher, parameters, true)
                .map(mapper)
                .collect().asList()
                .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute scalar list query"));
    }

    public <R> Uni<R> executeScalar(String cypher,
            Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return runQueryInternal(null, cypher, parameters, false)
                .map(mapper)
                .toUni()
                .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute write scalar query"));
    }

    public <R> Uni<List<R>> executeScalarList(String cypher,
            Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return runQueryInternal(null, cypher, parameters, false)
                .map(mapper)
                .collect().asList()
                .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute write scalar list query"));
    }

    // ----------------------------------------------------------
    // Public Repository API (transactional overloads using ReactiveTxContext)
    // ----------------------------------------------------------

    public Uni<T> findById(ReactiveTxContext ctx, Object id) {
        return runReadQuerySingle(ctx, "MATCH (n:" + label + " {" + idProperty() + ": $id}) RETURN n",
                Map.of("id", convertId(id)))
                .flatMap(e -> loadRelations(ctx, e));
    }

    public Multi<T> findAll(ReactiveTxContext ctx) {
        return runReadQuery(ctx, "MATCH (n:" + label + ") RETURN n", Map.of())
                .plug(this::withRelations);
    }

    public Uni<T> create(ReactiveTxContext ctx, T entity) {
        EntityWithRelations data = entityMapper.toDb(entity);
        Object id = entityMapper.getNodeId(entity);

        return runWriteQuerySingle(ctx, "CREATE (n:" + label + " $props) RETURN n",
                Map.of("props", data.getProperties()))
                .flatMap(saved -> persistRelationships(ctx, label, id, data.getRelationships(),
                        data.getPersistableRelationshipKeys(), newVisitorContext()).replaceWith(saved));
    }

    public Uni<T> update(ReactiveTxContext ctx, T entity) {
        Object id = entityMapper.getNodeId(entity);
        EntityWithRelations data = entityMapper.toDb(entity);

        return runWriteQuerySingle(ctx, "MATCH (n:" + label + " {" + idProperty() + ": $id}) SET n += $props RETURN n",
                Map.of("id", convertId(id), "props", data.getProperties()))
                .flatMap(updated -> persistRelationships(ctx, label, id, data.getRelationships(),
                        data.getPersistableRelationshipKeys(), newVisitorContext()).replaceWith(updated));
    }

    public Uni<T> merge(ReactiveTxContext ctx, T entity) {
        Object id = entityMapper.getNodeId(entity);
        EntityWithRelations data = entityMapper.toDb(entity);

        return runWriteQuerySingle(ctx, "MERGE (n:" + label + " {" + idProperty() + ": $id}) SET n += $props RETURN n",
                Map.of("id", convertId(id), "props", data.getProperties()))
                .flatMap(merged -> persistRelationships(ctx, label, id, data.getRelationships(),
                        data.getPersistableRelationshipKeys(), newVisitorContext()).replaceWith(merged));
    }

    public Uni<Void> delete(ReactiveTxContext ctx, T entity) {
        return deleteById(ctx, entityMapper.getNodeId(entity));
    }

    public Uni<Void> deleteById(ReactiveTxContext ctx, Object id) {
        return runWriteQueryVoid(ctx, "MATCH (n:" + label + " {" + idProperty() + ": $id}) DETACH DELETE n",
                Map.of("id", convertId(id)));
    }

    public Uni<Boolean> existsById(ReactiveTxContext ctx, Object id) {
        return runScalarReadQuery(ctx, "MATCH (n:" + label + " {" + idProperty() + ": $id}) RETURN count(n) > 0 AS exists",
                Map.of("id", convertId(id)), r -> r.get("exists").asBoolean());
    }

    public Multi<T> query(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return runReadQuery(ctx, cypher, params)
                .plug(this::withRelations);
    }

    public Uni<T> querySingle(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return runReadQuerySingle(ctx, cypher, params)
                .flatMap(e -> loadRelations(ctx, e));
    }

    public Uni<T> executeReturning(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return runWriteQuerySingle(ctx, cypher, params)
                .flatMap(e -> loadRelations(ctx, e));
    }

    public Uni<Void> execute(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return runWriteQueryVoid(ctx, cypher, params);
    }

    public <R> Uni<R> queryScalar(ReactiveTxContext ctx, String cypher, Map<String, Object> parameters,
            Function<Record, R> mapper) {
        return runScalarReadQuery(ctx, cypher, parameters, mapper);
    }

    // ----------------------------------------------------------
    // Relations
    // ----------------------------------------------------------

    /**
     * Loads the relationships of the given root entities in batches (one query per relationship field
     * and traversal level) with a fresh traversal context, then applies the post-load converters.
     */
    protected Uni<List<T>> loadRelationsBatch(List<T> entities) {
        if (entities.isEmpty()) {
            return Uni.createFrom().item(entities);
        }
        Uni<List<T>> loaded = (relationLoader != null && relationVisitor != null)
                ? relationLoader.loadRelations(entities, 0, newVisitorContext())
                : Uni.createFrom().item(entities);
        return loaded.invoke(list -> list.forEach(entityMapper::applyPostLoadConverters));
    }

    /**
     * Loads the relationships of a single root entity.
     */
    protected Uni<T> loadRelations(T entity) {
        if (entity == null) {
            return Uni.createFrom().nullItem();
        }
        return loadRelationsBatch(List.of(entity)).replaceWith(entity);
    }

    /**
     * Loads the relationships of a stream of root entities in batches of {@link #ROOT_BATCH_SIZE}, keeping
     * the stream order and bounding memory for large results.
     */
    private Multi<T> withRelations(Multi<T> roots) {
        return roots.group().intoLists().of(ROOT_BATCH_SIZE)
                .onItem().transformToUniAndConcatenate(this::loadRelationsBatch)
                .onItem().<T> disjoint();
    }

    /**
     * Runs a relationship query for a batch of source ids and groups the mapped targets by source id.
     * Used by the generated relation loaders.
     *
     * @param cypher the query; takes {@code $ids} and returns {@code __src} (source id) and {@code node}
     * @param sourceIds the ids of the source entities
     * @return the related entities per source id key (see {@link RelationBatch#key(Object)})
     */
    public Uni<Map<Object, List<T>>> queryRelated(String cypher, List<Object> sourceIds) {
        return Multi.createFrom().iterable(RelationBatch.chunks(sourceIds))
                .onItem().transformToMultiAndConcatenate(chunk -> runQueryInternal(null, cypher, Map.of("ids", chunk), true))
                .collect().<Map<Object, List<T>>> in(HashMap::new, (related, rec) -> related
                        .computeIfAbsent(RelationBatch.key(rec.get("__src").asObject()), k -> new java.util.ArrayList<>())
                        .add(entityMapper.map(rec, "node")));
    }

    // Overload for transactional flow: no change in traversal, just returning same Uni
    protected Uni<T> loadRelations(ReactiveTxContext ctx, T entity) {
        return loadRelations(entity);
    }

    /**
     * Runs a read query and maps the returned nodes <em>without</em> loading their relationships.
     *
     * @param cypher the query; must return the nodes as its first column
     * @param params the query parameters
     * @return the mapped entities, relationships not loaded
     */
    public Multi<T> queryWithoutRelations(String cypher, Map<String, Object> params) {
        return runReadQuery(null, cypher, params);
    }

    // ----------------------------------------------------------
    // Internals (query execution) - dual path: with ctx (tx.run) OR standalone (session resource)
    // ----------------------------------------------------------

    private static Function<ReactiveSession, Uni<Void>> closeSession() {
        return session -> Uni.createFrom().publisher(session.close())
                .replaceWithVoid()
                .onFailure()
                .invoke(throwable -> LOG.error("Failed to close Neo4j session", throwable));
    }

    // -------- Read (list) --------
    private Multi<T> runReadQuery(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return runQueryInternal(ctx, cypher, params, true)
                .map(r -> entityMapper.map(r, resolveAlias(r)));
    }

    // -------- Read (single) --------
    private Uni<T> runReadQuerySingle(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return runReadQuery(ctx, cypher, params).toUni();
    }

    // -------- Write (single returning) --------
    private Uni<T> runWriteQuerySingle(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        return runQueryInternal(ctx, cypher, params, false)
                .collect().asList()
                .map(records -> records.isEmpty()
                        ? null
                        : entityMapper.map(records.get(0), resolveAlias(records.get(0))));
    }

    // -------- Write (void) --------
    private Uni<Void> runWriteQueryVoid(ReactiveTxContext ctx, String cypher, Map<String, Object> params) {
        if (ctx != null) {
            var result = ctx.getTx().run(cypher, Values.value(params));
            return Multi.createFrom().publisher(result)
                    .flatMap(ReactiveResult::consume)
                    .toUni()
                    .replaceWithVoid()
                    .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute write query"));
        }
        // fallback: open/close per call
        return Multi.createFrom().resource(
                () -> driver.session(ReactiveSession.class, Neo4jSessions.write(driver)),
                session -> session.executeWrite(tx -> {
                    var result = tx.run(cypher, Values.value(params));
                    return Multi.createFrom().publisher(result)
                            .flatMap(ReactiveResult::consume)
                            .flatMap(ignore -> Multi.createFrom().item((Void) null));
                }))
                .withFinalizer(closeSession())
                .toUni()
                .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute write query"));
    }

    // -------- Scalar --------
    private <R> Uni<R> runScalarReadQuery(ReactiveTxContext ctx, String cypher, Map<String, Object> params,
            Function<Record, R> mapper) {
        if (ctx != null) {
            var result = ctx.getTx().run(cypher, Values.value(params));
            return Multi.createFrom().publisher(result)
                    .onItem().transformToMultiAndConcatenate(ReactiveResult::records)
                    .map(mapper)
                    .toUni()
                    .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute scalar query"));
        }
        // fallback: open/close per call
        return Multi.createFrom().resource(
                () -> driver.session(ReactiveSession.class, Neo4jSessions.read(driver)),
                session -> session.executeRead(tx -> {
                    var result = tx.run(cypher, Values.value(params));
                    return Multi.createFrom().publisher(result)
                            .onItem().transformToMultiAndConcatenate(ReactiveResult::records)
                            .map(mapper);
                }))
                .withFinalizer(closeSession())
                .toUni()
                .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute scalar query"));
    }

    // -------- Internal main runner --------
    private Multi<Record> runQueryInternal(ReactiveTxContext ctx, String cypher, Map<String, Object> params, boolean readOnly) {
        if (ctx != null) {
            var result = ctx.getTx().run(cypher, Values.value(params));
            return Multi.createFrom().publisher(result)
                    .onItem().transformToMultiAndConcatenate(ReactiveResult::records)
                    .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute query"));
        }
        // fallback: open/close per call
        return Multi.createFrom().resource(
                () -> driver.session(ReactiveSession.class,
                        readOnly ? Neo4jSessions.read(driver) : Neo4jSessions.write(driver)),
                session -> {
                    if (readOnly) {
                        return session.executeRead(tx -> Multi.createFrom().publisher(tx.run(cypher, Values.value(params)))
                                .onItem().transformToMultiAndConcatenate(ReactiveResult::records));
                    } else {
                        return session.executeWrite(tx -> Multi.createFrom().publisher(tx.run(cypher, Values.value(params)))
                                .onItem().transformToMultiAndConcatenate(ReactiveResult::records));
                    }
                })
                .withFinalizer(closeSession())
                .onFailure().transform(t -> Neo4jExceptionTranslator.translate(t, "Failed to execute query"));
    }

    // ----------------------------------------------------------
    // Relationship persistence – uses SAME tx when ctx provided
    // ----------------------------------------------------------

    private Uni<Void> persistRelationships(ReactiveTxContext ctx, String sourceLabel, Object fromId,
            List<RelationshipData> relationships, Set<String> declaredKeys,
            ReactiveRelationVisitor.VisitorContext visitorContext) {
        final List<RelationshipData> rels = (relationships != null) ? relationships : List.of();
        final Set<String> relationshipTypes = (declaredKeys != null) ? declaredKeys : Set.of();

        // Proceed when there is anything to persist OR any declared relationship type to clear, so
        // that emptied relations are detached from the DB (issue #69).
        if (fromId == null || (rels.isEmpty() && relationshipTypes.isEmpty())) {
            return Uni.createFrom().voidItem();
        }

        if (relationVisitor == null) {
            return Uni.createFrom().failure(
                    new IllegalStateException("RelationVisitor is required but not available"));
        }

        return relationVisitor.markPersisted(sourceLabel, fromId, visitorContext)
                .flatMap(wasMarked -> {
                    if (!wasMarked) {
                        return Uni.createFrom().voidItem();
                    }

                    // First, delete all existing edges of every declared persistable relationship
                    // type so that both updated and removed relationships are detached.
                    return Multi.createFrom().iterable(relationshipTypes)
                            .onItem().transformToUniAndMerge(typeKey -> {
                                // Key format: type|DIRECTION|targetLabel. Scoping the delete to the
                                // target label lets relationships sharing a type but pointing to
                                // different node types be cleared independently (issue #60).
                                String[] parts = typeKey.split("\\|", 3);
                                String relType = CypherIdentifier.requireValidIdentifier(parts[0]);
                                String direction = parts[1];
                                String targetLabel = CypherIdentifier.requireValidIdentifier(parts[2]);

                                String deleteQuery = switch (direction) {
                                    case "OUTGOING" ->
                                        "MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})-[r:" + relType + "]->(:"
                                                + targetLabel
                                                + ") DELETE r";
                                    case "INCOMING" ->
                                        "MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})<-[r:" + relType + "]-(:"
                                                + targetLabel
                                                + ") DELETE r";
                                    case "UNDIRECTED" ->
                                        "MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})-[r:" + relType + "]-(:"
                                                + targetLabel
                                                + ") DELETE r";
                                    case "BOTH" ->
                                        // For BOTH direction, delete both outgoing and incoming relationships
                                        "MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})-[r:" + relType + "]-(:"
                                                + targetLabel
                                                + ") DELETE r";
                                    default -> null;
                                };

                                if (deleteQuery != null) {
                                    return runWriteQueryVoid(ctx, deleteQuery, Map.of("id", convertId(fromId)));
                                } else {
                                    return Uni.createFrom().voidItem();
                                }
                            })
                            .collect().asList()
                            .flatMap(ignore -> Multi.createFrom().iterable(rels)
                                    .onItem().transformToUniAndMerge(rel -> {
                                        if (rel.getMode() == de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode.FETCH_ONLY) {
                                            return Uni.createFrom().voidItem();
                                        }

                                        EntityWithRelations target = rel.getTarget();
                                        if (target == null) {
                                            return Uni.createFrom().voidItem();
                                        }

                                        @SuppressWarnings("unchecked")
                                        ReactiveRepository<Object> targetRepo = (ReactiveRepository<Object>) reactiveRegistry
                                                .getReactiveRepository(target.getEntityType());

                                        if (targetRepo == null) {
                                            return Uni.createFrom().voidItem();
                                        }

                                        String idPropertyName = targetRepo.getEntityMapper().getNodeIdPropertyName();
                                        Object targetEntityId = target.getProperties().get(idPropertyName);

                                        if (targetEntityId != null) {
                                            return relationVisitor
                                                    .wasPersisted(targetRepo.label, targetEntityId, visitorContext)
                                                    .flatMap(wasPersisted -> {
                                                        if (!wasPersisted) {
                                                            return targetRepo.createInternal(ctx, target, visitorContext)
                                                                    .invoke(saved -> {
                                                                        Object id = targetRepo.getEntityMapper()
                                                                                .getNodeId(saved);
                                                                        rel.setTargetId(id);
                                                                    })
                                                                    .replaceWithVoid();
                                                        } else {
                                                            // Entity bereits persistiert -> verwende nur die ID
                                                            rel.setTargetId(targetEntityId);
                                                            return Uni.createFrom().voidItem();
                                                        }
                                                    });
                                        } else {
                                            return targetRepo.createInternal(ctx, target, visitorContext)
                                                    .invoke(saved -> {
                                                        Object id = targetRepo.getEntityMapper().getNodeId(saved);
                                                        rel.setTargetId(id);
                                                    })
                                                    .replaceWithVoid();
                                        }
                                    })
                                    .collect().asList()
                                    .flatMap(ignored -> Multi.createFrom().iterable(rels)
                                            .onItem().transformToUniAndMerge(rel -> {
                                                Object toId = rel.getTargetId();
                                                if (toId == null) {
                                                    return Uni.createFrom().voidItem();
                                                }

                                                EntityWithRelations target = rel.getTarget();
                                                if (target == null) {
                                                    return Uni.createFrom().voidItem();
                                                }

                                                @SuppressWarnings("unchecked")
                                                ReactiveRepository<Object> targetRepo = (ReactiveRepository<Object>) reactiveRegistry
                                                        .getReactiveRepository(target.getEntityType());

                                                if (targetRepo == null) {
                                                    return Uni.createFrom().voidItem();
                                                }

                                                String targetLabel = targetRepo.label;
                                                String sourceIdProperty = idProperty();
                                                String targetIdProperty = targetRepo.idProperty();

                                                Map<String, Object> params = Map.of(
                                                        "from", convertId(fromId),
                                                        "to", convertId(toId));

                                                // Relationship type is concatenated into the query.
                                                CypherIdentifier.requireValidIdentifier(rel.getType());

                                                String query = switch (rel.getDirection()) {
                                                    case OUTGOING ->
                                                        "MATCH (a:" + sourceLabel + " {" + sourceIdProperty + ": $from}), " +
                                                                "      (b:" + targetLabel + " {" + targetIdProperty + ": $to}) "
                                                                +
                                                                "MERGE (a)-[:" + rel.getType() + "]->(b)";
                                                    case INCOMING ->
                                                        "MATCH (a:" + sourceLabel + " {" + sourceIdProperty + ": $from}), " +
                                                                "      (b:" + targetLabel + " {" + targetIdProperty + ": $to}) "
                                                                +
                                                                "MERGE (a)<-[:" + rel.getType() + "]-(b)";
                                                    case UNDIRECTED ->
                                                        "MATCH (a:" + sourceLabel + " {" + sourceIdProperty + ": $from}), " +
                                                                "      (b:" + targetLabel + " {" + targetIdProperty + ": $to}) "
                                                                +
                                                                "MERGE (a)-[:" + rel.getType() + "]-(b)";
                                                    case BOTH ->
                                                        throw new UnsupportedOperationException(
                                                                "BOTH direction not yet implemented for reactive");
                                                    default ->
                                                        throw new UnsupportedOperationException(
                                                                "Unsupported direction: " + rel.getDirection());
                                                };

                                                return runWriteQueryVoid(ctx, query, params);
                                            })
                                            .collect().asList()
                                            .replaceWithVoid()));
                });
    }

    private Uni<T> createInternal(ReactiveTxContext ctx, EntityWithRelations entity,
            ReactiveRelationVisitor.VisitorContext visitorContext) {

        String idProp = entityMapper.getNodeIdPropertyName();
        String cypher = "MERGE (n:" + label + " {" + idProp + ": $props." + idProp + "}) " +
                "SET n += $props RETURN n";

        return runWriteQuerySingle(ctx, cypher, Map.of("props", entity.getProperties()))
                .flatMap(saved -> persistRelationships(ctx,
                        label,
                        entityMapper.getNodeId(saved),
                        entity.getRelationships(),
                        entity.getPersistableRelationshipKeys(),
                        visitorContext)
                        .replaceWith(saved));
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
