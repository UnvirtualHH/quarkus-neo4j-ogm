package de.prgrm.quarkus.neo4j.ogm.it.gods;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.gods.Demigod;
import de.prgrm.quarkus.neo4j.ogm.it.model.gods.God;
import de.prgrm.quarkus.neo4j.ogm.it.model.gods.Human;
import de.prgrm.quarkus.neo4j.ogm.it.model.gods.Location;
import de.prgrm.quarkus.neo4j.ogm.it.model.gods.Monster;
import de.prgrm.quarkus.neo4j.ogm.it.model.gods.Titan;

/**
 * The "Graph of the Gods" (after the TinkerPop/Titan example graph, without edge properties): 12 nodes, 17
 * edges, with cycles, a relationship stored in both directions, several relationship types between the same
 * labels and nodes shared by several paths.
 */
final class GodsFixture {

    static final List<String> LABELS = List.of("Titan", "God", "Demigod", "Human", "Monster", "Location");

    static final String CANONICAL = """
            CREATE (saturn:Titan {name: 'saturn', age: 10000}),
                   (sky:Location {name: 'sky'}), (sea:Location {name: 'sea'}), (tartarus:Location {name: 'tartarus'}),
                   (jupiter:God {name: 'jupiter', age: 5000}), (neptune:God {name: 'neptune', age: 4500}),
                   (pluto:God {name: 'pluto', age: 4000}),
                   (alcmene:Human {name: 'alcmene', age: 45}), (hercules:Demigod {name: 'hercules', age: 30}),
                   (nemean:Monster {name: 'nemean'}), (hydra:Monster {name: 'hydra'}), (cerberus:Monster {name: 'cerberus'}),
                   (jupiter)-[:father]->(saturn), (hercules)-[:father]->(jupiter), (hercules)-[:mother]->(alcmene),
                   (jupiter)-[:brother]->(neptune), (jupiter)-[:brother]->(pluto),
                   (neptune)-[:brother]->(jupiter), (neptune)-[:brother]->(pluto),
                   (pluto)-[:brother]->(jupiter), (pluto)-[:brother]->(neptune),
                   (jupiter)-[:lives]->(sky), (neptune)-[:lives]->(sea), (pluto)-[:lives]->(tartarus),
                   (cerberus)-[:lives]->(tartarus),
                   (hercules)-[:battled]->(nemean), (hercules)-[:battled]->(hydra), (hercules)-[:battled]->(cerberus),
                   (pluto)-[:pet]->(cerberus)
            """;

    private GodsFixture() {
    }

    /** The whole graph as Java objects, every node reachable from hercules; shared nodes are shared instances. */
    static Demigod hercules() {
        Titan saturn = new Titan("saturn", 10000);
        Location sky = new Location("sky");
        Location sea = new Location("sea");
        Location tartarus = new Location("tartarus");
        God jupiter = new God("jupiter", 5000);
        God neptune = new God("neptune", 4500);
        God pluto = new God("pluto", 4000);
        Monster nemean = new Monster("nemean");
        Monster hydra = new Monster("hydra");
        Monster cerberus = new Monster("cerberus");
        Human alcmene = new Human("alcmene", 45);
        Demigod hercules = new Demigod("hercules", 30);

        jupiter.setFather(saturn);
        jupiter.setHome(sky);
        neptune.setHome(sea);
        pluto.setHome(tartarus);
        cerberus.setHome(tartarus);
        jupiter.setBrothers(List.of(neptune, pluto));
        neptune.setBrothers(List.of(jupiter, pluto));
        pluto.setBrothers(List.of(jupiter, neptune));
        pluto.setPets(List.of(cerberus));
        hercules.setFather(jupiter);
        hercules.setMother(alcmene);
        hercules.setBattled(List.of(nemean, hydra, cerberus));
        return hercules;
    }

    static void clean(Driver driver) {
        run(driver, "MATCH (n) WHERE any(l IN labels(n) WHERE l IN $labels) DETACH DELETE n", Map.of("labels", LABELS));
    }

    static void loadCanonical(Driver driver) {
        clean(driver);
        run(driver, CANONICAL, Map.of());
    }

    /**
     * Every node (label, all properties) and every edge of the fixture labels, sorted: two snapshots are equal
     * exactly when the graphs are equal.
     */
    static List<String> snapshot(Driver driver) {
        try (Session s = driver.session()) {
            TreeSet<String> lines = new TreeSet<>();
            s.run("MATCH (n) WHERE any(l IN labels(n) WHERE l IN $labels) RETURN labels(n) AS labels, properties(n) AS props",
                    Map.of("labels", LABELS)).forEachRemaining(
                            r -> lines.add("node " + r.get("labels").asList()
                                    + " " + new TreeMap<>(r.get("props").asMap())));
            s.run("MATCH (a)-[r]->(b) WHERE any(l IN labels(a) WHERE l IN $labels) "
                    + "RETURN a.name + ' -' + type(r) + '-> ' + b.name AS edge, properties(r) AS props",
                    Map.of("labels", LABELS)).forEachRemaining(
                            r -> lines.add("edge " + r.get("edge").asString()
                                    + (r.get("props").asMap().isEmpty() ? "" : " " + new TreeMap<>(r.get("props").asMap()))));
            return new ArrayList<>(lines);
        }
    }

    /** The lines only in {@code after} ("+ ...") and only in {@code before} ("- ..."). */
    static List<String> diff(List<String> before, List<String> after) {
        List<String> changes = new ArrayList<>();
        after.stream().filter(l -> !before.contains(l)).forEach(l -> changes.add("+ " + l));
        before.stream().filter(l -> !after.contains(l)).forEach(l -> changes.add("- " + l));
        return changes;
    }

    static void run(Driver driver, String cypher, Map<String, Object> parameters) {
        try (Session s = driver.session()) {
            s.run(cypher, parameters).consume();
        }
    }
}
