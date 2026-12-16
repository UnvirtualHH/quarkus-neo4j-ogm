package de.prgrm.quarkus.neo4j.ogm.it.query;

import static org.junit.jupiter.api.Assertions.*;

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
import de.prgrm.quarkus.neo4j.ogm.it.model.GadgetKind;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Enum parameters of {@code @Query} methods are passed the way the entity stores the enum: by name, or by
 * ordinal for {@code @Enumerated(EnumType.ORDINAL)} fields. Enum fields without {@code @Enumerated} are stored
 * by name.
 */
@QuarkusTest
public class EnumQueryParameterTest {

    @Inject
    GadgetBaseRepository gadgets;

    @Inject
    GadgetBaseReactiveRepository reactiveGadgets;

    @Inject
    Driver driver;

    @BeforeEach
    void data() {
        clean();
        gadgets.create(gadget(1L, GadgetKind.TOOL, GadgetKind.DEVICE));
        gadgets.create(gadget(2L, GadgetKind.TOY, GadgetKind.TOOL));
        gadgets.create(gadget(3L, null, null));
    }

    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n:Gadget) DETACH DELETE n").consume();
        }
    }

    @Test
    void enumsAreStoredByNameAndOrdinal() {
        try (Session s = driver.session()) {
            var r = s.run("MATCH (n:Gadget {serial: 1}) RETURN n.kind AS kind, n.grade AS grade").single();
            assertEquals("TOOL", r.get("kind").asString());
            assertEquals(GadgetKind.DEVICE.ordinal(), r.get("grade").asInt());
        }
    }

    @Test
    void enumWithoutAnnotationIsStoredByName() {
        try (Session s = driver.session()) {
            assertEquals("TOY", s.run("MATCH (n:Gadget {serial: 2}) RETURN n.category AS c").single().get("c").asString());
        }
        assertEquals(GadgetKind.TOY, gadgets.findById(2L).getCategory());
        assertNull(gadgets.findById(3L).getCategory());
        assertEquals(List.of(2L), serials(gadgets.findByCategory(GadgetKind.TOY)));
        assertEquals(List.of(1L), serials(reactiveGadgets.findByCategory(GadgetKind.TOOL).await().indefinitely()));
    }

    @Test
    void parameterOfNameStoredEnum() {
        assertEquals(List.of(1L), serials(gadgets.findByKind(GadgetKind.TOOL)));
        assertEquals(List.of(2L), serials(gadgets.findByKind(GadgetKind.TOY)));
        assertEquals(List.of(), serials(gadgets.findByKind(GadgetKind.DEVICE)));
    }

    @Test
    void parameterOfOrdinalStoredEnum() {
        assertEquals(List.of(1L), serials(gadgets.findByGrade(GadgetKind.DEVICE)));
        assertEquals(List.of(2L), serials(gadgets.findByGrade(GadgetKind.TOOL)));
    }

    @Test
    void parameterWithExplicitEnumType() {
        assertEquals(List.of(2L), serials(gadgets.findByKindParam(GadgetKind.TOY)));
    }

    @Test
    void nullEnumParameter() {
        assertEquals(List.of(), serials(gadgets.findByKind(null)));
        assertEquals(List.of(), serials(gadgets.findByGrade(null)));
    }

    @Test
    void reactiveEnumParameters() {
        assertEquals(List.of(1L), serials(reactiveGadgets.findByKind(GadgetKind.TOOL).await().indefinitely()));
        assertEquals(List.of(1L), serials(reactiveGadgets.findByGrade(GadgetKind.DEVICE).await().indefinitely()));
    }

    @Test
    void enumsAreMappedBack() {
        Gadget g = gadgets.findById(1L);
        assertEquals(GadgetKind.TOOL, g.getKind());
        assertEquals(GadgetKind.DEVICE, g.getGrade());
        Gadget empty = gadgets.findById(3L);
        assertNull(empty.getKind());
        assertNull(empty.getGrade());
    }

    private static Gadget gadget(long serial, GadgetKind kind, GadgetKind grade) {
        Gadget g = new Gadget();
        g.setSerial(serial);
        g.setName("Gadget-" + serial);
        g.setKind(kind);
        g.setGrade(grade);
        g.setCategory(kind);
        return g;
    }

    private static List<Long> serials(List<Gadget> gadgets) {
        return gadgets.stream().map(Gadget::getSerial).sorted().toList();
    }
}
