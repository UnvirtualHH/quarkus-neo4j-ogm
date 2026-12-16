package de.prgrm.quarkus.neo4j.ogm.it.query;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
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
import de.prgrm.quarkus.neo4j.ogm.it.model.PersonBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter.Operator;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Regression tests for generated {@code @Query} methods and {@link Filter}:
 * <ul>
 * <li>{@code null} parameters and more than ten parameters (formerly {@code Map.of});</li>
 * <li>reactive {@code LIST} and transactional {@code VOID} queries (did not compile);</li>
 * <li>{@code Filter} EQ/NE on non-string values (formerly {@code toLower} type error) and with {@code null}.</li>
 * </ul>
 */
@QuarkusTest
public class QueryParameterAndFilterTest {

    @Inject
    Driver driver;

    @Inject
    GadgetBaseRepository gadgets;

    @Inject
    GadgetBaseReactiveRepository reactiveGadgets;

    @Inject
    PersonBaseRepository persons;

    @BeforeEach
    void data() {
        clean();
        try (Session s = driver.session()) {
            s.run("UNWIND range(1, 12) AS i CREATE (:Gadget {serial: i, name: 'Gadget-' + i})").consume();
            s.run("CREATE (:Gadget {serial: 13})").consume();
        }
    }

    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n:Gadget) DETACH DELETE n").consume();
        }
    }

    // ------------------------------------------------------------------ @Query parameters

    @Test
    void nullParameterIsPassedAsNull() {
        assertEquals(13, gadgets.findByOptionalName(null).size());
        assertEquals(List.of(3L), serials(gadgets.findByOptionalName("Gadget-3")));
    }

    @Test
    void reactiveListQueryWithNullParameter() {
        assertEquals(13, reactiveGadgets.findByOptionalName(null).await().atMost(Duration.ofSeconds(30)).size());
        assertEquals(List.of(3L),
                serials(reactiveGadgets.findByOptionalName("Gadget-3").await().atMost(Duration.ofSeconds(30))));
    }

    @Test
    void moreThanTenParameters() {
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L),
                serials(gadgets.findByElevenSerials(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L)));
        assertEquals(List.of(1L, 11L),
                serials(gadgets.findByElevenSerials(1L, null, null, null, null, null, null, null, null, null, 11L)));
    }

    @Test
    void nullUuidParameterDoesNotThrow() {
        assertNull(persons.findByUUID(null));
    }

    @Test
    void reactiveTransactionalVoidQuery() {
        reactiveGadgets.renameAll("renamed").await().atMost(Duration.ofSeconds(30));

        assertEquals(13, gadgets.findByOptionalName("renamed").size());
    }

    // ------------------------------------------------------------------ Filter

    @Test
    void filterEqualsOnNumberDoesNotLowercase() {
        assertEquals(List.of(2L), serials(page(Filter.by("serial", Operator.EQ, 2L))));
        assertEquals(12, page(Filter.by("serial", Operator.NE, 2L)).size());
    }

    @Test
    void filterEqualsOnStringIsCaseInsensitive() {
        assertEquals(List.of(4L), serials(page(Filter.by("name", Operator.EQ, "GADGET-4"))));
        assertEquals(List.of(4L), serials(page(Filter.by("name", Operator.CONTAINS, "ADGET-4"))));
    }

    @Test
    void filterEqualsNullMeansIsNull() {
        assertEquals(List.of(13L), serials(page(Filter.by("name", Operator.EQ, (Object) null))));
        assertEquals(12, page(Filter.by("name", Operator.NE, (Object) null)).size());
    }

    @Test
    void filterCypherForNonStringValues() {
        Filter.CypherFragment fragment = Filter.by("serial", Operator.EQ, 2L)
                .add("active", Operator.NE, true)
                .add("name", Operator.EQ, "x")
                .toCypher("n");

        assertEquals("WHERE n.serial = $serial_0 AND n.active <> $active_1 AND toLower(n.name) = toLower($name_2)",
                fragment.clause());
    }

    private List<Gadget> page(Filter filter) {
        return gadgets.queryPaged("MATCH (n:Gadget)", filter, Pageable.of(0, 100), null).content();
    }

    private static List<Long> serials(List<Gadget> list) {
        return list.stream().map(Gadget::getSerial).sorted().toList();
    }
}
