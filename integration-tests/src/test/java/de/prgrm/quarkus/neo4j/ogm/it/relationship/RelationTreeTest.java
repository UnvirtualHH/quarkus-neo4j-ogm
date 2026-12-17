package de.prgrm.quarkus.neo4j.ogm.it.relationship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.tree.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sort;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Relationships that load in one query with their entities (a relationship tree) must load exactly as the
 * level-by-level load loads them: the same entities in the same places, unexpanded where the depth limits or
 * the cycle detection stop, and the same objects shared. Runs every way to read the tree model on random graphs
 * against {@code loadRelationsLevelByLevel} of the same entities.
 */
@QuarkusTest
class RelationTreeTest {

    private static final int GRAPHS = Integer.getInteger("tree.graphs", 25);

    @Inject
    Driver driver;

    @Inject
    TreeABaseRepository as;

    @Inject
    TreeBBaseRepository bs;

    @Inject
    TreeCBaseRepository cs;

    @Inject
    TreeDBaseRepository ds;

    @Inject
    TreeABaseReactiveRepository reactiveAs;

    @AfterEach
    void clean() {
        run("MATCH (n) WHERE n:TreeA OR n:TreeB OR n:TreeC OR n:TreeD OR n:TreeE DETACH DELETE n", Map.of());
    }

    @Test
    void theModelLoadsInOneQuery() {
        assertNotNull(as.getRelationLoader().relationTree(), "TreeA's relationships form a tree");
        assertTrue(as.loadsRelationshipsInOneQuery(), "on by default");
        assertTrue(reactiveAs.loadsRelationshipsInOneQuery());
        assertNotNull(bs.getRelationLoader().relationTree());
        assertNull(as.getRelationLoader().relationTree().contains("TreeA") ? "" : null,
                "the tree of A does not return to A");
    }

    @Test
    void relationshipsLoadAsLevelByLevel() {
        long seed = Long.getLong("tree.seed", new Random().nextLong());
        Random random = new Random(seed);
        int compared = 0;
        for (int graph = 0; graph < GRAPHS; graph++) {
            clean();
            createGraph(random);
            String context = "seed " + seed + ", graph " + graph;

            compare(context + ", findAll", as.findAll(), levelByLevel(as, "MATCH (n:TreeA) RETURN n AS node"));
            for (String id : ids("TreeA")) {
                compare(context + ", findById " + id, List.of(as.findById(id)),
                        levelByLevel(as, "MATCH (n:TreeA {id: '" + id + "'}) RETURN n AS node"));
                compare(context + ", reactive findById " + id,
                        List.of(reactiveAs.findById(id).await().indefinitely()),
                        levelByLevel(as, "MATCH (n:TreeA {id: '" + id + "'}) RETURN n AS node"));
            }
            compare(context + ", page", as.findAllPaged(Pageable.of(1, 2), Sortable.by(Sort.asc("name"))).content(),
                    levelByLevel(as, "MATCH (n:TreeA) WITH n ORDER BY n.name SKIP 2 LIMIT 2 RETURN n AS node"));
            // a query of the caller, each entity twice: the trees are read by id, duplicates expanded together
            String twice = "MATCH (n:TreeA) UNWIND [1, 2] AS x RETURN n AS node";
            compare(context + ", query", as.query(twice, Map.of()), levelByLevel(as, twice));
            compare(context + ", reactive findAll", reactiveAs.findAll().collect().asList().await().indefinitely(),
                    levelByLevel(as, "MATCH (n:TreeA) RETURN n AS node"));
            compare(context + ", B", bs.findAll(), levelByLevel(bs, "MATCH (n:TreeB) RETURN n AS node"));
            compare(context + ", C", cs.findAll(), levelByLevel(cs, "MATCH (n:TreeC) RETURN n AS node"));
            compare(context + ", D", ds.findAll(), levelByLevel(ds, "MATCH (n:TreeD) RETURN n AS node"));
            compared++;
        }
        System.out.println("Relationship trees, seed " + seed + ": " + compared + " graphs, all as level by level");
    }

    // -------------------------------------------------------------------- graph

    /**
     * A random graph of the model: every relationship kind, edges repeated, undirected ones in either or both
     * directions, and nodes reachable on paths of different length. Single-valued relationships get at most one
     * edge (with more, which one is loaded is up to the database's row order).
     */
    private void createGraph(Random random) {
        for (String label : List.of("TreeA", "TreeB", "TreeC", "TreeD", "TreeE")) {
            run("UNWIND range(0, $n - 1) AS i CREATE (:" + label + " {id: $p + i, name: 'n' + ((i * 7) % 10) + i})",
                    Map.of("n", 4 + random.nextInt(3), "p", label.substring(4).toLowerCase()));
        }
        List<String> a = ids("TreeA");
        List<String> b = ids("TreeB");
        List<String> c = ids("TreeC");
        List<String> d = ids("TreeD");
        List<String> e = ids("TreeE");
        edges(random, "TreeA", a, "HAS", "TreeB", b, 0.35, false);
        edges(random, "TreeA", a, "SHALLOW", "TreeB", b, 0.3, false);
        edges(random, "TreeA", a, "LINKED", "TreeC", c, 0.3, false);
        edges(random, "TreeC", c, "LINKED", "TreeA", a, 0.2, false); // the other direction, sometimes both
        edges(random, "TreeB", b, "HAS", "TreeC", c, 0.35, false);
        edges(random, "TreeC", c, "HAS", "TreeD", d, 0.35, false);
        edges(random, "TreeD", d, "HAS", "TreeE", e, 0.4, false);
        edges(random, "TreeC", c, "POINTS", "TreeA", a, 0.5, true);
        edges(random, "TreeB", b, "DEEP", "TreeD", d, 0.6, true);
    }

    /**
     * Random edges {@code from -type-> to}; {@code single}: at most one per target of {@code POINTS} (A's single
     * incoming relationship) and per source otherwise.
     */
    private void edges(Random random, String fromLabel, List<String> from, String type, String toLabel,
            List<String> to, double p, boolean single) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (single) {
            boolean perTarget = type.equals("POINTS");
            for (String one : perTarget ? to : from) {
                if (random.nextDouble() < p) {
                    String other = (perTarget ? from : to).get(random.nextInt((perTarget ? from : to).size()));
                    rows.add(perTarget ? Map.of("f", other, "t", one) : Map.of("f", one, "t", other));
                }
            }
        } else {
            for (String f : from) {
                for (String t : to) {
                    if (random.nextDouble() < p) {
                        rows.add(Map.of("f", f, "t", t));
                        if (random.nextDouble() < 0.15) {
                            rows.add(Map.of("f", f, "t", t)); // a repeated edge
                        }
                    }
                }
            }
        }
        run("UNWIND $rows AS r MATCH (f:" + fromLabel + " {id: r.f}), (t:" + toLabel + " {id: r.t}) CREATE (f)-[:"
                + type + "]->(t)", Map.of("rows", rows));
    }

    private List<String> ids(String label) {
        try (Session s = driver.session()) {
            return s.run("MATCH (n:" + label + ") RETURN n.id AS id ORDER BY id").list(r -> r.get("id").asString());
        }
    }

    private void run(String cypher, Map<String, Object> parameters) {
        try (Session s = driver.session()) {
            s.run(cypher, parameters).consume();
        }
    }

    // -------------------------------------------------------------------- comparison

    private static <T> List<T> levelByLevel(
            de.prgrm.quarkus.neo4j.ogm.runtime.repository.Repository<T> repository, String cypher) {
        return repository.loadRelationsLevelByLevel(repository.queryWithoutRelations(cypher, Map.of()));
    }

    /** The same structure, and the same objects shared, independent of the order of the database's rows. */
    private static void compare(String context, List<?> tree, List<?> levels) {
        assertEquals(sorted(levels), sorted(tree), context + ": the entities with their relationships");
        assertEquals(sharing(levels), sharing(tree), context + ": objects per entity (shared or not)");
    }

    private static List<String> sorted(Collection<?> entities) {
        return entities.stream().map(RelationTreeTest::describe).sorted().toList();
    }

    /** An entity with everything loaded below it; a relationship that was not loaded is {@code null}. */
    private static String describe(Object entity) {
        return switch (entity) {
            case null -> "null";
            case TreeA a -> "A " + a.getId() + " " + a.getName() + " [bs " + list(a.getBs()) + ", cs " + list(a.getCs())
                    + ", pointedBy " + describe(a.getPointedBy()) + ", shallowBs " + list(a.getShallowBs()) + "]";
            case TreeB b -> "B " + b.getId() + " [cs " + list(b.getCs()) + ", d " + describe(b.getD()) + "]";
            case TreeC c -> "C " + c.getId() + " [ds " + list(c.getDs()) + "]";
            case TreeD d -> "D " + d.getId() + " [es " + list(d.getEs()) + "]";
            case TreeE e -> "E " + e.getId();
            default -> throw new IllegalArgumentException(entity.getClass().getName());
        };
    }

    private static String list(Collection<?> entities) {
        return entities == null ? "null" : sorted(entities).toString();
    }

    /** How many distinct objects hold each entity, and how often they are referenced. */
    private static Map<String, String> sharing(List<?> roots) {
        IdentityHashMap<Object, Integer> references = new IdentityHashMap<>();
        for (Object root : roots) {
            walk(root, references);
        }
        Map<String, List<Integer>> perEntity = new TreeMap<>();
        references.forEach((object, count) -> perEntity.computeIfAbsent(key(object), k -> new ArrayList<>())
                .add(count));
        Map<String, String> result = new TreeMap<>();
        perEntity.forEach((key, counts) -> result.put(key, counts.stream().sorted().toList().toString()));
        return result;
    }

    private static void walk(Object entity, IdentityHashMap<Object, Integer> references) {
        if (entity == null) {
            return;
        }
        Integer seen = references.get(entity);
        references.put(entity, seen == null ? 1 : seen + 1);
        if (seen != null) {
            return;
        }
        List<Object> children = new ArrayList<>();
        switch (entity) {
            case TreeA a -> {
                addAll(children, a.getBs());
                addAll(children, a.getCs());
                children.add(a.getPointedBy());
                addAll(children, a.getShallowBs());
            }
            case TreeB b -> {
                addAll(children, b.getCs());
                children.add(b.getD());
            }
            case TreeC c -> addAll(children, c.getDs());
            case TreeD d -> addAll(children, d.getEs());
            default -> {
            }
        }
        children.forEach(child -> walk(child, references));
    }

    private static void addAll(List<Object> into, Collection<?> from) {
        if (from != null) {
            into.addAll(from);
        }
    }

    private static String key(Object entity) {
        return switch (entity) {
            case TreeA a -> "A " + a.getId();
            case TreeB b -> "B " + b.getId();
            case TreeC c -> "C " + c.getId();
            case TreeD d -> "D " + d.getId();
            case TreeE e -> "E " + e.getId();
            default -> throw new IllegalArgumentException(entity.getClass().getName());
        };
    }

    @Test
    void entitiesWithoutRelationshipsInTheDatabaseGetEmptyCollections() {
        run("CREATE (:TreeA {id: 'lonely', name: 'lonely'})", Map.of());
        TreeA lonely = as.findById("lonely");
        assertEquals(List.of(), lonely.getBs());
        assertTrue(lonely.getCs().isEmpty());
        assertNull(lonely.getPointedBy());
        assertEquals(List.of(), lonely.getShallowBs());
    }
}
