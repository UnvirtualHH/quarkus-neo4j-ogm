package de.prgrm.quarkus.neo4j.ogm.it.repository;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;
import org.neo4j.driver.exceptions.TransientException;

import de.prgrm.quarkus.neo4j.ogm.it.model.FailOnceConverter;
import de.prgrm.quarkus.neo4j.ogm.it.model.RetryProbe;
import de.prgrm.quarkus.neo4j.ogm.it.model.RetryProbeBaseRepository;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Blocking repository operations run as managed transactions (executeRead / executeWrite):
 * <ul>
 * <li>transient failures are retried by the driver, and a retried attempt starts with a clean traversal
 * state (otherwise relationships would be skipped as "already loaded"): the failure happens after the root
 * has been marked as visited;</li>
 * <li>writes convert the entities before the transaction, so a failing conversion writes nothing;</li>
 * <li>reads run with access mode READ, so they can be routed to followers in a cluster.</li>
 * </ul>
 */
@QuarkusTest
public class ManagedTransactionTest {

    @Inject
    Driver driver;

    @Inject
    RetryProbeBaseRepository repository;

    @BeforeEach
    @AfterEach
    void clean() {
        FailOnceConverter.disarm();
        try (Session s = driver.session()) {
            s.run("MATCH (n:RetryProbe) DETACH DELETE n").consume();
        }
    }

    @Test
    void failingConversionWritesNothing() {
        RetryProbe target = new RetryProbe("target", FailOnceConverter.TRIGGER, null);
        RetryProbe source = new RetryProbe("source", "ok", List.of(target));

        // Entities are converted before the write transaction starts: a failing converter is reported to the
        // caller (it is not a database error, so it is not retried) and nothing is written.
        FailOnceConverter.failNextWrite();
        assertThrows(TransientException.class, () -> repository.create(source));

        assertFalse(FailOnceConverter.pending(), "the simulated failure was triggered");
        assertEquals(0L, count("MATCH (n:RetryProbe) RETURN count(n)"));

        repository.create(source);
        assertEquals(1L, count("MATCH (:RetryProbe {id: 'source'})-[:LINKS]->(:RetryProbe {id: 'target'}) RETURN count(*)"));
        assertEquals(2L, count("MATCH (n:RetryProbe) RETURN count(n)"));
    }

    @Test
    void readIsRetriedWithCleanTraversalState() {
        try (Session s = driver.session()) {
            s.run("CREATE (:RetryProbe {id: 'source', marker: 'ok'})-[:LINKS]->"
                    + "(:RetryProbe {id: 'target', marker: $trigger})", Map.of("trigger", FailOnceConverter.TRIGGER))
                    .consume();
        }

        // The target is mapped after the source has been marked as visited: the first attempt fails there,
        // the retry must load the relationship again.
        FailOnceConverter.failNextRead();
        RetryProbe source = repository.findById("source");

        assertFalse(FailOnceConverter.pending(), "the simulated failure was triggered");
        assertNotNull(source.getLinks());
        assertEquals(1, source.getLinks().size());
        assertEquals("target", source.getLinks().getFirst().getId());
    }

    @Test
    void readsRunInReadAccessMode() {
        Exception e = assertThrows(Exception.class,
                () -> repository.queryScalar("CREATE (n:RetryProbe {id: 'x'}) RETURN 1 AS one", r -> r.get("one").asInt()));
        assertTrue(rootMessage(e).toLowerCase().contains("read"), rootMessage(e));
        assertEquals(0L, count("MATCH (n:RetryProbe) RETURN count(n)"));

        Integer created = repository.executeScalar("CREATE (n:RetryProbe {id: 'x'}) RETURN 1 AS one", Map.of(),
                r -> r.get("one").asInt());
        assertEquals(1, created);
    }

    private long count(String cypher) {
        try (Session s = driver.session()) {
            return s.run(cypher).single().get(0).asLong();
        }
    }

    private static String rootMessage(Throwable t) {
        StringBuilder messages = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            messages.append(c.getMessage()).append(" | ");
        }
        return messages.toString();
    }
}
