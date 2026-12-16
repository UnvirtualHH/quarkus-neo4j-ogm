package de.prgrm.quarkus.neo4j.ogm.it.query;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.ShowcaseLevel;
import de.prgrm.quarkus.neo4j.ogm.it.model.ShowcaseView;
import de.prgrm.quarkus.neo4j.ogm.it.model.TypeShowcase;
import de.prgrm.quarkus.neo4j.ogm.it.model.TypeShowcaseBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.TypeShowcaseBaseRepository;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Generated {@code @Query} methods: scalar writes, empty / NULL scalars, Cypher parameters that clash
 * with Java identifiers, VOID queries that return rows, projections with NULL and enum components.
 */
@QuarkusTest
public class QueryEdgeCaseTest {

    @Inject
    TypeShowcaseBaseRepository repository;

    @Inject
    TypeShowcaseBaseReactiveRepository reactiveRepository;

    @Inject
    Driver driver;

    @BeforeEach
    void data() {
        clean();
        for (String id : List.of("q1", "q2")) {
            TypeShowcase s = new TypeShowcase();
            s.setId(id);
            s.setText("hello");
            s.setCount(3);
            s.setFlag(true);
            s.setLevel(ShowcaseLevel.HIGH);
            s.setTags(List.of("t1", "t2"));
            repository.create(s);
        }
    }

    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n:TypeShowcase) DETACH DELETE n").consume();
        }
    }

    @Test
    void scalarWriteRunsInAWriteTransaction() {
        assertEquals(2L, repository.touchAll());
        assertEquals(2L, reactiveRepository.touchAll().await().indefinitely());
        assertEquals(2L, count("MATCH (n:TypeShowcase {touched: true}) RETURN count(n)"));
    }

    @Test
    void parameterNamedQuery() {
        assertEquals(2L, repository.countByQuery("hello"));
        assertEquals(0L, repository.countByQuery("other"));
        assertEquals(2L, reactiveRepository.countByQuery("hello").await().indefinitely());
    }

    @Test
    void booleanOfEmptyResultIsFalse() {
        assertTrue(repository.existsByText("hello"));
        assertFalse(repository.existsByText("nothing"));
        assertFalse(reactiveRepository.existsByText("nothing").await().indefinitely());
    }

    @Test
    void longOfNullIsZeroAndKeywordParameter() {
        assertEquals(3L, repository.maxCountByText("hello"));
        assertEquals(0L, repository.maxCountByText("nothing"), "max() of no rows is NULL");
        assertEquals(0L, reactiveRepository.maxCountByText("nothing").await().indefinitely());
    }

    @Test
    void voidQueriesWithReturnDoNotMapRows() {
        assertDoesNotThrow(() -> repository.countVoid());
        assertDoesNotThrow(() -> reactiveRepository.countVoid().await().indefinitely());
        repository.markAllVoid();
        assertEquals(2L, count("MATCH (n:TypeShowcase {marked: true}) RETURN count(n)"));
    }

    @Test
    void projectionWithNullPrimitiveEnumAndList() {
        ShowcaseView view = repository.view("q1");
        assertEquals("q1", view.id());
        assertEquals(0, view.count(), "NULL column for a primitive component gives 0");
        assertTrue(view.flag());
        assertEquals(ShowcaseLevel.HIGH, view.level());
        assertEquals(List.of("t1", "t2"), view.tags());
        assertEquals(view, reactiveRepository.view("q1").await().indefinitely());
    }

    private long count(String cypher) {
        try (Session s = driver.session()) {
            return s.run(cypher).single().get(0).asLong();
        }
    }
}
