package de.prgrm.quarkus.neo4j.ogm.it.converter;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Objects;

import org.junit.jupiter.api.Test;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RawValueStore;

/**
 * The store behind context-aware converters: keyed by identity, and an entity that is never post-processed
 * does not leak.
 */
public class RawValueStoreTest {

    /** Equal by value, like entities that implement equals by id. */
    record Entity(String id) {
    }

    @Test
    void keysByIdentity() {
        RawValueStore<Entity> store = new RawValueStore<>();
        Entity a = new Entity("same");
        Entity b = new Entity("same");
        store.computeIfAbsent(a, k -> new HashMap<>()).put("p", "for a");
        store.computeIfAbsent(b, k -> new HashMap<>()).put("p", "for b");

        assertEquals("for a", store.get(a).get("p"));
        assertEquals("for b", store.get(b).get("p"));
        assertEquals("for a", store.remove(a).get("p"));
        assertNull(store.get(a));
        assertEquals(1, store.size());
    }

    @Test
    void entriesOfCollectedEntitiesDisappear() throws InterruptedException {
        RawValueStore<Entity> store = new RawValueStore<>();
        for (int i = 0; i < 1_000; i++) {
            store.computeIfAbsent(new Entity("e" + i), k -> new HashMap<>()).put("p", "v");
        }
        Entity kept = new Entity("kept");
        store.computeIfAbsent(kept, k -> new HashMap<>());

        for (int attempt = 0; attempt < 50 && store.size() > 1; attempt++) {
            System.gc();
            Thread.sleep(20);
        }
        assertEquals(1, store.size(), "entries of unreachable entities are dropped");
        assertTrue(Objects.nonNull(store.get(kept)));
    }
}
