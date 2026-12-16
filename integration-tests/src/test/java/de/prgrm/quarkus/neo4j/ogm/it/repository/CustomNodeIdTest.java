package de.prgrm.quarkus.neo4j.ogm.it.repository;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Gadget;
import de.prgrm.quarkus.neo4j.ogm.it.model.GadgetBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.GadgetBaseRepository;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Entities whose {@code @NodeId} is not named {@code id} and is not a String/UUID must work with all
 * id-based repository operations and relationship persistence.
 */
@QuarkusTest
class CustomNodeIdTest {

    @Inject
    Driver driver;

    @Inject
    GadgetBaseRepository repository;

    @Inject
    GadgetBaseReactiveRepository reactiveRepository;

    @BeforeEach
    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n:Gadget) DETACH DELETE n").consume();
        }
    }

    @Test
    void imperativeCrudByLongId() {
        repository.create(gadget(1L, "phone"));

        assertTrue(repository.existsById(1L));
        assertEquals("phone", repository.findById(1L).getName());

        Gadget g = repository.findById(1L);
        g.setName("smartphone");
        repository.update(g);
        assertEquals("smartphone", repository.findById(1L).getName());

        repository.deleteById(1L);
        assertFalse(repository.existsById(1L));
    }

    @Test
    void reactiveCrudByLongId() {
        reactiveRepository.create(gadget(2L, "watch")).await().indefinitely();

        assertTrue(reactiveRepository.existsById(2L).await().indefinitely());
        assertEquals("watch", reactiveRepository.findById(2L).await().indefinitely().getName());

        reactiveRepository.deleteById(2L).await().indefinitely();
        assertFalse(reactiveRepository.existsById(2L).await().indefinitely());
    }

    @Test
    void imperativeRelationshipsWithLongId() {
        Gadget phone = gadget(10L, "phone");
        phone.setParts(new ArrayList<>(List.of(gadget(11L, "battery"), gadget(12L, "screen"))));
        repository.create(phone);

        Gadget loaded = repository.findById(10L);
        assertNotNull(loaded.getParts());
        assertEquals(2, loaded.getParts().size());
    }

    @Test
    void reactiveRelationshipsWithLongId() {
        Gadget phone = gadget(20L, "phone");
        phone.setParts(new ArrayList<>(List.of(gadget(21L, "battery"))));
        reactiveRepository.create(phone).await().indefinitely();

        Gadget loaded = reactiveRepository.findById(20L).await().indefinitely();
        assertNotNull(loaded.getParts());
        assertEquals(1, loaded.getParts().size());
    }

    private static Gadget gadget(long serial, String name) {
        Gadget g = new Gadget();
        g.setSerial(serial);
        g.setName(name);
        return g;
    }
}
