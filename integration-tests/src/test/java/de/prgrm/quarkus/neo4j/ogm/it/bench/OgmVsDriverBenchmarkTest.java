package de.prgrm.quarkus.neo4j.ogm.it.bench;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionStage;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;
import org.neo4j.driver.async.AsyncSession;
import org.neo4j.driver.async.ResultCursor;

import de.prgrm.quarkus.neo4j.ogm.it.model.bench.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Paged;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sort;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;

/**
 * The OGM against hand-written driver code that produces the same result: the same graph changes, the same
 * objects loaded (mapped by hand from one map-projection query, the fastest way to load a tree with the driver).
 * Both run against the same database, interleaved per iteration, after a warm-up.
 * <p>
 * Run with {@code mvn verify -pl integration-tests -Dno-format -Dtest=OgmVsDriverBenchmarkTest -Dogm.benchmark=true};
 * the table is written to {@code target/benchmark-results.md}.
 */
@QuarkusTest
@EnabledIfSystemProperty(named = "ogm.benchmark", matches = "true")
public class OgmVsDriverBenchmarkTest {

    private static final int WARMUP = Integer.getInteger("ogm.benchmark.warmup", 5);
    private static final int RUNS = Integer.getInteger("ogm.benchmark.runs", 15);

    private static final int CATEGORIES = 10;
    private static final int PRODUCTS = 500;
    private static final int CUSTOMERS = 200;
    private static final int ORDERS = 1000;
    private static final int ITEMS = 5;
    private static final int LOOKUPS = 200;
    private static final int FLAT = 10_000;

    private static final List<String> LABELS = List.of("BenchCategory", "BenchProduct", "BenchCustomer",
            "BenchOrder");

    private static final String LOAD_ORDER = "RETURN o{.*, "
            + "customer: [(o)-[:PLACED_BY]->(c:BenchCustomer) | c{.*}][0], "
            + "items: [(o)-[:CONTAINS]->(p:BenchProduct) | p{.*, category: [(p)-[:IN_CATEGORY]->(k:BenchCategory) | k{.*}][0]}]"
            + "} AS o";

    @Inject
    Driver driver;

    @Inject
    BenchOrderBaseRepository orders;

    @Inject
    BenchOrderBaseReactiveRepository reactiveOrders;

    @Inject
    BenchCustomerBaseRepository customers;

    private final List<String> table = new ArrayList<>();

    @BeforeEach
    void load() {
        clean();
        run("UNWIND range(0, $n - 1) AS i CREATE (:BenchCategory {id: 'k-' + i, name: 'Category ' + i})",
                Map.of("n", CATEGORIES));
        run("UNWIND range(0, $n - 1) AS i MATCH (k:BenchCategory {id: 'k-' + (i % $k)}) "
                + "CREATE (:BenchProduct {id: 'p-' + i, name: 'Product ' + i, price: 1.5 * i})-[:IN_CATEGORY]->(k)",
                Map.of("n", PRODUCTS, "k", CATEGORIES));
        run("UNWIND range(0, $n - 1) AS i CREATE (:BenchCustomer {id: 'c-' + i, name: 'Customer ' + i, "
                + "email: 'c' + i + '@example.org', tier: i % 3})", Map.of("n", CUSTOMERS));
        insertOrdersByDriver("o-", ORDERS);
    }

    @AfterEach
    void clean() {
        run("MATCH (n) WHERE any(l IN labels(n) WHERE l IN $labels) CALL (n) { DETACH DELETE n } "
                + "IN TRANSACTIONS OF 5000 ROWS", Map.of("labels", LABELS));
    }

    @Test
    void benchmark() throws IOException {
        table.add("| Scenario | Driver (median) | OGM (median) | OGM / Driver | Driver (min) | OGM (min) |");
        table.add("|---|---:|---:|---:|---:|---:|");

        // ---------------------------------------------------------------- inserts
        List<BenchCustomer> flat = new ArrayList<>();
        for (int i = 0; i < FLAT; i++) {
            BenchCustomer c = new BenchCustomer("bulk-" + i);
            c.setName("Bulk " + i);
            c.setEmail("bulk" + i + "@example.org");
            c.setTier(i % 3);
            flat.add(c);
        }
        Runnable deleteFlat = () -> run("MATCH (c:BenchCustomer) WHERE c.id STARTS WITH 'bulk-' DETACH DELETE c",
                Map.of());
        compare("Insert " + FLAT + " nodes (no relationships)", deleteFlat, () -> {
            List<Map<String, Object>> rows = new ArrayList<>(flat.size());
            for (BenchCustomer c : flat) {
                Map<String, Object> row = new HashMap<>();
                row.put("id", c.getId());
                row.put("name", c.getName());
                row.put("email", c.getEmail());
                row.put("tier", c.getTier());
                rows.add(row);
            }
            write("UNWIND $rows AS r CREATE (c:BenchCustomer) SET c = r", rows);
        }, deleteFlat, () -> customers.createAllBatch(flat));
        deleteFlat.run();

        List<BenchOrder> newOrders = new ArrayList<>();
        for (int i = 0; i < ORDERS; i++) {
            BenchOrder o = order("new-" + i, i);
            o.setCustomer(new BenchCustomer("c-" + (i % CUSTOMERS)));
            o.setItems(itemIds(i, false).stream().map(BenchProduct::new).toList());
            newOrders.add(o);
        }
        Runnable deleteNew = () -> run("MATCH (o:BenchOrder) WHERE o.id STARTS WITH 'new-' DETACH DELETE o",
                Map.of());
        compare("Insert " + ORDERS + " orders, each linked to 1 customer + " + ITEMS + " products", deleteNew, () -> {
            List<Map<String, Object>> rows = new ArrayList<>(newOrders.size());
            for (BenchOrder o : newOrders) {
                Map<String, Object> row = orderRow(o);
                row.put("customer", o.getCustomer().getId());
                row.put("items", o.getItems().stream().map(BenchProduct::getId).toList());
                rows.add(row);
            }
            write("UNWIND $rows AS r CREATE (o:BenchOrder {id: r.id, status: r.status, total: r.total, placedAt: r.placedAt}) "
                    + "WITH o, r MATCH (c:BenchCustomer {id: r.customer}) CREATE (o)-[:PLACED_BY]->(c) "
                    + "WITH o, r UNWIND r.items AS pid MATCH (p:BenchProduct {id: pid}) CREATE (o)-[:CONTAINS]->(p)",
                    rows);
        }, deleteNew, () -> orders.createAll(newOrders));
        deleteNew.run();

        // ---------------------------------------------------------------- reads
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < LOOKUPS; i++) {
            ids.add("o-" + ((i * 37) % ORDERS));
        }
        assertEquals(describe(driverFindById("o-42")), describe(orders.findById("o-42")), "same objects loaded");
        compare(LOOKUPS + "x findById (order + customer + 5 products + categories)", null, () -> {
            ids.forEach(this::driverFindById);
        }, null, () -> ids.forEach(orders::findById));

        assertEquals(ORDERS, driverFindAll().size());
        compare("findAll " + ORDERS + " orders with relationships (" + (ORDERS * (2 + ITEMS * 2)) + " objects)", null,
                this::driverFindAll, null, orders::findAll);

        compare("Page 4 of 50, sorted by placedAt desc, with total count", null, () -> {
            try (Session s = driver.session()) {
                s.executeRead(tx -> {
                    long total = tx.run("MATCH (o:BenchOrder) RETURN count(o) AS c").single().get("c").asLong();
                    List<BenchOrder> page = tx
                            .run("MATCH (o:BenchOrder) WITH o ORDER BY o.placedAt DESC SKIP $skip LIMIT $limit "
                                    + LOAD_ORDER, Values.parameters("skip", 150, "limit", 50))
                            .list(r -> toOrder(r.get("o")));
                    return new Paged<>(page, total, 3, 50);
                });
            }
        }, null, () -> orders.findAllPaged(Pageable.of(3, 50), Sortable.by(Sort.desc("placedAt"))));

        compare(LOOKUPS + "x findById, 16 concurrent (driver async API vs OGM reactive)", null,
                () -> concurrently(ids, id -> Uni.createFrom().completionStage(asyncFindById(id))),
                null, () -> concurrently(ids, reactiveOrders::findById));

        // ---------------------------------------------------------------- updates
        List<BenchOrder> loaded = new ArrayList<>();
        ids.stream().distinct().forEach(id -> loaded.add(orders.findById(id)));
        // every iteration starts from the loaded products, as the driver's iterations start from the reset graph
        Map<String, List<BenchProduct>> loadedItems = new HashMap<>();
        loaded.forEach(o -> loadedItems.put(o.getId(), List.copyOf(o.getItems())));
        Runnable resetItems = this::resetItems;
        compare(loaded.size() + "x update (properties + swap 1 of " + ITEMS + " products), one tx each", resetItems,
                () -> {
                    for (BenchOrder o : loaded) {
                        int i = Integer.parseInt(o.getId().substring(2));
                        Map<String, Object> params = orderRow(o);
                        params.put("status", "SHIPPED");
                        params.put("customer", "c-" + (i % CUSTOMERS));
                        params.put("items", itemIds(i, true));
                        try (Session s = driver.session()) {
                            s.executeWriteWithoutResult(tx -> tx.run("MATCH (o:BenchOrder {id: $id}) "
                                    + "SET o.status = $status, o.total = $total, o.placedAt = $placedAt WITH o "
                                    + "CALL (o) { MATCH (o)-[r:CONTAINS]->(p:BenchProduct) WHERE NOT p.id IN $items DELETE r } "
                                    + "CALL (o) { UNWIND $items AS pid MATCH (p:BenchProduct {id: pid}) MERGE (o)-[:CONTAINS]->(p) } "
                                    + "CALL (o) { MATCH (o)-[r:PLACED_BY]->(c:BenchCustomer) WHERE c.id <> $customer DELETE r } "
                                    + "CALL (o) { MATCH (c:BenchCustomer {id: $customer}) MERGE (o)-[:PLACED_BY]->(c) }",
                                    params).consume());
                        }
                    }
                }, resetItems, () -> {
                    for (BenchOrder o : loaded) {
                        int i = Integer.parseInt(o.getId().substring(2));
                        o.setStatus("SHIPPED");
                        List<BenchProduct> items = new ArrayList<>(loadedItems.get(o.getId()));
                        String removed = itemIds(i, false).getFirst();
                        items.removeIf(p -> p.getId().equals(removed));
                        items.add(new BenchProduct(itemIds(i, true).getFirst()));
                        o.setItems(items);
                        orders.update(o);
                    }
                });
        assertEquals(List.of(), driverFindAll().stream().filter(o -> o.getItems().size() != ITEMS).toList());

        List<BenchOrder> all = orders.findAll();
        compare("mergeAllBatch " + ORDERS + " orders (properties only)", null, () -> {
            List<Map<String, Object>> rows = new ArrayList<>(all.size());
            for (BenchOrder o : all) {
                rows.add(orderRow(o));
            }
            write("UNWIND $rows AS r MERGE (o:BenchOrder {id: r.id}) "
                    + "SET o.status = r.status, o.total = r.total, o.placedAt = r.placedAt", rows);
        }, null, () -> orders.mergeAllBatch(all));

        // ---------------------------------------------------------------- deletes
        List<Object> deleteIds = new ArrayList<>();
        for (int i = 0; i < ORDERS; i++) {
            deleteIds.add("del-" + i);
        }
        Runnable insertDeletable = () -> insertOrdersByDriver("del-", ORDERS);
        compare("Delete " + ORDERS + " orders by id (with their " + (ORDERS * (1 + ITEMS)) + " edges)",
                insertDeletable, () -> write("UNWIND $rows AS id MATCH (o:BenchOrder {id: id}) DETACH DELETE o", deleteIds),
                insertDeletable, () -> orders.deleteAllByIds(deleteIds));

        String report = "Neo4j " + serverVersion() + ", JVM " + Runtime.version() + ", warm-up " + WARMUP
                + ", runs " + RUNS + "\n\n" + String.join("\n", table) + "\n";
        Files.writeString(Path.of("target", "benchmark-results.md"), report);
        System.out.println("\n" + report);
    }

    // -------------------------------------------------------------------- harness

    private void compare(String scenario, Runnable driverSetup, Runnable driverOp, Runnable ogmSetup,
            Runnable ogmOp) {
        long wall = System.nanoTime();
        long[] d = new long[RUNS];
        long[] o = new long[RUNS];
        for (int i = 0; i < WARMUP + RUNS; i++) {
            long dt = time(driverSetup, driverOp);
            long ot = time(ogmSetup, ogmOp);
            if (i >= WARMUP) {
                d[i - WARMUP] = dt;
                o[i - WARMUP] = ot;
            }
        }
        java.util.Arrays.sort(d);
        java.util.Arrays.sort(o);
        double dm = ms(d[RUNS / 2]);
        double om = ms(o[RUNS / 2]);
        table.add(String.format(Locale.ROOT, "| %s | %.1f ms | %.1f ms | %.2f | %.1f ms | %.1f ms |", scenario, dm, om,
                om / dm, ms(d[0]), ms(o[0])));
        System.out.println(table.getLast() + " (wall " + Math.round(ms(System.nanoTime() - wall)) + " ms)");
    }

    private static long time(Runnable setup, Runnable op) {
        if (setup != null) {
            setup.run();
        }
        long start = System.nanoTime();
        op.run();
        return System.nanoTime() - start;
    }

    private static double ms(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static <T> void concurrently(List<String> ids, java.util.function.Function<String, Uni<T>> lookup) {
        List<T> results = Multi.createFrom().iterable(ids).onItem().<T> transformToUni(lookup::apply).merge(16)
                .collect().asList().await().indefinitely();
        assertEquals(ids.size(), results.size());
    }

    // -------------------------------------------------------------------- hand-written driver code

    private BenchOrder driverFindById(String id) {
        try (Session s = driver.session()) {
            return s.executeRead(tx -> toOrder(tx.run("MATCH (o:BenchOrder {id: $id}) " + LOAD_ORDER,
                    Values.parameters("id", id)).single().get("o")));
        }
    }

    private List<BenchOrder> driverFindAll() {
        try (Session s = driver.session()) {
            return s.executeRead(tx -> tx.run("MATCH (o:BenchOrder) " + LOAD_ORDER).list(r -> toOrder(r.get("o"))));
        }
    }

    private CompletionStage<BenchOrder> asyncFindById(String id) {
        AsyncSession session = driver.session(AsyncSession.class);
        return session.executeReadAsync(tx -> tx.runAsync("MATCH (o:BenchOrder {id: $id}) " + LOAD_ORDER,
                Values.parameters("id", id)).thenCompose(ResultCursor::singleAsync))
                .thenApply(r -> toOrder(r.get("o")))
                .whenComplete((r, e) -> session.closeAsync());
    }

    private void write(String cypher, List<?> rows) {
        try (Session s = driver.session()) {
            s.executeWriteWithoutResult(tx -> {
                for (int from = 0; from < rows.size(); from += 1000) {
                    tx.run(cypher, Values.parameters("rows", rows.subList(from, Math.min(rows.size(), from + 1000))))
                            .consume();
                }
            });
        }
    }

    private static BenchOrder toOrder(Value v) {
        BenchOrder o = new BenchOrder(v.get("id").asString());
        o.setStatus(v.get("status").isNull() ? null : v.get("status").asString());
        o.setTotal(v.get("total").isNull() ? null : v.get("total").asDouble());
        o.setPlacedAt(v.get("placedAt").isNull() ? null : v.get("placedAt").asZonedDateTime().toInstant());
        Value c = v.get("customer");
        if (!c.isNull()) {
            BenchCustomer customer = new BenchCustomer(c.get("id").asString());
            customer.setName(c.get("name").isNull() ? null : c.get("name").asString());
            customer.setEmail(c.get("email").isNull() ? null : c.get("email").asString());
            customer.setTier(c.get("tier").isNull() ? null : c.get("tier").asInt());
            o.setCustomer(customer);
        }
        o.setItems(new ArrayList<>(v.get("items").asList(p -> {
            BenchProduct product = new BenchProduct(p.get("id").asString());
            product.setName(p.get("name").isNull() ? null : p.get("name").asString());
            product.setPrice(p.get("price").isNull() ? null : p.get("price").asDouble());
            Value k = p.get("category");
            if (!k.isNull()) {
                BenchCategory category = new BenchCategory(k.get("id").asString());
                category.setName(k.get("name").isNull() ? null : k.get("name").asString());
                product.setCategory(category);
            }
            return product;
        })));
        return o;
    }

    // -------------------------------------------------------------------- data

    private static BenchOrder order(String id, int i) {
        BenchOrder o = new BenchOrder(id);
        o.setStatus(i % 4 == 0 ? "OPEN" : "PAID");
        o.setTotal(10.0 + i);
        o.setPlacedAt(Instant.parse("2026-01-01T00:00:00Z").plusSeconds(i * 3600L));
        return o;
    }

    private static Map<String, Object> orderRow(BenchOrder o) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", o.getId());
        row.put("status", o.getStatus());
        row.put("total", o.getTotal());
        row.put("placedAt", o.getPlacedAt() == null ? null : ZonedDateTime.ofInstant(o.getPlacedAt(), ZoneOffset.UTC));
        return row;
    }

    /** The product ids of order i; the variant swaps the first one. */
    private static List<String> itemIds(int i, boolean swapped) {
        List<String> ids = new ArrayList<>();
        for (int k = 0; k < ITEMS; k++) {
            ids.add("p-" + ((i * 7 + k * 13) % PRODUCTS));
        }
        if (swapped) {
            ids.set(0, "p-" + ((i * 7 + 250) % PRODUCTS));
        }
        return ids;
    }

    private void insertOrdersByDriver(String prefix, int count) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = orderRow(order(prefix + i, i));
            row.put("customer", "c-" + (i % CUSTOMERS));
            row.put("items", itemIds(i, false));
            rows.add(row);
        }
        write("UNWIND $rows AS r CREATE (o:BenchOrder {id: r.id, status: r.status, total: r.total, placedAt: r.placedAt}) "
                + "WITH o, r MATCH (c:BenchCustomer {id: r.customer}) CREATE (o)-[:PLACED_BY]->(c) "
                + "WITH o, r UNWIND r.items AS pid MATCH (p:BenchProduct {id: pid}) CREATE (o)-[:CONTAINS]->(p)", rows);
    }

    /** Back to the original products and status of every order. */
    private void resetItems() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < ORDERS; i++) {
            rows.add(Map.of("id", "o-" + i, "items", itemIds(i, false), "status", i % 4 == 0 ? "OPEN" : "PAID"));
        }
        write("UNWIND $rows AS r MATCH (o:BenchOrder {id: r.id}) SET o.status = r.status WITH o, r "
                + "CALL (o, r) { MATCH (o)-[c:CONTAINS]->() DELETE c } "
                + "CALL (o, r) { UNWIND r.items AS pid MATCH (p:BenchProduct {id: pid}) CREATE (o)-[:CONTAINS]->(p) }",
                rows);
    }

    private static String describe(BenchOrder o) {
        return o.getId() + " " + o.getStatus() + " " + o.getTotal() + " " + o.getPlacedAt() + " "
                + o.getCustomer().getId() + "/" + o.getCustomer().getEmail() + "/" + o.getCustomer().getTier() + " "
                + o.getItems().stream().map(p -> p.getId() + ":" + p.getPrice() + ":" + p.getCategory().getName())
                        .sorted().toList();
    }

    private String serverVersion() {
        try (Session s = driver.session()) {
            Record r = s.run("CALL dbms.components() YIELD name, versions WHERE name = 'Neo4j Kernel' "
                    + "RETURN versions[0] AS v").single();
            return r.get("v").asString();
        }
    }

    private void run(String cypher, Map<String, Object> parameters) {
        try (Session s = driver.session()) {
            s.run(cypher, parameters).consume();
        }
    }

}
