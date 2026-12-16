package de.prgrm.quarkus.neo4j.ogm.it.repository;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Peer;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.ConstraintViolationRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.NotFoundRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.mutiny.Uni;

/**
 * The reactive repository writes an entity graph atomically in one transaction, reads relationships in the
 * caller's transaction and reports invalid input as failure.
 */
@QuarkusTest
public class ReactiveCascadePersistenceTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Inject
    Driver driver;

    @Inject
    PeerBaseReactiveRepository peers;

    @Inject
    ReactiveTransactionManager txManager;

    @BeforeEach
    @AfterEach
    void clean() {
        run("MATCH (n:Peer) DETACH DELETE n");
    }

    @Test
    void graphIsWrittenWithLinkSemantics() {
        await(peers.create(new Peer("bob", "Bob")));
        Peer alice = new Peer("alice", "Alice");
        alice.setFriends(List.of(new Peer("bob", null), new Peer("carl", "Carl")));
        alice.setNeighbours(List.of(new Peer("dave", "Dave")));

        assertSame(alice, await(peers.create(alice)));

        assertEquals("Bob", single("MATCH (n:Peer {id: 'bob'}) RETURN n.name"));
        assertEquals("Carl", single("MATCH (n:Peer {id: 'carl'}) RETURN n.name"));
        assertEquals(4L, single("MATCH (:Peer)-[r:KNOWS]->(:Peer) RETURN count(r)"), "BOTH: two edges per friend");
        assertEquals(1L, single("MATCH (:Peer)-[r:NEAR]->(:Peer) RETURN count(r)"));

        Peer loaded = await(peers.findById("alice"));
        assertEquals(List.of("bob", "carl"), loaded.getFriends().stream().map(Peer::getId).sorted().toList());

        loaded.setFriends(List.of(new Peer("carl", null)));
        await(peers.update(loaded));
        assertEquals(2L, single("MATCH (:Peer)-[r:KNOWS]->(:Peer) RETURN count(r)"));
    }

    @Test
    void failedWriteLeavesNothingBehind() {
        await(peers.create(new Peer("taken", "Taken")));
        Peer root = new Peer("taken", "Again");
        root.setFriends(List.of(new Peer("orphan", "Orphan")));

        assertThrows(ConstraintViolationRepositoryException.class, () -> await(peers.create(root)));
        assertEquals(0L, single("MATCH (n:Peer {id: 'orphan'}) RETURN count(n)"));
    }

    @Test
    void transactionCommitsOnSuccess() {
        Peer alice = new Peer("alice", "Alice");
        alice.setFriends(List.of(new Peer("bob", "Bob")));

        // written and read back with relationships inside the same, still uncommitted transaction
        Peer read = await(txManager.inTransaction(ctx -> peers.create(ctx, alice)
                .chain(() -> peers.findById(ctx, "alice"))));

        assertEquals(List.of("bob"), read.getFriends().stream().map(Peer::getId).toList());
        assertEquals(2L, single("MATCH (n:Peer) RETURN count(n)"));
    }

    @Test
    void transactionRollsBackOnFailure() {
        assertThrows(IllegalStateException.class, () -> await(txManager.inTransaction(
                ctx -> peers.create(ctx, new Peer("alice", "Alice"))
                        .chain(() -> Uni.createFrom().failure(new IllegalStateException("boom"))))));
        assertEquals(0L, single("MATCH (n:Peer) RETURN count(n)"));
    }

    @Test
    void transactionRollsBackOnCancellation() throws Exception {
        AtomicBoolean written = new AtomicBoolean();
        var cancellable = txManager.inTransaction(ctx -> peers.create(ctx, new Peer("alice", "Alice"))
                .invoke(() -> written.set(true))
                .chain(() -> Uni.createFrom().nothing()))
                .subscribe().with(item -> fail("must not complete"), failure -> fail(failure));

        long deadline = System.currentTimeMillis() + TIMEOUT.toMillis();
        while (!written.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(written.get());
        cancellable.cancel();

        // the rollback runs asynchronously after the cancellation
        long count = -1;
        while (System.currentTimeMillis() < deadline) {
            count = (long) single("MATCH (n:Peer) RETURN count(n)");
            if (count == 0) {
                break;
            }
            Thread.sleep(20);
        }
        assertEquals(0L, count);
    }

    @Test
    void missingAndNullIds() {
        assertThrows(NotFoundRepositoryException.class, () -> await(peers.findById("missing")));
        assertTrue(await(peers.findByIdOptional("missing")).isEmpty());
        assertFalse(await(peers.existsById("missing")));

        // invalid input fails the Uni instead of throwing at assembly time
        Uni<Peer> byNull = peers.findById(null);
        assertThrows(NotFoundRepositoryException.class, () -> await(byNull));
        Uni<Peer> createNull = peers.create(null);
        assertThrows(IllegalArgumentException.class, () -> await(createNull));
        Uni<Peer> updateWithoutId = peers.update(new Peer(null, "x"));
        assertThrows(IllegalArgumentException.class, () -> await(updateWithoutId));
        await(peers.deleteById(null));
    }

    @Test
    void updateOfMissingEntityWritesNothing() {
        Peer ghost = new Peer("ghost", "Ghost");
        ghost.setFriends(List.of(new Peer("orphan", "Orphan")));

        assertThrows(NotFoundRepositoryException.class, () -> await(peers.update(ghost)));
        assertEquals(0L, single("MATCH (n:Peer) RETURN count(n)"));
    }

    @Test
    void writeScalarIsCommitted() {
        String id = await(peers.executeScalar("CREATE (n:Peer {id: 'scalar'}) RETURN n.id AS id", Map.of(),
                r -> r.get("id").asString()));
        assertEquals("scalar", id);
        assertEquals(1L, single("MATCH (n:Peer {id: 'scalar'}) RETURN count(n)"));

        assertNull(await(peers.executeScalar("MATCH (n:Peer {id: 'none'}) RETURN n.id AS id", Map.of(),
                r -> r.get("id").asString())));
    }

    @Test
    void writeQueryEmittingSeveralRowsIsCommittedCompletely() {
        await(peers.executeQuery("UNWIND range(1, 5) AS i CREATE (n:Peer {id: 'q' + i}) RETURN n", Map.of())
                .select().first().collect().asList());
        assertEquals(5L, single("MATCH (n:Peer) RETURN count(n)"), "taking one item does not roll back");
    }

    @Test
    void pagedReadsCountAndContentTogether() {
        await(peers.createAllBatch(List.of(new Peer("a", "A"), new Peer("b", "B"), new Peer("c", "C"))));
        var page = await(peers.findAllPaged(de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable.of(1, 2),
                de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable.by(
                        de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sort.asc("id"))));
        assertEquals(3, page.totalElements());
        assertEquals(List.of("c"), page.content().stream().map(Peer::getId).toList());
        assertEquals(2, page.totalPages());
    }

    private static <T> T await(Uni<T> uni) {
        return uni.await().atMost(TIMEOUT);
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
