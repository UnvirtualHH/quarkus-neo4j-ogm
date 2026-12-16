package de.prgrm.quarkus.neo4j.ogm.it.repository;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;
import org.neo4j.driver.exceptions.Neo4jException;

import de.prgrm.quarkus.neo4j.ogm.it.model.GadgetBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.GadgetBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.ConstraintViolationRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.RepositoryException;
import io.quarkus.test.junit.QuarkusTest;

/**
 * The blocking and the reactive API report failures with the same exception hierarchy
 * ({@code de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors}), with the driver exception as direct cause.
 */
@QuarkusTest
public class ExceptionTranslationTest {

    private static final String CONSTRAINT = "ExceptionTranslationTest_serial";

    @Inject
    GadgetBaseRepository gadgets;

    @Inject
    GadgetBaseReactiveRepository reactiveGadgets;

    @Inject
    Driver driver;

    @BeforeEach
    void constraint() {
        run("MATCH (n:Gadget) DETACH DELETE n");
        run("CREATE CONSTRAINT " + CONSTRAINT + " IF NOT EXISTS FOR (n:Gadget) REQUIRE n.serial IS UNIQUE");
        run("CREATE (:Gadget {serial: 1})");
    }

    @AfterEach
    void clean() {
        run("DROP CONSTRAINT " + CONSTRAINT + " IF EXISTS");
        run("MATCH (n:Gadget) DETACH DELETE n");
    }

    @Test
    void syntaxErrorBlocking() {
        RepositoryException e = assertThrows(RepositoryException.class,
                () -> gadgets.query("MATCH (n:Gadget RETURN n", Map.of()));
        assertSyntaxError(e);
    }

    @Test
    void syntaxErrorReactive() {
        RepositoryException e = assertThrows(RepositoryException.class,
                () -> reactiveGadgets.query("MATCH (n:Gadget RETURN n", Map.of()).collect().asList().await()
                        .indefinitely());
        assertSyntaxError(e);
    }

    @Test
    void constraintViolationBlocking() {
        RepositoryException e = assertThrows(RepositoryException.class,
                () -> gadgets.execute("CREATE (:Gadget {serial: 1})", Map.of()));
        assertInstanceOf(ConstraintViolationRepositoryException.class, e);
        assertInstanceOf(Neo4jException.class, e.getCause());
    }

    @Test
    void constraintViolationReactive() {
        RepositoryException e = assertThrows(RepositoryException.class,
                () -> reactiveGadgets.executeScalar("CREATE (n:Gadget {serial: 1}) RETURN n", Map.of(), r -> r)
                        .await().indefinitely());
        assertInstanceOf(ConstraintViolationRepositoryException.class, e);
        assertInstanceOf(Neo4jException.class, e.getCause(), "translated once, not nested");
    }

    private static void assertSyntaxError(RepositoryException e) {
        assertEquals(RepositoryException.class, e.getClass());
        assertTrue(e.getMessage().contains("SyntaxError"), e.getMessage());
        assertInstanceOf(Neo4jException.class, e.getCause(), "translated once, not nested");
    }

    private void run(String cypher) {
        try (Session s = driver.session()) {
            s.run(cypher).consume();
        }
    }
}
