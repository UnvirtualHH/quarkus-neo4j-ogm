package de.prgrm.quarkus.neo4j.ogm.runtime.mapping;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Holds the raw database values of entities whose context-aware converters run after their relationships are
 * loaded ({@code applyPostLoadConverters}). Used by the generated mappers, which are application-scoped and
 * shared by all threads.
 *
 * <p>
 * Entities are keyed by identity (entities may implement {@code equals} by id) and held weakly: an entry of an
 * entity that is never post-processed, e.g. because the operation failed in between, disappears with the
 * entity instead of leaking. Lock-free: concurrent operations do not contend on a shared lock.
 *
 * @param <K> the entity type
 */
public final class RawValueStore<K> {

    private final ConcurrentHashMap<Object, Map<String, Object>> values = new ConcurrentHashMap<>();
    private final ReferenceQueue<Object> collected = new ReferenceQueue<>();

    /**
     * The raw values of the entity, created by {@code factory} if there are none yet.
     */
    public Map<String, Object> computeIfAbsent(K entity, Function<? super K, ? extends Map<String, Object>> factory) {
        expungeCollected();
        Map<String, Object> existing = values.get(new LookupKey(entity));
        if (existing != null) {
            return existing;
        }
        return values.computeIfAbsent(new WeakKey(entity, collected), k -> factory.apply(entity));
    }

    /** The raw values of the entity, or {@code null}. */
    public Map<String, Object> get(K entity) {
        return values.get(new LookupKey(entity));
    }

    /** Removes and returns the raw values of the entity, or {@code null}. */
    public Map<String, Object> remove(K entity) {
        expungeCollected();
        return values.remove(new LookupKey(entity));
    }

    /** The number of entities with raw values (entries of collected entities may still be counted). */
    public int size() {
        expungeCollected();
        return values.size();
    }

    private void expungeCollected() {
        Object stale;
        while ((stale = collected.poll()) != null) {
            values.remove(stale);
        }
    }

    /** Stored key: identity of a weakly referenced entity. A collected key only equals itself. */
    private static final class WeakKey extends WeakReference<Object> {
        private final int hash;

        WeakKey(Object entity, ReferenceQueue<Object> queue) {
            super(entity, queue);
            this.hash = System.identityHashCode(entity);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            Object entity = get();
            if (entity == null) {
                return false;
            }
            if (other instanceof WeakKey key) {
                return entity == key.get();
            }
            return other instanceof LookupKey key && entity == key.entity;
        }
    }

    /** Short-lived key for lookups, holding the entity strongly. */
    private static final class LookupKey {
        private final Object entity;
        private final int hash;

        LookupKey(Object entity) {
            this.entity = entity;
            this.hash = System.identityHashCode(entity);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (other instanceof WeakKey key) {
                return entity == key.get();
            }
            return other instanceof LookupKey key && entity == key.entity;
        }
    }
}
