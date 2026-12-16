package de.prgrm.quarkus.neo4j.ogm.it.relationship;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Person;
import de.prgrm.quarkus.neo4j.ogm.it.model.PersonBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.PersonBaseRepository;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Regression tests for relationship traversal and persistence:
 * <ul>
 * <li>{@code @Relationship(maxDepth)} must be honoured (imperative and reactive)</li>
 * <li>the reactive visitor state must not leak between calls</li>
 * <li>relationships beyond the depth limit must stay untouched on update (no data loss)</li>
 * <li>cyclic object graphs must not overflow the stack on persist</li>
 * </ul>
 * {@code Person.following} uses the default {@code maxDepth = 3}.
 */
@QuarkusTest
public class RelationshipTraversalRegressionTest {

    private static final int DECLARED_MAX_DEPTH = 3;

    @Inject
    Driver driver;

    @Inject
    PersonBaseRepository repository;

    @Inject
    PersonBaseReactiveRepository reactiveRepository;

    @BeforeEach
    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n) DETACH DELETE n").consume();
        }
    }

    @Test
    void imperativeLoadHonoursMaxDepth() {
        List<String> ids = createFollowsChain(10);

        Person root = repository.findById(ids.get(0));

        assertEquals(DECLARED_MAX_DEPTH, loadedDepth(root));
    }

    @Test
    void reactiveLoadHonoursMaxDepth() {
        List<String> ids = createFollowsChain(10);

        Person root = reactiveRepository.findById(ids.get(0)).await().indefinitely();

        assertEquals(DECLARED_MAX_DEPTH, loadedDepth(root));
    }

    @Test
    void reactiveRepeatedLoadsReturnRelations() {
        List<String> ids = createFollowsChain(3);

        Person first = reactiveRepository.findById(ids.get(0)).await().indefinitely();
        Person second = reactiveRepository.findById(ids.get(0)).await().indefinitely();

        assertEquals(2, loadedDepth(first));
        assertEquals(2, loadedDepth(second), "visitor state must not leak between calls");
    }

    @Test
    void relationsBeyondDepthLimitAreNotMaterialisedAsEmpty() {
        List<String> ids = createFollowsChain(10);

        Person node = repository.findById(ids.get(0));
        for (int i = 0; i < DECLARED_MAX_DEPTH; i++) {
            node = node.getFollowing().get(0);
        }

        assertNull(node.getFollowing(), "unloaded relations must stay null, not an empty list");
    }

    @Test
    void imperativeUpdateAfterLoadKeepsEdgesBeyondDepthLimit() {
        List<String> ids = createFollowsChain(10);
        long before = followsEdges();

        Person root = repository.findById(ids.get(0));
        root.setName("renamed");
        repository.update(root);

        assertEquals(before, followsEdges());
    }

    @Test
    void reactiveUpdateAfterLoadKeepsEdgesBeyondDepthLimit() {
        List<String> ids = createFollowsChain(10);
        long before = followsEdges();

        Person root = reactiveRepository.findById(ids.get(0)).await().indefinitely();
        root.setName("renamed");
        reactiveRepository.update(root).await().indefinitely();

        assertEquals(before, followsEdges());
    }

    @Test
    void reactiveRepeatedRelationshipUpdatesArePersisted() {
        Person alice = person("Alice");
        Person bob = person("Bob");
        Person carol = person("Carol");
        reactiveRepository.create(bob).await().indefinitely();
        reactiveRepository.create(carol).await().indefinitely();
        reactiveRepository.create(alice).await().indefinitely();

        alice.setFollowing(new ArrayList<>(List.of(bob)));
        reactiveRepository.update(alice).await().indefinitely();
        alice.setFollowing(new ArrayList<>(List.of(carol)));
        reactiveRepository.update(alice).await().indefinitely();

        Person reloaded = reactiveRepository.findById(alice.getId()).await().indefinitely();
        assertEquals(1, reloaded.getFollowing().size());
        assertEquals("Carol", reloaded.getFollowing().get(0).getName());
    }

    @Test
    void imperativeCreateWithCyclicObjectGraph() {
        Person a = person("a");
        Person b = person("b");
        a.setFollowing(new ArrayList<>(List.of(b)));
        b.setFollowing(new ArrayList<>(List.of(a)));

        assertDoesNotThrow(() -> repository.create(a));

        assertEquals(2, followsEdges());
        assertTrue(repository.existsById(b.getId()));
    }

    @Test
    void reactiveCreateWithCyclicObjectGraph() {
        Person a = person("a");
        Person b = person("b");
        a.setFollowing(new ArrayList<>(List.of(b)));
        b.setFollowing(new ArrayList<>(List.of(a)));

        assertDoesNotThrow(() -> reactiveRepository.create(a).await().indefinitely());

        assertEquals(2, followsEdges());
    }

    // ------------------------------------------------------------------

    private static Person person(String name) {
        Person p = new Person();
        p.setId(UUID.randomUUID());
        p.setName(name);
        return p;
    }

    /** Creates P0 -follows-> P1 -follows-> ... -> P(n-1) and returns the ids in order. */
    private List<String> createFollowsChain(int n) {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ids.add(UUID.randomUUID().toString());
        }
        try (Session s = driver.session()) {
            s.run("UNWIND range(0, size($ids) - 1) AS i CREATE (:Person {id: $ids[i], name: 'P' + i})",
                    Map.of("ids", ids)).consume();
            s.run("UNWIND range(0, size($ids) - 2) AS i "
                    + "MATCH (a:Person {id: $ids[i]}), (b:Person {id: $ids[i + 1]}) CREATE (a)-[:follows]->(b)",
                    Map.of("ids", ids)).consume();
        }
        return ids;
    }

    private long followsEdges() {
        try (Session s = driver.session()) {
            return s.run("MATCH ()-[r:follows]->() RETURN count(r) AS c").single().get("c").asLong();
        }
    }

    private static int loadedDepth(Person p) {
        int depth = 0;
        while (p.getFollowing() != null && !p.getFollowing().isEmpty()) {
            p = p.getFollowing().get(0);
            depth++;
        }
        return depth;
    }
}
