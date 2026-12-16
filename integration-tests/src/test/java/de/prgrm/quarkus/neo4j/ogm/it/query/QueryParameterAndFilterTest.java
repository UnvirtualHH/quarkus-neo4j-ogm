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
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Paged;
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
    void filterEqualsOnStringIsExact() {
        assertEquals(List.of(4L), serials(page(Filter.by("name", Operator.EQ, "Gadget-4"))));
        assertEquals(List.of(), serials(page(Filter.by("name", Operator.EQ, "GADGET-4"))));
        assertEquals(11, page(Filter.by("name", Operator.NE, "Gadget-4")).size(), "null names never compare");
    }

    @Test
    void filterIgnoreCaseOperators() {
        assertEquals(List.of(4L), serials(page(Filter.by("name", Operator.EQ_IGNORE_CASE, "GADGET-4"))));
        assertEquals(11, page(Filter.by("name", Operator.NE_IGNORE_CASE, "GADGET-4")).size());
        assertEquals(List.of(4L), serials(page(Filter.by("name", Operator.CONTAINS, "ADGET-4"))));
        assertEquals(List.of(1L, 10L, 11L, 12L), serials(page(Filter.by("name", Operator.STARTS_WITH, "gadget-1"))));
        assertEquals(List.of(2L, 12L), serials(page(Filter.by("name", Operator.ENDS_WITH, "T-2").or(
                Filter.by("name", Operator.ENDS_WITH, "-12")))));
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
                .add("name", Operator.EQ_IGNORE_CASE, "y")
                .toCypher("n");

        assertEquals("WHERE n.serial = $serial_0 AND n.active <> $active_1 AND n.name = $name_2"
                + " AND toLower(n.name) = toLower($name_3)", fragment.clause());
    }

    @Test
    void filterOrCombinesWithOr() {
        Filter filter = Filter.by("serial", Operator.GTE, 2L).add("serial", Operator.LTE, 3L)
                .or(Filter.by("serial", Operator.EQ, 7L));
        assertEquals("WHERE (n.serial >= $serial_0 AND n.serial <= $serial_1) OR (n.serial = $serial_2)",
                filter.toCypher("n").clause());
        assertEquals(List.of(2L, 3L, 7L), serials(page(filter)));

        assertEquals(List.of(2L, 5L), serials(page(Filter.or()
                .add("serial", Operator.EQ, 2L)
                .add("serial", Operator.EQ, 5L))));

        // nested: serial < 3 AND (name ends with 1 OR name ends with 2)
        assertEquals(List.of(1L, 2L), serials(page(Filter.by("serial", Operator.LT, 3L).and(Filter.or()
                .add("name", Operator.ENDS_WITH, "1")
                .add("name", Operator.ENDS_WITH, "2")))));
    }

    @Test
    void emptyFiltersMatchEverything() {
        assertEquals("", Filter.and().toCypher("n").clause());
        assertEquals("", Filter.and().or(Filter.or()).toCypher("n").clause());
        assertEquals(13, page(Filter.and().or(Filter.and())).size());
        assertEquals(List.of(4L), serials(page(Filter.by("serial", Operator.EQ, 4L).or(Filter.and()))));
    }

    @Test
    void filterInTakesValuesCollectionsAndArrays() {
        assertEquals(List.of(2L, 3L), serials(page(Filter.by("serial", Operator.IN, 2L, 3L))));
        assertEquals(List.of(4L, 5L), serials(page(Filter.by("serial", Operator.IN, List.of(4L, 5L)))));
        assertEquals(List.of(6L), serials(page(Filter.by("serial", Operator.IN, (Object) new Long[] { 6L }))));
        assertEquals(List.of(8L, 9L), serials(page(Filter.by("serial", Operator.BETWEEN, 8L, 9L))));
    }

    @Test
    void invalidFiltersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> Filter.by("serial", Operator.BETWEEN, 1L));
        assertThrows(IllegalArgumentException.class, () -> Filter.by("serial", Operator.BETWEEN, 1L, null));
        assertThrows(IllegalArgumentException.class, () -> Filter.by("serial", Operator.IN));
        assertThrows(IllegalArgumentException.class, () -> Filter.by("serial", Operator.GT));
        assertThrows(IllegalArgumentException.class, () -> Filter.by("serial", Operator.GT, (Object) null));
        assertThrows(IllegalArgumentException.class, () -> Filter.by("serial", Operator.IS_NULL, 1L));
        assertThrows(IllegalArgumentException.class, () -> Filter.by("serial", null, 1L));
        assertThrows(IllegalArgumentException.class, () -> Filter.by("x) DETACH DELETE n //", Operator.EQ, 1L));
        Filter self = Filter.and();
        assertThrows(IllegalArgumentException.class, () -> self.or(self));
        assertThrows(IllegalArgumentException.class, () -> self.or(null));
    }

    @Test
    void filterOnBaseQueryWithWhere() {
        var paged = gadgets.queryPaged("MATCH (n:Gadget) WHERE n.serial > $min",
                Filter.by("serial", Operator.LT, 5L), java.util.Map.of("min", 2L), Pageable.of(0, 10), null);
        assertEquals(List.of(3L, 4L), serials(paged.content()));
        assertEquals(2, paged.totalElements());
    }

    @Test
    void entitiesMatchedTwiceAreCountedOnce() {
        try (Session s = driver.session()) {
            s.run("MATCH (a:Gadget {serial: 1}), (b:Gadget) WHERE b.serial IN [2, 3] CREATE (a)-[:HAS_PART]->(b)")
                    .consume();
        }
        var paged = gadgets.queryPaged("MATCH (n:Gadget)-[:HAS_PART]->(:Gadget)", (Filter) null, Pageable.of(0, 10), null);
        assertEquals(List.of(1L), serials(paged.content()));
        assertEquals(1, paged.totalElements());
    }

    @Test
    void reservedAndCollidingParametersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> gadgets.queryPaged("MATCH (n:Gadget)", null,
                java.util.Map.of("skip", 1), Pageable.of(0, 10), null));
        assertThrows(IllegalArgumentException.class, () -> gadgets.queryPaged("MATCH (n:Gadget)",
                Filter.by("serial", Operator.EQ, 1L), java.util.Map.of("serial_0", 1), Pageable.of(0, 10), null));
        assertThrows(IllegalArgumentException.class,
                () -> gadgets.queryPaged("MATCH (n:Gadget)", (Filter) null, null, null));
    }

    @Test
    void onlyMappedPropertiesCanBeSortedAndFiltered() {
        var bySecret = de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable.by(
                de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sort.asc("secret"));
        assertThrows(IllegalArgumentException.class, () -> page(Filter.by("secret", Operator.EQ, "x")));
        assertThrows(IllegalArgumentException.class,
                () -> page(Filter.by("serial", Operator.EQ, 1L).or(Filter.by("secret", Operator.EQ, "x"))));
        assertThrows(IllegalArgumentException.class, () -> gadgets.findAll(Pageable.of(0, 10), bySecret));
        assertThrows(IllegalArgumentException.class,
                () -> reactiveGadgets.findAllPaged(Pageable.of(0, 10), bySecret).await().atMost(Duration.ofSeconds(30)));

        var byName = de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable.by(
                de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sort.asc("name"));
        assertEquals("Gadget-1", gadgets.findAll(Pageable.of(0, 1), byName).getFirst().getName());
    }

    @Test
    void pageableBounds() {
        assertThrows(IllegalArgumentException.class, () -> Pageable.of(-1, 10));
        assertThrows(IllegalArgumentException.class, () -> Pageable.of(0, 0));
        assertThrows(IllegalArgumentException.class, () -> Pageable.of(0, Pageable.MAX_SIZE + 1));
        assertEquals((long) Integer.MAX_VALUE * 10, Pageable.of(Integer.MAX_VALUE, 10).skip(), "no int overflow");
        assertEquals(List.of(), gadgets.findAll(Pageable.of(Integer.MAX_VALUE, 10), null));

        assertEquals(0, new Paged<>(List.of(), 0, 0, 0).totalPages());
        assertEquals(0, new Paged<>(List.of(), 0, 0, 10).totalPages());
        assertEquals(2, new Paged<>(List.of(), 13, 0, 10).totalPages());
        assertEquals(1, new Paged<>(List.of(), 10, 0, 10).totalPages());
    }

    private List<Gadget> page(Filter filter) {
        return gadgets.queryPaged("MATCH (n:Gadget)", filter, Pageable.of(0, 100), null).content();
    }

    private static List<Long> serials(List<Gadget> list) {
        return list.stream().map(Gadget::getSerial).sorted().toList();
    }
}
