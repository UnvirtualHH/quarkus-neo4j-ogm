package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

import org.neo4j.driver.*;
import org.neo4j.driver.Record;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityWithRelations;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationLoader;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationshipData;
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
                    return work.apply(tx);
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
                    return work.apply(tx);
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
                var result = tx.run(
                        "MATCH (n:" + label + " {" + idProperty() + ": $id}) RETURN n AS node",
                        Values.parameters("id", convertId(id)));

                if (!result.hasNext()) {
                    throw new NotFoundRepositoryException(
                            getEntityType().getSimpleName() + " not found for id=" + id);
                }

                Record rec = result.next();
                T entity = entityMapper.map(rec, resolveAlias(rec));
                loadRelations(List.of(entity), tx);
                return entity;
            });
        } finally {
            resetVisitor();
        }
    }

    public Optional<T> findByIdOptional(Object id) {
        try {
            return inReadTx(tx -> {
                var result = tx.run(
                        "MATCH (n:" + label + " {" + idProperty() + ": $id}) RETURN n AS node",
                        Values.parameters("id", convertId(id)));

                if (!result.hasNext()) {
                    return Optional.empty();
                }

                Record rec = result.next();
                T entity = entityMapper.map(rec, resolveAlias(rec));
                loadRelations(List.of(entity), tx);
                return Optional.of(entity);
            });
        } finally {
            resetVisitor();
        }
    }

    public List<T> findAll() {
        try {
            return inReadTx(tx -> {
                var result = tx.run("MATCH (n:" + label + ") RETURN n AS node");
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

    public List<T> findAll(Pageable pageable, Sortable sortable) {
        try {
            return inReadTx(tx -> {
                String sortClause = (sortable != null) ? sortable.toCypher("n") : "";
                String cypher = String.format("MATCH (n:%s) RETURN n AS node %s SKIP $skip LIMIT $limit", label, sortClause);
                Map<String, Object> params = Map.of("skip", pageable.page() * pageable.size(), "limit", pageable.size());
                var result = tx.run(cypher, params);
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

    public Paged<T> findAllPaged(Pageable pageable, Sortable sortable) {
        try {
            String sortClause = (sortable != null) ? sortable.toCypher("n") : "";

            // Single transaction for both content and count - avoids N+1 and ensures consistency
            return inReadTx(tx -> {
                // Count query
                String countCypher = String.format("MATCH (n:%s) RETURN count(n) AS count", label);
                long total = tx.run(countCypher).single().get("count").asLong();

                // Content query
                String contentCypher = String.format("MATCH (n:%s) RETURN n AS node %s SKIP $skip LIMIT $limit", label,
                        sortClause);
                Map<String, Object> params = Map.of("skip", pageable.page() * pageable.size(), "limit", pageable.size());
                var result = tx.run(contentCypher, params);
                List<T> entities = result.list(rec -> {
                    String alias = resolveAlias(rec);
                    return entityMapper.map(rec, alias);
                });
                loadRelations(entities, tx);

                return new Paged<>(entities, total, pageable.page(), pageable.size());
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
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

    public T create(T entity) {
        try {
            return inWriteTx(tx -> {
                EntityWithRelations data = entityMapper.toDb(entity);
                Object id = entityMapper.getNodeId(entity);

                var result = tx.run("CREATE (n:" + label + " $props) RETURN n AS node",
                        Values.parameters("props", data.getProperties()));
                Record rec = result.single();
                String alias = resolveAlias(rec);
                T saved = entityMapper.map(rec, alias);

                persistRelationships(tx, label, id, data.getRelationships(), data.getPersistableRelationshipKeys(),
                        new HashSet<>());
                return saved;
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    /**
     * Batch create multiple entities in a single transaction using UNWIND for optimal performance.
     * Relationships are NOT persisted in batch mode - use createAll() if you need relationship persistence.
     *
     * @param entities the entities to create
     * @return list of created entities
     */
    public List<T> createAllBatch(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return List.of();
        }

        try {
            return inWriteTx(tx -> {
                List<Map<String, Object>> propsList = new ArrayList<>();
                for (T entity : entities) {
                    EntityWithRelations data = entityMapper.toDb(entity);
                    propsList.add(data.getProperties());
                }

                String cypher = "UNWIND $batch AS props CREATE (n:" + label + ") SET n = props RETURN n AS node";
                var result = tx.run(cypher, Values.parameters("batch", propsList));

                return result.list(rec -> {
                    String alias = resolveAlias(rec);
                    return entityMapper.map(rec, alias);
                });
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    /**
     * Create multiple entities with relationship persistence.
     * Uses a single transaction but creates entities individually to support relationships.
     *
     * @param entities the entities to create
     * @return list of created entities
     */
    public List<T> createAll(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return List.of();
        }

        try {
            return inWriteTx(tx -> {
                List<T> results = new ArrayList<>();
                for (T entity : entities) {
                    EntityWithRelations data = entityMapper.toDb(entity);
                    Object id = entityMapper.getNodeId(entity);

                    var result = tx.run("CREATE (n:" + label + " $props) RETURN n AS node",
                            Values.parameters("props", data.getProperties()));
                    Record rec = result.single();
                    String alias = resolveAlias(rec);
                    T saved = entityMapper.map(rec, alias);

                    persistRelationships(tx, label, id, data.getRelationships(), data.getPersistableRelationshipKeys(),
                            new HashSet<>());
                    results.add(saved);
                }
                return results;
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    /**
     * Batch delete multiple entities by their IDs in a single query.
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

            inWriteTxVoid(tx -> tx.run(
                    "MATCH (n:" + label + ") WHERE n." + idProperty() + " IN $ids DETACH DELETE n",
                    Values.parameters("ids", idValues)).consume());
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    /**
     * Batch merge multiple entities using UNWIND for optimal performance.
     *
     * @param entities the entities to merge
     * @return list of merged entities
     */
    public List<T> mergeAllBatch(List<T> entities) {
        if (entities == null || entities.isEmpty()) {
            return List.of();
        }

        try {
            return inWriteTx(tx -> {
                String idProp = entityMapper.getNodeIdPropertyName();
                List<Map<String, Object>> propsList = new ArrayList<>();

                for (T entity : entities) {
                    EntityWithRelations data = entityMapper.toDb(entity);
                    propsList.add(data.getProperties());
                }

                String cypher = "UNWIND $batch AS props " +
                        "MERGE (n:" + label + " {" + idProp + ": props." + idProp + "}) " +
                        "SET n += props " +
                        "RETURN n AS node";

                var result = tx.run(cypher, Values.parameters("batch", propsList));

                return result.list(rec -> {
                    String alias = resolveAlias(rec);
                    return entityMapper.map(rec, alias);
                });
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    private T createInternal(SimpleQueryRunner tx, EntityWithRelations entity) {
        Map<String, Object> props = entity.getProperties();
        String idProp = entityMapper.getNodeIdPropertyName();
        Object id = props.get(idProp);

        if (id == null) {
            throw new IllegalStateException("No @NodeId value present");
        }

        String cypher = "MERGE (n:" + label + " {" + idProp + ": $" + idProp + "}) " +
                "SET n += $props " +
                "RETURN n AS node";

        Map<String, Object> params = new HashMap<>();
        params.put(idProp, id);
        params.put("props", props);

        var result = tx.run(cypher, params);

        if (!result.hasNext()) {
            throw new IllegalStateException(
                    "MERGE did not return a node for "
                            + getEntityType().getSimpleName()
                            + " with id=" + id);
        }

        Record rec = result.next();
        T saved = entityMapper.map(rec, resolveAlias(rec));

        persistRelationships(tx, label, id, entity.getRelationships(), entity.getPersistableRelationshipKeys(),
                new HashSet<>());
        return saved;
    }

    public T update(T entity) {
        Object id = entityMapper.getNodeId(entity);
        if (id == null) {
            throw new IllegalArgumentException("Entity ID must not be null");
        }

        resetVisitor(); // Reset visitor context before update to allow relationship updates
        try {
            return inWriteTx(tx -> {
                EntityWithRelations data = entityMapper.toDb(entity);

                var result = tx.run(
                        "MATCH (n:" + label + " {" + idProperty() + ": $id}) SET n += $props RETURN n AS node",
                        Values.parameters("id", convertId(id), "props", data.getProperties()));

                if (!result.hasNext()) {
                    throw new NotFoundRepositoryException(
                            getEntityType().getSimpleName() + " not found for id=" + id);
                }

                Record rec = result.next();
                T updated = entityMapper.map(rec, resolveAlias(rec));
                persistRelationships(tx, label, id, data.getRelationships(), data.getPersistableRelationshipKeys(),
                        new HashSet<>());
                return updated;
            });
        } finally {
            resetVisitor();
        }
    }

    public T merge(T entity) {
        Object id = entityMapper.getNodeId(entity);
        if (id == null) {
            throw new IllegalArgumentException("Entity ID cannot be null");
        }

        resetVisitor(); // Reset visitor context before merge to allow relationship updates
        try {
            return inWriteTx(tx -> {
                EntityWithRelations data = entityMapper.toDb(entity);

                var result = tx.run(
                        "MERGE (n:" + label + " {" + idProperty() + ": $id}) " +
                                "SET n += $props " +
                                "RETURN n AS node",
                        Values.parameters(
                                "id", convertId(id),
                                "props", data.getProperties()));

                if (!result.hasNext()) {
                    throw new IllegalStateException(
                            "MERGE did not return a node for "
                                    + getEntityType().getSimpleName()
                                    + " with id=" + id);
                }

                Record rec = result.next();
                T merged = entityMapper.map(rec, resolveAlias(rec));

                persistRelationships(tx, label, id, data.getRelationships(), data.getPersistableRelationshipKeys(),
                        new HashSet<>());
                return merged;
            });
        } finally {
            resetVisitor();
        }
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
        try {
            return inReadTx(tx -> {
                String sortClause = (sortable != null) ? sortable.toCypher("n") : "";
                String pagedCypher = String.format("%s %s SKIP $skip LIMIT $limit", cypher, sortClause);
                Map<String, Object> params = new HashMap<>(parameters);
                params.put("skip", pageable.page() * pageable.size());
                params.put("limit", pageable.size());
                var result = tx.run(pagedCypher, params);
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

    public Paged<T> queryPaged(String baseCypher, Filter filter, Pageable pageable, Sortable sortable) {
        return queryPaged(baseCypher, filter, Map.of(), pageable, sortable);
    }

    public Paged<T> queryPaged(String baseCypher, Filter filter, Map<String, Object> parameters,
            Pageable pageable, Sortable sortable) {
        try {
            Filter.CypherFragment frag = (filter != null) ? filter.toCypher("n") : new Filter.CypherFragment("", Map.of());
            String sortClause = (sortable != null) ? sortable.toCypher("n") : "";

            Map<String, Object> allParams = new HashMap<>(parameters);
            allParams.putAll(frag.params());
            allParams.put("skip", pageable.page() * pageable.size());
            allParams.put("limit", pageable.size());

            // Single transaction for both count and content - avoids inconsistency and extra roundtrip
            return inReadTx(tx -> {
                // Count query first
                String countCypher = String.format("%s %s RETURN count(n) AS count", baseCypher, frag.clause());
                long total = tx.run(countCypher, allParams).single().get("count").asLong();

                // Content query
                String pagedCypher = String.format("%s %s RETURN n AS node %s SKIP $skip LIMIT $limit",
                        baseCypher, frag.clause(), sortClause);
                var result = tx.run(pagedCypher, allParams);
                List<T> entities = result.list(rec -> {
                    String alias = resolveAlias(rec);
                    return entityMapper.map(rec, alias);
                });
                loadRelations(entities, tx);

                return new Paged<>(entities, total, pageable.page(), pageable.size());
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
        }
    }

    public Paged<T> queryPaged(String baseCypher, Map<String, Object> parameters, Pageable pageable, Sortable sortable) {
        try {
            String sortClause = (sortable != null) ? sortable.toCypher("n") : "";
            Map<String, Object> allParams = new HashMap<>(parameters);
            allParams.put("skip", pageable.page() * pageable.size());
            allParams.put("limit", pageable.size());

            // Single transaction for both count and content - avoids inconsistency and extra roundtrip
            return inReadTx(tx -> {
                // Count query first
                String countCypher = baseCypher + " RETURN count(n) AS count";
                long total = tx.run(countCypher, parameters).single().get("count").asLong();

                // Content query
                String pagedCypher = baseCypher + " RETURN n AS node " + sortClause + " SKIP $skip LIMIT $limit";
                var result = tx.run(pagedCypher, allParams);
                List<T> entities = result.list(rec -> {
                    String alias = resolveAlias(rec);
                    return entityMapper.map(rec, alias);
                });
                loadRelations(entities, tx);

                return new Paged<>(entities, total, pageable.page(), pageable.size());
            });
        } finally {
            if (relationVisitor != null)
                relationVisitor.reset();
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
        if (relationLoader != null && relationVisitor != null) {
            relationLoader.loadRelations(entities, 0, runner);
        }
        for (T entity : entities) {
            entityMapper.applyPostLoadConverters(entity);
        }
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

    protected void resetVisitor() {
        if (relationVisitor != null) {
            relationVisitor.reset();
        }
    }

    // ========================= Relationship Persistence =========================

    private void persistRelationships(
            SimpleQueryRunner tx,
            String sourceLabel,
            Object fromId,
            List<RelationshipData> relationships,
            Set<String> declaredKeys,
            Set<String> visited) {

        List<RelationshipData> rels = (relationships != null) ? relationships : List.of();
        Set<String> relationshipTypes = (declaredKeys != null) ? declaredKeys : Set.of();

        // Proceed when there is anything to persist OR any declared relationship type to clear.
        // Clearing must run even when no relationships are present so that emptied relations are
        // detached from the DB (issue #69).
        if (fromId == null || (rels.isEmpty() && relationshipTypes.isEmpty())) {
            return;
        }

        if (relationVisitor == null) {
            throw new IllegalStateException("RelationVisitor is required but not available");
        }

        if (!relationVisitor.markPersisted(sourceLabel, fromId)) {
            return;
        }

        // First, delete all existing edges of every declared persistable relationship type so that
        // both updated and removed relationships are detached before we re-create the current ones.
        // The delete is scoped to the target label so that relationships sharing a type but pointing
        // to different node types (issue #60) are cleared independently.
        for (String typeKey : relationshipTypes) {
            String[] parts = typeKey.split("\\|", 3);
            String relType = CypherIdentifier.requireValidIdentifier(parts[0]);
            String direction = parts[1];
            String targetLabel = CypherIdentifier.requireValidIdentifier(parts[2]);

            String deleteQuery = switch (direction) {
                case "OUTGOING" ->
                    "MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})-[r:" + relType + "]->(:" + targetLabel
                            + ") DELETE r";
                case "INCOMING" ->
                    "MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})<-[r:" + relType + "]-(:" + targetLabel
                            + ") DELETE r";
                case "UNDIRECTED" ->
                    "MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})-[r:" + relType + "]-(:" + targetLabel
                            + ") DELETE r";
                case "BOTH" -> {
                    // Delete both directions
                    tx.run("MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})-[r:" + relType + "]->(:" + targetLabel
                            + ") DELETE r",
                            Values.parameters("id", convertId(fromId)));
                    yield "MATCH (n:" + sourceLabel + " {" + idProperty() + ": $id})<-[r:" + relType + "]-(:" + targetLabel
                            + ") DELETE r";
                }
                default -> null;
            };

            if (deleteQuery != null) {
                tx.run(deleteQuery, Values.parameters("id", convertId(fromId)));
            }
        }

        for (RelationshipData rel : rels) {

            if (rel.getMode() == RelationshipMode.FETCH_ONLY) {
                continue;
            }

            // Relationship types are concatenated into the query, validate them defensively.
            CypherIdentifier.requireValidIdentifier(rel.getType());

            Object toId = rel.getTargetId();
            EntityWithRelations target = rel.getTarget();
            Repository<Object> targetRepo = null;

            if (target != null) {
                targetRepo = (Repository<Object>) registry.getRepository(target.getEntityType());

                String idPropertyName = targetRepo.entityMapper.getNodeIdPropertyName();
                Object targetEntityId = target.getProperties().get(idPropertyName);

                if (targetEntityId != null) {
                    if (!relationVisitor.wasPersisted(targetRepo.label, targetEntityId)) {
                        Object merged = targetRepo.createInternal(tx, target); // ← TX übergeben!
                        toId = targetRepo.entityMapper.getNodeId(merged);
                        rel.setTargetId(toId);
                    } else {
                        toId = targetEntityId;
                    }
                } else {
                    Object merged = targetRepo.createInternal(tx, target); // ← TX übergeben!
                    toId = targetRepo.entityMapper.getNodeId(merged);
                    rel.setTargetId(toId);
                }
            }

            if (toId == null) {
                continue;
            }

            if (targetRepo == null) {
                targetRepo = (Repository<Object>) registry.getRepository(
                        target != null ? target.getEntityType() : null);
                if (targetRepo == null) {
                    continue;
                }
            }

            String targetLabel = targetRepo.label;

            String sourceIdProperty = idProperty();
            String targetIdProperty = targetRepo.idProperty();

            Map<String, Object> params = Map.of(
                    "from", convertId(fromId),
                    "to", convertId(toId));

            switch (rel.getDirection()) {
                case OUTGOING -> tx.run(
                        "MATCH (a:" + sourceLabel + " {" + sourceIdProperty + ": $from}), " +
                                "      (b:" + targetLabel + " {" + targetIdProperty + ": $to}) " +
                                "MERGE (a)-[:" + rel.getType() + "]->(b)",
                        params);

                case INCOMING -> tx.run(
                        "MATCH (a:" + sourceLabel + " {" + sourceIdProperty + ": $from}), " +
                                "      (b:" + targetLabel + " {" + targetIdProperty + ": $to}) " +
                                "MERGE (a)<-[:" + rel.getType() + "]-(b)",
                        params);

                case UNDIRECTED -> tx.run(
                        "MATCH (a:" + sourceLabel + " {" + sourceIdProperty + ": $from}), " +
                                "      (b:" + targetLabel + " {" + targetIdProperty + ": $to}) " +
                                "MERGE (a)-[:" + rel.getType() + "]-(b)",
                        params);

                case BOTH -> {
                    tx.run(
                            "MATCH (a:" + sourceLabel + " {" + sourceIdProperty + ": $from}), " +
                                    "      (b:" + targetLabel + " {" + targetIdProperty + ": $to}) " +
                                    "MERGE (a)-[:" + rel.getType() + "]->(b)",
                            params);
                    tx.run(
                            "MATCH (a:" + sourceLabel + " {" + sourceIdProperty + ": $from}), " +
                                    "      (b:" + targetLabel + " {" + targetIdProperty + ": $to}) " +
                                    "MERGE (a)<-[:" + rel.getType() + "]-(b)",
                            params);
                }
            }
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
