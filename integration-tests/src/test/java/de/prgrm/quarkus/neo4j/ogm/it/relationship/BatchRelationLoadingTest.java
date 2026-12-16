package de.prgrm.quarkus.neo4j.ogm.it.relationship;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Author;
import de.prgrm.quarkus.neo4j.ogm.it.model.AuthorBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.AuthorBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.Book;
import de.prgrm.quarkus.neo4j.ogm.it.model.Gadget;
import de.prgrm.quarkus.neo4j.ogm.it.model.GadgetBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.GadgetBaseRepository;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Relationship loading must be batched: one query per relationship field and traversal level, not one
 * per entity (N+1). The relationship queries are counted with Neo4j's own query statistics.
 * <p>
 * {@code Author.books} (outgoing {@code WROTE}) leads to {@code Book.author} (incoming {@code WROTE}),
 * so loading an author takes exactly two relationship queries however many books it has.
 * <p>
 * Within one operation every node is expanded once; all roots are always loaded completely.
 */
@QuarkusTest
public class BatchRelationLoadingTest {

    private static final int BOOKS = 300;

    @Inject
    Driver driver;

    @Inject
    AuthorBaseRepository authorRepository;

    @Inject
    AuthorBaseReactiveRepository reactiveAuthorRepository;

    @Inject
    GadgetBaseRepository gadgetRepository;

    @Inject
    GadgetBaseReactiveRepository reactiveGadgetRepository;

    @BeforeEach
    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n) DETACH DELETE n").consume();
        }
    }

    @Test
    void imperativeFindByIdLoadsOneQueryPerLevel() {
        String authorId = createAuthor("Ada", BOOKS);

        QueryCount count = countRelationQueries(() -> authorRepository.findById(authorId));

        assertAuthorLoaded(count.result(), BOOKS);
        assertEquals(2, count.queries(), "Author.books + Book.author, independent of the number of books");
    }

    @Test
    void reactiveFindByIdLoadsOneQueryPerLevel() {
        String authorId = createAuthor("Ada", BOOKS);

        QueryCount count = countRelationQueries(
                () -> reactiveAuthorRepository.findById(authorId).await().atMost(Duration.ofSeconds(30)));

        assertAuthorLoaded(count.result(), BOOKS);
        assertEquals(2, count.queries(), "Author.books + Book.author, independent of the number of books");
    }

    @Test
    void imperativeFindAllBatchesAllRoots() {
        for (int i = 0; i < 40; i++) {
            createAuthor("Author " + i, 3);
        }

        QueryCount count = countRelationQueries(() -> authorRepository.findAll());

        List<?> authors = (List<?>) count.result();
        assertEquals(40, authors.size());
        authors.forEach(a -> assertOwnBooks((Author) a, 3));
        assertEquals(2, count.queries(), "one batch for all 40 authors");
    }

    @Test
    void reactiveFindAllBatchesAllRoots() {
        for (int i = 0; i < 40; i++) {
            createAuthor("Author " + i, 3);
        }

        QueryCount count = countRelationQueries(
                () -> reactiveAuthorRepository.findAll().collect().asList().await().atMost(Duration.ofSeconds(30)));

        List<?> authors = (List<?>) count.result();
        assertEquals(40, authors.size());
        authors.forEach(a -> assertOwnBooks((Author) a, 3));
        assertEquals(2, count.queries(), "one batch for all 40 authors");
    }

    @Test
    void imperativeDiamondIsLoadedOnEveryPath() {
        createDiamond();

        assertDiamond(gadgetRepository.findById(1L));
    }

    @Test
    void reactiveDiamondIsLoadedOnEveryPath() {
        createDiamond();

        assertDiamond(reactiveGadgetRepository.findById(1L).await().atMost(Duration.ofSeconds(30)));
    }

    @Test
    void imperativeFindAllLoadsEveryRootAlsoWhenItIsAlsoRelated() {
        createSharedPart();

        assertRootsLoaded(gadgetRepository.findAll());
    }

    @Test
    void reactiveFindAllLoadsEveryRootAlsoWhenItIsAlsoRelated() {
        createSharedPart();

        assertRootsLoaded(reactiveGadgetRepository.findAll().collect().asList().await().atMost(Duration.ofSeconds(30)));
    }

    @Test
    void largeBatchIsSplitIntoChunks() {
        // more sources than RelationBatch.MAX_IDS_PER_QUERY
        try (Session s = driver.session()) {
            s.run("UNWIND range(1, 2500) AS i CREATE (:Gadget {serial: i, name: 'g' + i})").consume();
            s.run("UNWIND range(1, 2500) AS i MATCH (a:Gadget {serial: i}) "
                    + "CREATE (a)-[:HAS_PART]->(:Gadget {serial: i + 100000, name: 'part' + i})").consume();
        }

        List<Gadget> gadgets = gadgetRepository.findAll();

        assertEquals(5000, gadgets.size());
        for (Gadget g : gadgets) {
            if (g.getSerial() <= 2500) {
                assertEquals(1, g.getParts().size(), "gadget " + g.getSerial());
                assertEquals(g.getSerial() + 100000, g.getParts().getFirst().getSerial());
            }
        }
    }

    // ---------------------------------------------------------------------------------------------

    private void assertAuthorLoaded(Object loaded, int books) {
        Author author = (Author) loaded;
        assertNotNull(author);
        assertOwnBooks(author, books);
        for (Book book : author.getBooks()) {
            assertNotNull(book.getAuthor(), "Book.author is loaded on the second level");
            assertEquals(author.getId(), book.getAuthor().getId());
        }
    }

    private void assertOwnBooks(Author author, int books) {
        assertNotNull(author.getBooks(), author.getName());
        assertEquals(books, author.getBooks().size(), author.getName());
        for (Book book : author.getBooks()) {
            assertTrue(book.getTitle().startsWith(author.getName() + " #"),
                    book.getTitle() + " must belong to " + author.getName());
        }
    }

    /**
     * 1 -> 2, 1 -> 3, 2 -> 4, 3 -> 4, 4 -> 5: gadget 4 is reached twice on the same level. Ids are
     * {@code Long}, returned by Neo4j as Long.
     */
    private void createDiamond() {
        try (Session s = driver.session()) {
            s.run("UNWIND range(1, 5) AS i CREATE (:Gadget {serial: i, name: 'g' + i})").consume();
            s.run("UNWIND [[1, 2], [1, 3], [2, 4], [3, 4], [4, 5]] AS e "
                    + "MATCH (a:Gadget {serial: e[0]}), (b:Gadget {serial: e[1]}) CREATE (a)-[:HAS_PART]->(b)").consume();
        }
    }

    private void assertDiamond(Gadget root) {
        assertNotNull(root);
        assertEquals(List.of(2L, 3L), serials(root.getParts()));
        for (Gadget middle : root.getParts()) {
            assertEquals(List.of(4L), serials(middle.getParts()), "via " + middle.getName());
            assertEquals(List.of(5L), serials(middle.getParts().getFirst().getParts()),
                    "gadget 4 is loaded on the path via " + middle.getName());
        }
    }

    /**
     * Gadget 1 and 2 both have part 3; part 3 has part 4.
     */
    private void createSharedPart() {
        try (Session s = driver.session()) {
            s.run("CREATE (a:Gadget {serial: 1, name: 'a'}), (b:Gadget {serial: 2, name: 'b'}), "
                    + "(c:Gadget {serial: 3, name: 'c'}), (d:Gadget {serial: 4, name: 'd'}), "
                    + "(a)-[:HAS_PART]->(c), (b)-[:HAS_PART]->(c), (c)-[:HAS_PART]->(d)").consume();
        }
    }

    private void assertRootsLoaded(List<Gadget> loaded) {
        List<Gadget> gadgets = new ArrayList<>(loaded);
        gadgets.sort(Comparator.comparing(Gadget::getSerial));
        assertEquals(List.of(1L, 2L, 3L, 4L), serials(gadgets));
        assertEquals(List.of(3L), serials(gadgets.get(0).getParts()));
        assertEquals(List.of(3L), serials(gadgets.get(1).getParts()));
        assertEquals(List.of(4L), serials(gadgets.get(2).getParts()), "root 3 is loaded although it is also a part");
        assertEquals(List.of(), serials(gadgets.get(3).getParts()));
    }

    private static List<Long> serials(List<Gadget> gadgets) {
        assertNotNull(gadgets);
        return gadgets.stream().map(Gadget::getSerial).sorted().toList();
    }

    private String createAuthor(String name, int books) {
        String authorId = UUID.randomUUID().toString();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < books; i++) {
            rows.add(Map.of("id", UUID.randomUUID().toString(), "title", name + " #" + i));
        }
        try (Session s = driver.session()) {
            s.run("CREATE (a:Author {id: $id, name: $name}) WITH a UNWIND $books AS b "
                    + "CREATE (a)-[:WROTE]->(:Book {id: b.id, title: b.title, active: true})",
                    Map.of("id", authorId, "name", name, "books", rows)).consume();
        }
        return authorId;
    }

    private record QueryCount(Object result, long queries) {
    }

    /**
     * Runs the action and counts the relationship batch queries (recognised by their {@code __src} column)
     * started meanwhile, using Neo4j's query statistics. The statistics are processed asynchronously and
     * may contain queries from before; therefore only invocations within the server-side time window are
     * counted, and a sentinel query run after the action has to show up before counting.
     */
    private QueryCount countRelationQueries(Supplier<Object> action) {
        long start;
        try (Session s = driver.session()) {
            s.run("CALL db.stats.clear('QUERIES')").consume();
            s.run("CALL db.stats.collect('QUERIES')").consume();
            start = serverTime(s);
        }
        Object result = action.get();
        try (Session s = driver.session()) {
            long end = serverTime(s);
            String sentinel = "sentinel_" + UUID.randomUUID().toString().replace("-", "");
            s.run("RETURN 1 AS " + sentinel).consume();
            long deadline = System.currentTimeMillis() + 10_000;
            while (s.run("CALL db.stats.retrieve('QUERIES') YIELD data WITH data WHERE data.query CONTAINS $sentinel "
                    + "RETURN count(*) AS n", Map.of("sentinel", sentinel)).single().get("n").asLong() == 0) {
                assertTrue(System.currentTimeMillis() < deadline, "query statistics did not catch up");
                sleep();
            }
            s.run("CALL db.stats.stop('QUERIES')").consume();
            long queries = s.run("CALL db.stats.retrieve('QUERIES') YIELD data "
                    + "WITH data WHERE data.query CONTAINS 'AS __src' "
                    + "UNWIND data.invocations AS inv "
                    + "WITH inv WHERE inv.startTimestampMillis >= $start AND inv.startTimestampMillis <= $end "
                    + "RETURN count(inv) AS n", Map.of("start", start, "end", end)).single().get("n").asLong();
            return new QueryCount(result, queries);
        }
    }

    private static long serverTime(Session s) {
        return s.run("RETURN timestamp() AS t").single().get("t").asLong();
    }

    private static void sleep() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
