package de.prgrm.quarkus.neo4j.ogm.it.schema;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;
import org.neo4j.driver.exceptions.ClientException;

import de.prgrm.quarkus.neo4j.ogm.runtime.schema.IdConstraintInitializer;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;

/**
 * {@code quarkus.neo4j-ogm.create-id-constraints=true} creates a unique constraint on the id property of
 * every entity at startup.
 */
@QuarkusTest
@TestProfile(IdConstraintTest.ConstraintsEnabled.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class IdConstraintTest {

    public static class ConstraintsEnabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("quarkus.neo4j-ogm.create-id-constraints", "true");
        }
    }

    /** One per @NodeEntity in the integration tests. */
    private static final int ENTITY_LABELS = 11;

    @Inject
    Driver driver;

    @Inject
    IdConstraintInitializer initializer;

    @AfterEach
    void cleanGadgets() {
        run("MATCH (n:Gadget) DETACH DELETE n");
    }

    /** The other tests run without the constraints. */
    @AfterAll
    void dropConstraints() {
        for (String name : constraintNames()) {
            run("DROP CONSTRAINT `" + name + "` IF EXISTS");
        }
    }

    @Test
    @Order(1)
    void constraintsAreCreatedAtStartup() {
        List<String> names = constraintNames();
        assertEquals(ENTITY_LABELS, names.size(), names.toString());
        assertTrue(names.contains("Gadget_serial_unique"), names.toString());
        assertTrue(names.contains("Person_id_unique"), names.toString());

        try (Session s = driver.session()) {
            var gadget = s.run("SHOW CONSTRAINTS YIELD name, labelsOrTypes, properties "
                    + "WHERE name = 'Gadget_serial_unique' RETURN labelsOrTypes, properties").single();
            assertEquals(List.of("Gadget"), gadget.get("labelsOrTypes").asList());
            assertEquals(List.of("serial"), gadget.get("properties").asList());
        }
    }

    @Test
    @Order(2)
    void duplicateIdIsRejected() {
        run("CREATE (:Gadget {serial: 4711, name: 'first'})");
        ClientException e = assertThrows(ClientException.class,
                () -> run("CREATE (:Gadget {serial: 4711, name: 'second'})"));
        assertTrue(e.getMessage().contains("4711"), e.getMessage());
    }

    @Test
    @Order(3)
    void creatingAgainIsANoOp() {
        assertEquals(ENTITY_LABELS, initializer.createConstraints().size());
        assertEquals(ENTITY_LABELS, constraintNames().size());
    }

    @Test
    @Order(4)
    void existingDuplicatesAreReported() {
        run("DROP CONSTRAINT Gadget_serial_unique");
        run("CREATE (:Gadget {serial: 4711}), (:Gadget {serial: 4711})");

        IllegalStateException e = assertThrows(IllegalStateException.class, initializer::createConstraints);
        assertTrue(e.getMessage().contains("create-id-constraints"), e.getMessage());
        assertFalse(constraintNames().contains("Gadget_serial_unique"));

        run("MATCH (n:Gadget) DETACH DELETE n");
        initializer.createConstraints();
        assertTrue(constraintNames().contains("Gadget_serial_unique"));
    }

    private List<String> constraintNames() {
        try (Session s = driver.session()) {
            return s.run("SHOW CONSTRAINTS YIELD name WHERE name ENDS WITH '_unique' RETURN name ORDER BY name")
                    .list(r -> r.get("name").asString());
        }
    }

    private void run(String cypher) {
        try (Session s = driver.session()) {
            s.run(cypher).consume();
        }
    }
}
