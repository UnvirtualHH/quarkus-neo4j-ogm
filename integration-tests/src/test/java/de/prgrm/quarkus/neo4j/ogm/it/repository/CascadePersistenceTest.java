package de.prgrm.quarkus.neo4j.ogm.it.repository;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Peer;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.ConstraintViolationRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.NotFoundRepositoryException;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Saving an entity graph: the root is written, related entities are only linked if they exist and created if
 * they do not, and the edges of the root's relationship fields are reconciled with the fields.
 */
@QuarkusTest
public class CascadePersistenceTest {

    @Inject
    Driver driver;

    @Inject
    PeerBaseRepository peers;

    @BeforeEach
    @AfterEach
    void clean() {
        run("MATCH (n:Peer) DETACH DELETE n");
    }

    @Test
    void existingTargetIsOnlyLinked() {
        peers.create(new Peer("bob", "Bob"));

        // a stub carrying only the id, as from a request body or a partial load
        Peer alice = new Peer("alice", "Alice");
        alice.setFriends(List.of(new Peer("bob", null)));
        peers.create(alice);

        assertEquals("Bob", single("MATCH (n:Peer {id: 'bob'}) RETURN n.name"), "the stub did not overwrite Bob");
        assertEquals(1L, single("MATCH (:Peer {id: 'alice'})-[:KNOWS]->(:Peer {id: 'bob'}) RETURN count(*)"));
    }

    @Test
    void changesToExistingTargetsAreNotSaved() {
        peers.create(new Peer("bob", "Bob"));
        Peer bob = peers.findById("bob");
        bob.setName("Robert");
        bob.setMentor(new Peer("carl", "Carl"));

        Peer alice = new Peer("alice", "Alice");
        alice.setFriends(List.of(bob));
        peers.create(alice);

        assertEquals("Bob", single("MATCH (n:Peer {id: 'bob'}) RETURN n.name"));
        assertEquals(0L, single("MATCH (n:Peer {id: 'carl'}) RETURN count(n)"),
                "relationships of an existing target are not touched");
    }

    @Test
    void newTargetsAreCreatedRecursively() {
        Peer carl = new Peer("carl", "Carl");
        Peer bob = new Peer("bob", "Bob");
        bob.setMentor(carl);
        Peer alice = new Peer("alice", "Alice");
        alice.setFriends(List.of(bob));

        Peer saved = peers.create(alice);

        assertSame(alice, saved, "the given instance is returned");
        assertEquals("Carl", single("MATCH (:Peer {id: 'bob'})-[:MENTORED_BY]->(c:Peer) RETURN c.name"));
        assertEquals(3L, single("MATCH (n:Peer) RETURN count(n)"));
    }

    @Test
    void updateReconcilesEdges() {
        peers.createAll(List.of(new Peer("bob", "Bob"), new Peer("carl", "Carl")));
        Peer alice = new Peer("alice", "Alice");
        alice.setNeighbours(List.of(new Peer("bob", null), new Peer("carl", null)));
        peers.create(alice);
        assertEquals(List.of("bob", "carl"), neighbours("alice"));

        alice.setNeighbours(List.of(new Peer("carl", null), new Peer("dave", "Dave")));
        peers.update(alice);
        assertEquals(List.of("carl", "dave"), neighbours("alice"));
        assertEquals(1L, single("MATCH (n:Peer {id: 'bob'}) RETURN count(n)"), "Bob is unlinked, not deleted");

        peers.update(alice);
        assertEquals(2L, single("MATCH (:Peer {id: 'alice'})-[r:NEAR]-() RETURN count(r)"), "idempotent");
    }

    @Test
    void unsetFieldKeepsEdgesEmptyFieldRemovesThem() {
        Peer alice = new Peer("alice", "Alice");
        alice.setNeighbours(List.of(new Peer("bob", "Bob")));
        peers.create(alice);

        Peer partial = new Peer("alice", "Alicia"); // relationship fields not loaded: null
        peers.update(partial);
        assertEquals(List.of("bob"), neighbours("alice"));
        assertEquals("Alicia", single("MATCH (n:Peer {id: 'alice'}) RETURN n.name"));

        partial.setNeighbours(new ArrayList<>());
        peers.update(partial);
        assertEquals(List.of(), neighbours("alice"));
    }

    @Test
    void sameNodeReachedTwiceIsCreatedOnce() {
        Peer a = new Peer("a", "A");
        a.setFriends(List.of(new Peer("shared", "first copy")));
        Peer b = new Peer("b", "B");
        b.setNeighbours(List.of(new Peer("shared", "second copy")));

        peers.createAll(List.of(a, b));

        assertEquals(1L, single("MATCH (n:Peer {id: 'shared'}) RETURN count(n)"));
        assertEquals(1L, single("MATCH (:Peer {id: 'a'})-[:KNOWS]->(:Peer {id: 'shared'}) RETURN count(*)"));
        assertEquals(1L, single("MATCH (:Peer {id: 'b'})-[:NEAR]-(:Peer {id: 'shared'}) RETURN count(*)"));
    }

    @Test
    void bothDirectionWritesTwoEdgesAndLoadsOnce() {
        Peer alice = new Peer("alice", "Alice");
        alice.setFriends(List.of(new Peer("bob", "Bob")));
        peers.create(alice);

        assertEquals(1L, single("MATCH (:Peer {id: 'alice'})-[:KNOWS]->(:Peer {id: 'bob'}) RETURN count(*)"));
        assertEquals(1L, single("MATCH (:Peer {id: 'bob'})-[:KNOWS]->(:Peer {id: 'alice'}) RETURN count(*)"));

        Peer loaded = peers.findById("alice");
        assertEquals(List.of("bob"), loaded.getFriends().stream().map(Peer::getId).toList());

        loaded.setFriends(List.of());
        peers.update(loaded);
        assertEquals(0L, single("MATCH (:Peer)-[r:KNOWS]-(:Peer) RETURN count(r)"));
    }

    @Test
    void undirectedWritesOneEdgeAndLoadsFromBothSides() {
        Peer alice = new Peer("alice", "Alice");
        alice.setNeighbours(List.of(new Peer("bob", "Bob")));
        peers.create(alice);

        assertEquals(1L, single("MATCH (:Peer)-[r:NEAR]->(:Peer) RETURN count(r)"));
        assertEquals(List.of("bob"), peers.findById("alice").getNeighbours().stream().map(Peer::getId).toList());
        assertEquals(List.of("alice"), peers.findById("bob").getNeighbours().stream().map(Peer::getId).toList());
    }

    @Test
    void incomingPointsToTheSource() {
        Peer boss = new Peer("boss", "Boss");
        boss.setReports(List.of(new Peer("dev", "Dev")));
        peers.create(boss);

        assertEquals(1L, single("MATCH (:Peer {id: 'dev'})-[:REPORTS_TO]->(:Peer {id: 'boss'}) RETURN count(*)"));
        assertEquals(List.of("dev"), peers.findById("boss").getReports().stream().map(Peer::getId).toList());
    }

    @Test
    void selfReference() {
        Peer narcissus = new Peer("n", "Narcissus");
        narcissus.setMentor(narcissus);
        narcissus.setFriends(List.of(narcissus));
        peers.create(narcissus);

        assertEquals(1L, single("MATCH (n:Peer {id: 'n'})-[:MENTORED_BY]->(n) RETURN count(*)"));
        Peer loaded = peers.findById("n");
        assertEquals("n", loaded.getMentor().getId());
    }

    @Test
    void relatedEntityWithoutIdIsRejected() {
        Peer alice = new Peer("alice", "Alice");
        alice.setFriends(List.of(new Peer(null, "Nobody")));

        assertThrows(IllegalStateException.class, () -> peers.create(alice));
        assertEquals(0L, single("MATCH (n:Peer) RETURN count(n)"), "nothing is written");
    }

    @Test
    void rootWithoutIdIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> peers.create(new Peer(null, "Nobody")));
        assertThrows(IllegalArgumentException.class, () -> peers.update(new Peer(null, "Nobody")));
        assertThrows(IllegalArgumentException.class, () -> peers.create(null));
    }

    @Test
    void creatingTheSameIdTwiceViolatesTheConstraint() {
        peers.create(new Peer("alice", "Alice"));
        assertThrows(ConstraintViolationRepositoryException.class, () -> peers.create(new Peer("alice", "Again")));
        assertEquals("Alice", single("MATCH (n:Peer {id: 'alice'}) RETURN n.name"));
    }

    @Test
    void updateOfMissingEntityWritesNothing() {
        Peer ghost = new Peer("ghost", "Ghost");
        ghost.setFriends(List.of(new Peer("orphan", "Orphan")));

        assertThrows(NotFoundRepositoryException.class, () -> peers.update(ghost));
        assertEquals(0L, single("MATCH (n:Peer) RETURN count(n)"), "no orphaned targets");
    }

    @Test
    void largeGraphIsWrittenInBatches() {
        int size = 2_500; // more than one statement batch
        List<Peer> chain = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            Peer peer = new Peer("p" + i, "Peer " + i);
            if (i > 0) {
                peer.setMentor(chain.get(i - 1));
            }
            chain.add(peer);
        }

        peers.createAll(chain);

        assertEquals((long) size, single("MATCH (n:Peer) RETURN count(n)"));
        assertEquals((long) size - 1, single("MATCH (:Peer)-[r:MENTORED_BY]->(:Peer) RETURN count(r)"));

        peers.deleteAllByIds(new ArrayList<>(chain.stream().map(Peer::getId).map(Object.class::cast).toList()));
        assertEquals(0L, single("MATCH (n:Peer) RETURN count(n)"));
    }

    @Test
    void mergeCreatesThenUpdates() {
        Peer alice = new Peer("alice", "Alice");
        peers.merge(alice);
        alice.setName("Alicia");
        alice.setFriends(List.of(new Peer("bob", "Bob")));
        peers.merge(alice);

        assertEquals("Alicia", single("MATCH (n:Peer {id: 'alice'}) RETURN n.name"));
        assertEquals(1L, single("MATCH (:Peer {id: 'alice'})-[:KNOWS]->(:Peer {id: 'bob'}) RETURN count(*)"));

        assertEquals(2, peers.mergeAllBatch(List.of(new Peer("alice", "A"), new Peer("zoe", "Zoe"))).size());
        assertEquals("A", single("MATCH (n:Peer {id: 'alice'}) RETURN n.name"));
        assertEquals(1L, single("MATCH (:Peer {id: 'alice'})-[:KNOWS]->() RETURN count(*)"), "batch keeps edges");
    }

    private List<String> neighbours(String id) {
        try (Session s = driver.session()) {
            return s.run("MATCH (:Peer {id: $id})-[:NEAR]-(m:Peer) RETURN m.id AS id ORDER BY id", Map.of("id", id))
                    .list(r -> r.get("id").asString());
        }
    }

    private Object single(String cypher) {
        try (Session s = driver.session()) {
            return s.run(cypher).single().get(0).asObject();
        }
    }

    private void run(String cypher) {
        try (Session s = driver.session()) {
            s.run(cypher).consume();
        }
    }
}
