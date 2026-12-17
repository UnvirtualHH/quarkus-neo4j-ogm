package de.prgrm.quarkus.neo4j.ogm.it.gods;

import static de.prgrm.quarkus.neo4j.ogm.it.gods.GodsFixture.diff;
import static de.prgrm.quarkus.neo4j.ogm.it.gods.GodsFixture.snapshot;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;

import de.prgrm.quarkus.neo4j.ogm.it.model.gods.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter.Operator;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sort;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Traversals, updates, unlinks and deletes on the "Graph of the Gods". Every write is checked against a full
 * snapshot of the graph: it must change exactly what it is meant to change, nothing else.
 */
@QuarkusTest
public class GraphOfTheGodsTest {

    @Inject
    Driver driver;

    @Inject
    TitanBaseRepository titans;

    @Inject
    GodBaseRepository gods;

    @Inject
    DemigodBaseRepository demigods;

    @Inject
    MonsterBaseRepository monsters;

    @Inject
    LocationBaseRepository locations;

    @Inject
    HumanBaseRepository humans;

    @BeforeEach
    void load() {
        GodsFixture.loadCanonical(driver);
    }

    @AfterEach
    void clean() {
        GodsFixture.clean(driver);
    }

    // ------------------------------------------------------------------ building the graph

    @Test
    void oneCreateWritesTheWholeCanonicalGraph() {
        List<String> canonical = snapshot(driver);
        assertEquals(29, canonical.size(), "12 nodes + 17 edges");
        GodsFixture.clean(driver);

        Demigod hercules = GodsFixture.hercules();
        assertSame(hercules, demigods.create(hercules));

        assertEquals(canonical, snapshot(driver));
    }

    @Test
    void mergingTheObjectGraphAgainChangesNothing() {
        List<String> before = snapshot(driver);

        demigods.merge(GodsFixture.hercules());
        demigods.merge(GodsFixture.hercules());

        assertEquals(List.of(), diff(before, snapshot(driver)));
    }

    @Test
    void savingEverythingAsLoadedChangesNothing() {
        List<String> before = snapshot(driver);

        titans.findAll().forEach(titans::update);
        gods.findAll().forEach(gods::update);
        demigods.findAll().forEach(demigods::update);
        humans.findAll().forEach(humans::update);
        monsters.findAll().forEach(monsters::update);
        locations.findAll().forEach(locations::update);

        assertEquals(List.of(), diff(before, snapshot(driver)), "a loaded graph round-trips unchanged");
    }

    // ------------------------------------------------------------------ loading

    @Test
    void loadingFollowsTheGraphUpToTheDepthLimit() {
        Demigod hercules = demigods.findById("hercules");

        assertEquals(30, hercules.getAge());
        assertEquals("jupiter", hercules.getFather().getName());
        assertEquals(5000, hercules.getFather().getAge());
        assertEquals("saturn", hercules.getFather().getFather().getName());
        assertEquals("alcmene", hercules.getMother().getName());
        assertEquals(List.of("cerberus", "hydra", "nemean"), names(hercules.getBattled()));
        Monster cerberus = hercules.getBattled().stream().filter(m -> m.getName().equals("cerberus")).findFirst()
                .orElseThrow();
        assertEquals("tartarus", cerberus.getHome().getName());
        assertEquals(List.of("neptune", "pluto"), names(hercules.getFather().getBrothers()));
    }

    @Test
    void cyclesAndBothDirectionsLoadEachNeighbourOnce() {
        List<God> all = gods.findAll();
        assertEquals(List.of("jupiter", "neptune", "pluto"), names(all));
        for (God god : all) {
            List<String> brothers = names(god.getBrothers());
            assertEquals(2, brothers.size(), god + " " + brothers);
            assertFalse(brothers.contains(god.getName()));
        }
        God pluto = gods.findById("pluto");
        assertEquals(List.of("cerberus"), names(pluto.getPets()));
        assertEquals("tartarus", pluto.getHome().getName());
        assertNull(pluto.getFather(), "no father edge");
        assertTrue(pluto.getChildren() == null || pluto.getChildren().isEmpty());
    }

    @Test
    void incomingRelationshipsAreLoaded() {
        assertEquals(List.of("jupiter"), names(titans.findById("saturn").getChildren()));
        Location tartarus = locations.findById("tartarus");
        assertEquals(List.of("pluto"), names(tartarus.getResidents()));
        assertEquals(List.of("cerberus"), names(tartarus.getMonsters()));
        assertEquals(List.of("hercules"), names(gods.findById("jupiter").getChildren()));
        assertEquals(List.of("hercules"), names(humans.findById("alcmene").getChildren()));
        assertTrue(locations.findById("sky").getMonsters() == null || locations.findById("sky").getMonsters().isEmpty());
    }

    @Test
    void traversalQueries() {
        assertEquals("saturn", titans.grandfatherOf("hercules").getName());
        assertEquals(List.of("jupiter", "neptune"), names(gods.brothersOf("pluto")));
        assertEquals(List.of("cerberus"), names(monsters.foughtByIn("hercules", "tartarus")));
        assertEquals(List.of(), names(monsters.foughtByIn("hercules", "sky")));
        assertEquals(3L, demigods.battleCount("hercules"));
        assertEquals(0L, demigods.battleCount("nobody"));
        assertTrue(demigods.hasDivineFather("hercules"));
        assertFalse(demigods.hasDivineFather("nobody"));
        assertEquals(List.of("tartarus"), names(locations.homesOfPetsOf("pluto")));
    }

    @Test
    void pagingFilteringAndSortingOverTraversals() {
        var oldest = gods.findAllPaged(Pageable.of(0, 2), Sortable.by(Sort.desc("age")));
        assertEquals(List.of("jupiter", "neptune"), oldest.content().stream().map(God::getName).toList());
        assertEquals(3, oldest.totalElements());
        assertEquals(2, oldest.totalPages());

        var young = gods.queryPaged("MATCH (n:God)-[:lives]->(:Location)", Filter.by("age", Operator.LT, 4800),
                Pageable.of(0, 10), Sortable.by(Sort.asc("name")));
        assertEquals(List.of("neptune", "pluto"), young.content().stream().map(God::getName).toList());

        // a node reached on several paths is counted once
        var brothers = gods.queryPaged("MATCH (n:God)-[:brother]-(:God)", (Filter) null, Pageable.of(0, 10),
                Sortable.by(Sort.asc("name")));
        assertEquals(3, brothers.totalElements());

        var notInTheSky = gods.queryPaged("MATCH (n:God)-[:lives]->(l:Location) WHERE l.name <> $place",
                Filter.or().add("name", Operator.EQ, "pluto").add("age", Operator.GT, 4400),
                java.util.Map.of("place", "sky"), Pageable.of(0, 10), Sortable.by(Sort.asc("name")));
        assertEquals(List.of("neptune", "pluto"), notInTheSky.content().stream().map(God::getName).toList());
    }

    // ------------------------------------------------------------------ writing

    @Test
    void newBattleCreatesOnlyWhatIsNew() {
        List<String> before = snapshot(driver);
        Demigod hercules = demigods.findById("hercules");
        hercules.getFather().setAge(1); // a change to an existing related node is not saved

        Monster cyclops = new Monster("cyclops");
        cyclops.setHome(new Location("etna"));
        List<Monster> battled = new ArrayList<>(hercules.getBattled());
        battled.add(cyclops);
        hercules.setBattled(battled);
        demigods.update(hercules);

        assertEquals(List.of(
                "+ edge cyclops -lives-> etna",
                "+ edge hercules -battled-> cyclops",
                "+ node [Location] {name=etna}",
                "+ node [Monster] {name=cyclops}"), sorted(diff(before, snapshot(driver))));
    }

    @Test
    void unlinkingAPetRemovesOnlyThatEdge() {
        List<String> before = snapshot(driver);
        God pluto = gods.findById("pluto");
        pluto.setPets(new ArrayList<>());
        gods.update(pluto);

        assertEquals(List.of("- edge pluto -pet-> cerberus"), diff(before, snapshot(driver)));
    }

    @Test
    void aBrotherFallsOutInBothDirections() {
        List<String> before = snapshot(driver);
        God neptune = gods.findById("neptune");
        neptune.setBrothers(List.of(new God("pluto", null)));
        gods.update(neptune);

        assertEquals(List.of("- edge jupiter -brother-> neptune", "- edge neptune -brother-> jupiter"),
                sorted(diff(before, snapshot(driver))));
    }

    @Test
    void movingReplacesTheSingleRelationship() {
        List<String> before = snapshot(driver);
        God neptune = gods.findById("neptune");
        neptune.setHome(new Location("sky")); // a stub: sky keeps its properties
        gods.update(neptune);

        assertEquals(List.of("+ edge neptune -lives-> sky", "- edge neptune -lives-> sea"),
                diff(before, snapshot(driver)));
    }

    @Test
    void reconcilingAnIncomingRelationship() {
        List<String> before = snapshot(driver);
        Location tartarus = locations.findById("tartarus");
        tartarus.setMonsters(List.of(new Monster("hydra")));
        locations.update(tartarus);

        assertEquals(List.of("+ edge hydra -lives-> tartarus", "- edge cerberus -lives-> tartarus"),
                diff(before, snapshot(driver)));
    }

    @Test
    void deletingANodeRemovesAllItsEdges() {
        List<String> before = snapshot(driver);
        monsters.deleteById("cerberus");

        assertEquals(List.of(
                "- edge cerberus -lives-> tartarus",
                "- edge hercules -battled-> cerberus",
                "- edge pluto -pet-> cerberus",
                "- node [Monster] {name=cerberus}"), sorted(diff(before, snapshot(driver))));
        assertEquals(List.of("hydra", "nemean"), names(demigods.findById("hercules").getBattled()));
    }

    @Test
    void newNodesThroughAnIncomingRelationshipBringTheirOwnRelationships() {
        List<String> before = snapshot(driver);
        God jupiter = gods.findById("jupiter");
        Demigod perseus = new Demigod("perseus", 20);
        perseus.setMother(new Human("danae", 25));
        perseus.setBattled(List.of(new Monster("medusa"), new Monster("hydra"))); // hydra exists: linked only
        List<Demigod> children = new ArrayList<>(jupiter.getChildren());
        children.add(perseus);
        jupiter.setChildren(children);
        gods.update(jupiter);

        assertEquals(List.of(
                "+ edge perseus -battled-> hydra",
                "+ edge perseus -battled-> medusa",
                "+ edge perseus -father-> jupiter",
                "+ edge perseus -mother-> danae",
                "+ node [Demigod] {age=20, name=perseus}",
                "+ node [Human] {age=25, name=danae}",
                "+ node [Monster] {name=medusa}"), sorted(diff(before, snapshot(driver))));
        assertEquals(List.of("hercules", "perseus"), names(gods.findById("jupiter").getChildren()));
    }

    @Test
    void deletingASubgraphInOneBatch() {
        List<String> before = snapshot(driver);
        gods.deleteAllByIds(List.of("neptune", "pluto", "nobody"));

        List<String> changes = diff(before, snapshot(driver));
        assertEquals(2, changes.stream().filter(l -> l.startsWith("- node")).count(), changes.toString());
        assertTrue(changes.stream().allMatch(l -> l.startsWith("- ")), changes.toString());
        assertTrue(changes.stream().filter(l -> l.startsWith("- edge")).allMatch(
                l -> l.contains("neptune") || l.contains("pluto")), changes.toString());
        assertEquals(List.of(), names(gods.findById("jupiter").getBrothers()));
        assertEquals(List.of("cerberus"), names(locations.findById("tartarus").getMonsters()));
    }

    @Test
    void transactionalVoidQuery() {
        List<String> before = snapshot(driver);
        gods.moveOut("pluto");
        assertEquals(List.of("- edge pluto -lives-> tartarus"), diff(before, snapshot(driver)));
        assertNull(gods.findById("pluto").getHome());
    }

    @Test
    void propertyChangesOnTheRootAreSavedNullRemovesThem() {
        List<String> before = snapshot(driver);
        God jupiter = gods.findById("jupiter");
        jupiter.setAge(null);
        gods.update(jupiter);

        assertEquals(List.of("+ node [God] {name=jupiter}", "- node [God] {age=5000, name=jupiter}"),
                diff(before, snapshot(driver)));
    }

    private static List<String> names(Collection<? extends Named> entities) {
        return entities == null ? List.of() : entities.stream().map(Named::getName).sorted().toList();
    }

    private static List<String> sorted(List<String> lines) {
        return lines.stream().sorted().toList();
    }
}
