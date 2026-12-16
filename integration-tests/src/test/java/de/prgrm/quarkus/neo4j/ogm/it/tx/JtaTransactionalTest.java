package de.prgrm.quarkus.neo4j.ogm.it.tx;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Person;
import de.prgrm.quarkus.neo4j.ogm.it.service.JtaAnnotatedService;
import io.quarkus.test.junit.QuarkusTest;

/**
 * {@code jakarta.transaction.Transactional} still groups repository operations into one Neo4j
 * transaction, but the transaction is only begun when Neo4j is actually used.
 */
@QuarkusTest
public class JtaTransactionalTest {

    @Inject
    Driver driver;

    @Inject
    JtaAnnotatedService service;

    @BeforeEach
    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n:Person) DETACH DELETE n").consume();
        }
    }

    @Test
    void methodWithoutNeo4jOpensNoTransaction() {
        assertEquals(0L, openTransactions(), "precondition");

        long during = service.withoutNeo4j(this::openTransactions);

        assertEquals(0L, during, "no Neo4j transaction is begun for a method that does not use Neo4j");
    }

    @Test
    void operationsAreCommittedTogether() {
        service.createBoth(person("a"), person("b"));

        assertEquals(2L, persons());
    }

    @Test
    void operationsAreRolledBackTogether() {
        assertThrows(IllegalStateException.class, () -> service.createBothThenFail(person("a"), person("b")));

        assertEquals(0L, persons());
    }

    private static Person person(String name) {
        Person p = new Person();
        p.setId(UUID.randomUUID());
        p.setName(name);
        return p;
    }

    private long persons() {
        try (Session s = driver.session()) {
            return s.run("MATCH (n:Person) RETURN count(n)").single().get(0).asLong();
        }
    }

    /**
     * Open transactions on the server, except the one running this check.
     */
    private long openTransactions() {
        try (Session s = driver.session()) {
            return s.run("SHOW TRANSACTIONS YIELD currentQuery "
                    + "WHERE NOT currentQuery STARTS WITH 'SHOW TRANSACTIONS' RETURN count(*) AS n")
                    .single().get("n").asLong();
        }
    }
}
