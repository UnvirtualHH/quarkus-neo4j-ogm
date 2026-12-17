package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.*;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import org.jboss.logging.Logger;

import de.prgrm.quarkus.neo4j.ogm.runtime.config.Neo4jOgmConfig;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapperRegistry;

/**
 * Application-scoped visitor that manages entity relationship traversal using ThreadLocal.
 * Prevents infinite recursion via depth limit and circular reference detection.
 */
@ApplicationScoped
public class RelationVisitor {

    private static final Logger LOG = Logger.getLogger(RelationVisitor.class);

    /**
     * ThreadLocal context for each traversal operation (thread-safe)
     */
    private static final ThreadLocal<VisitorContext> CONTEXT = ThreadLocal.withInitial(VisitorContext::new);

    /**
     * Default max depth (can be overridden per relation via @Relationship)
     */
    private static final int DEFAULT_MAX_DEPTH = 5;

    /** Above this many visited entities, the state is replaced instead of cleared after an operation. */
    private static final int SHRINK_THRESHOLD = 1024;

    /**
     * Used to extract entity ids without reflection, via the generated mappers.
     */
    @Inject
    EntityMapperRegistry mapperRegistry;

    /**
     * The configuration; {@code null} when the visitor is created outside CDI.
     */
    @Inject
    Instance<Neo4jOgmConfig> config;

    /**
     * Whether relationships may load in one query with their entities
     * ({@code quarkus.neo4j-ogm.load-relationships-in-one-query}, default true).
     */
    public boolean loadsRelationshipsInOneQuery() {
        Boolean inOneQuery = loadsInOneQuery;
        if (inOneQuery == null) {
            // runtime configuration does not change: read once, not on every load
            inOneQuery = config == null || !config.isResolvable() || config.get().loadRelationshipsInOneQuery();
            loadsInOneQuery = inOneQuery;
        }
        return inOneQuery;
    }

    private volatile Boolean loadsInOneQuery;

    /**
     * CDI constructor
     */
    public RelationVisitor() {
        // CDI instantiates
    }

    /**
     * Check if an entity should be visited based on depth and circular reference rules.
     */
    public boolean shouldVisit(Object entity, int currentDepth) {
        if (entity == null) {
            return false;
        }

        VisitorContext context = CONTEXT.get();
        Object entityId = extractEntityId(entity);

        // Depth limit
        if (currentDepth > context.maxDepth) {
            context.stats.depthLimitHits++;
            if (context.debug) {
                LOG.debugf("Skip visiting %s at depth %d (depth limit=%d)",
                        entity.getClass().getSimpleName(), currentDepth, context.maxDepth);
            }
            return false;
        }

        // Circular reference by ID
        if (entityId != null && context.visitedIds.contains(visitKey(entity, entityId))) {
            context.stats.circularReferencesPrevented++;
            if (context.debug) {
                LOG.debugf("Skip circular visit of %s[id=%s]",
                        entity.getClass().getSimpleName(), entityId);
            }
            return false;
        }

        // Circular reference by identity (no ID)
        if (entityId == null) {
            IdentityWrapper wrapper = new IdentityWrapper(entity);
            if (context.visitedObjects.contains(wrapper)) {
                context.stats.circularReferencesPrevented++;
                if (context.debug) {
                    LOG.debugf("Skip circular visit of %s (object identity)",
                            entity.getClass().getSimpleName());
                }
                return false;
            }
        }

        return true;
    }

    /**
     * Check if a specific relationship should be loaded based on its declared max depth.
     * The {@code maxDepth} is supplied by the generated relation loader (known at compile time),
     * so no runtime reflection is needed to read the {@code @Relationship} annotation.
     */
    public boolean shouldLoadRelationship(int currentDepth, int maxDepth) {
        if (maxDepth >= 0 && currentDepth >= maxDepth) {
            CONTEXT.get().stats.depthLimitHits++;
            return false;
        }
        return true;
    }

    /**
     * Mark an entity as visited.
     */
    public void markVisited(Object entity) {
        if (entity == null)
            return;

        VisitorContext context = CONTEXT.get();
        Object entityId = extractEntityId(entity);

        if (entityId != null) {
            context.visitedIds.add(visitKey(entity, entityId));
        } else {
            context.visitedObjects.add(new IdentityWrapper(entity));
        }

        context.stats.entitiesVisited++;
        // the path is diagnostics only: recording it costs an allocation per entity
        if (context.debug || LOG.isTraceEnabled()) {
            context.traversalPath.add(new TraversalStep(
                    entity.getClass().getSimpleName(),
                    entityId,
                    context.traversalPath.size()));
        }
    }

    /**
     * Check if entity was already visited.
     */
    public boolean wasVisited(Object entity) {
        if (entity == null)
            return false;

        VisitorContext context = CONTEXT.get();
        Object entityId = extractEntityId(entity);

        if (entityId != null) {
            return context.visitedIds.contains(visitKey(entity, entityId));
        }
        return context.visitedObjects.contains(new IdentityWrapper(entity));
    }

    /**
     * Mark an entity as persisted (for cycle prevention during persist operations).
     * Returns true if entity was newly marked, false if already marked.
     */
    public boolean markPersisted(String label, Object id) {
        if (id == null)
            return false;
        String key = label + ":" + id.toString();
        return CONTEXT.get().persistedEntities.add(key);
    }

    /**
     * Check if entity was already persisted.
     */
    public boolean wasPersisted(String label, Object id) {
        if (id == null)
            return false;
        String key = label + ":" + id.toString();
        return CONTEXT.get().persistedEntities.contains(key);
    }

    /**
     * Get current traversal depth.
     */
    public int getCurrentDepth() {
        return CONTEXT.get().stats.entitiesVisited;
    }

    /**
     * Get traversal path (for debugging). Only recorded with {@link #setDebug(boolean) debug} or TRACE logging.
     */
    public List<TraversalStep> getTraversalPath() {
        return new ArrayList<>(CONTEXT.get().traversalPath);
    }

    /**
     * Get visitor statistics.
     */
    public VisitorStats getStats() {
        return CONTEXT.get().stats.copy();
    }

    /**
     * Reset visitor state (called after each repository operation).
     */
    public void reset() {
        VisitorContext context = CONTEXT.get();
        if (context.visitedIds.size() + context.visitedObjects.size() > SHRINK_THRESHOLD) {
            // clear() keeps the capacity: do not pin the tables of a large load to a pooled thread
            VisitorContext fresh = new VisitorContext();
            fresh.debug = context.debug;
            CONTEXT.set(fresh);
            return;
        }
        context.visitedIds.clear();
        context.visitedObjects.clear();
        context.traversalPath.clear();
        context.stats.reset();
        context.persistedEntities.clear();
        context.maxDepth = DEFAULT_MAX_DEPTH;
    }

    /**
     * Enable or disable debug logging.
     */
    public void setDebug(boolean enabled) {
        CONTEXT.get().debug = enabled;
    }

    /**
     * Clear ThreadLocal context to prevent memory leaks.
     */
    public void clearContext() {
        CONTEXT.remove();
    }

    // ========================= Private Helper Methods =========================

    @SuppressWarnings("unchecked")
    private Object extractEntityId(Object entity) {
        if (entity == null) {
            return null;
        }
        // Resolve the id via the generated mapper (no reflection). Falls back to identity-based
        // tracking when no mapper is registered for the type.
        EntityMapper<Object> mapper = (mapperRegistry != null)
                ? (EntityMapper<Object>) mapperRegistry.find((Class<Object>) entity.getClass())
                : null;
        return (mapper != null) ? mapper.getNodeId(entity) : null;
    }

    /**
     * Key used for cycle detection: type and id, so that equal ids of different entity types do not
     * collide (e.g. numeric ids).
     */
    private Object visitKey(Object entity, Object entityId) {
        return entityId == null ? null : entity.getClass().getName() + ":" + entityId;
    }

    // ========================= Inner Classes =========================

    private static class VisitorContext {
        // thread confined (ThreadLocal): no concurrent collections needed
        final Set<Object> visitedIds = new HashSet<>();
        final Set<IdentityWrapper> visitedObjects = new HashSet<>();
        final List<TraversalStep> traversalPath = new ArrayList<>();
        final VisitorStats stats = new VisitorStats();
        final Set<String> persistedEntities = new HashSet<>();
        int maxDepth = DEFAULT_MAX_DEPTH;
        boolean debug = false;
    }

    private static class IdentityWrapper {
        private final Object obj;
        private final int identityHashCode;

        IdentityWrapper(Object obj) {
            this.obj = obj;
            this.identityHashCode = System.identityHashCode(obj);
        }

        @Override
        public boolean equals(Object other) {
            if (other == null || getClass() != other.getClass()) {
                return false;
            }
            return ((IdentityWrapper) other).obj == obj;
        }

        @Override
        public int hashCode() {
            return identityHashCode;
        }
    }

    public static class TraversalStep {
        private final String entityType;
        private final Object entityId;
        private final int depth;
        private final long timestamp;

        public TraversalStep(String entityType, Object entityId, int depth) {
            this.entityType = entityType;
            this.entityId = entityId;
            this.depth = depth;
            this.timestamp = System.currentTimeMillis();
        }

        public String getEntityType() {
            return entityType;
        }

        public Object getEntityId() {
            return entityId;
        }

        public int getDepth() {
            return depth;
        }

        public long getTimestamp() {
            return timestamp;
        }

        @Override
        public String toString() {
            return String.format("%s[id=%s, depth=%d]", entityType, entityId, depth);
        }
    }

    public static class VisitorStats {
        private int entitiesVisited = 0;
        private int circularReferencesPrevented = 0;
        private int depthLimitHits = 0;

        void reset() {
            entitiesVisited = 0;
            circularReferencesPrevented = 0;
            depthLimitHits = 0;
        }

        VisitorStats copy() {
            VisitorStats copy = new VisitorStats();
            copy.entitiesVisited = this.entitiesVisited;
            copy.circularReferencesPrevented = this.circularReferencesPrevented;
            copy.depthLimitHits = this.depthLimitHits;
            return copy;
        }

        public int getEntitiesVisited() {
            return entitiesVisited;
        }

        public int getCircularReferencesPrevented() {
            return circularReferencesPrevented;
        }

        public int getDepthLimitHits() {
            return depthLimitHits;
        }

        @Override
        public String toString() {
            return String.format("VisitorStats{visited=%d, circular=%d, depthLimits=%d}",
                    entitiesVisited, circularReferencesPrevented, depthLimitHits);
        }
    }
}