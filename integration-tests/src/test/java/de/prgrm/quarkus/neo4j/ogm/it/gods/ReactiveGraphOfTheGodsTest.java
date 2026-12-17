package de.prgrm.quarkus.neo4j.ogm.it.gods;

import static de.prgrm.quarkus.neo4j.ogm.it.gods.GodsFixture.diff;
import static de.prgrm.quarkus.neo4j.ogm.it.gods.GodsFixture.snapshot;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;

import de.prgrm.quarkus.neo4j.ogm.it.model.gods.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;

/**
 * The reactive API on the "Graph of the Gods": same results as the blocking API, atomic transactions.
 */
@QuarkusTest
public class ReactiveGraphOfTheGodsTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Inject
    Driver driver;

    @Inject
    GodBaseReactiveRepository gods;

    @Inject
    DemigodBaseReactiveRepository demigods;

    @Inject
    MonsterBaseReactiveRepository monsters;

    @Inject
    LocationBaseReactiveRepository locations;

    @Inject
    TitanBaseReactiveRepository titans;

    @Inject
    DemigodBaseRepository blockingDemigods;

    @Inject
    ReactiveTransactionManager txManager;

    @BeforeEach
    void load() {
        GodsFixture.loadCanonical(driver);
    }

    @AfterEach
    void clean() {
        GodsFixture.clean(driver);
    }

    @Test
    void oneCreateWritesTheWholeCanonicalGraph() {
        List<String> canonical = snapshot(driver);
        GodsFixture.clean(driver);

        await(demigods.create(GodsFixture.hercules()));

        assertEquals(canonical, snapshot(driver));
    }

    @Test
    void loadsTheSameGraphAsTheBlockingApi() {
        Demigod reactive = await(demigods.findById("hercules"));
        Demigod blocking = blockingDemigods.findById("hercules");

        assertEquals(describe(blocking), describe(reactive));
        assertEquals("saturn", await(titans.grandfatherOf("hercules")).getName());
        assertEquals(List.of("jupiter", "neptune"), names(await(gods.brothersOf("pluto"))));
    }

    @Test
    void savingEverythingAsLoadedChangesNothing() {
        List<String> before = snapshot(driver);

        for (God god : await(gods.findAll().collect().asList())) {
            await(gods.update(god));
        }
        for (Location location : await(locations.findAll().collect().asList())) {
            await(locations.update(location));
        }
        for (Demigod demigod : await(demigods.findAll().collect().asList())) {
            await(demigods.update(demigod));
        }

        assertEquals(List.of(), diff(before, snapshot(driver)));
    }

    @Test
    void severalChangesInOneTransactionAreSeenInsideAndCommittedTogether() {
        List<String> before = snapshot(driver);

        God pluto = await(txManager.inTransaction(ctx -> monsters.deleteById(ctx, "cerberus")
                .chain(() -> gods.findById(ctx, "neptune"))
                .chain(neptune -> {
                    neptune.setHome(new Location("tartarus"));
                    return gods.update(ctx, neptune);
                })
                .chain(() -> gods.findById(ctx, "pluto"))));

        // read inside the transaction: its own writes are visible, relationships included
        assertEquals(List.of(), names(pluto.getPets()));
        assertEquals(List.of(
                "+ edge neptune -lives-> tartarus",
                "- edge cerberus -lives-> tartarus",
                "- edge hercules -battled-> cerberus",
                "- edge neptune -lives-> sea",
                "- edge pluto -pet-> cerberus",
                "- node [Monster] {name=cerberus}"), diff(before, snapshot(driver)).stream().sorted().toList());
    }

    @Test
    void aFailingTransactionLeavesTheGraphUntouched() {
        List<String> before = snapshot(driver);

        assertThrows(IllegalStateException.class, () -> await(txManager.inTransaction(ctx -> monsters
                .deleteById(ctx, "cerberus")
                .chain(() -> gods.findById(ctx, "jupiter"))
                .chain(jupiter -> {
                    jupiter.setBrothers(new ArrayList<>());
                    jupiter.setAge(1);
                    return gods.update(ctx, jupiter);
                })
                .chain(() -> demigods.create(ctx, new Demigod("perseus", 20)))
                .chain(() -> Uni.createFrom().failure(new IllegalStateException("the oracle said no"))))));

        assertEquals(List.of(), diff(before, snapshot(driver)));
    }

    @Test
    void concurrentReadsSeeTheSameGraph() {
        String expected = describe(blockingDemigods.findById("hercules"));
        List<String> results = await(Multi.createFrom().range(0, 50)
                .onItem().transformToUni(i -> demigods.findById("hercules")).merge(16)
                .map(ReactiveGraphOfTheGodsTest::describe)
                .collect().asList());

        assertEquals(50, results.size());
        results.forEach(result -> assertEquals(expected, result));
    }

    @Test
    void concurrentUpdatesOfSharedNodesKeepTheGraphConsistent() {
        // every god adopts the same new monster at the same time: it must exist once, linked to all three
        List<Uni<God>> updates = new ArrayList<>();
        for (String name : List.of("jupiter", "neptune", "pluto")) {
            updates.add(gods.findById(name).chain(god -> {
                List<Monster> pets = new ArrayList<>(god.getPets() == null ? List.of() : god.getPets());
                pets.add(new Monster("pegasus"));
                god.setPets(pets);
                return gods.update(god);
            }));
        }
        await(Uni.join().all(updates).andFailFast());

        List<String> after = snapshot(driver);
        assertEquals(1, after.stream().filter(l -> l.equals("node [Monster] {name=pegasus}")).count());
        assertEquals(3, after.stream().filter(l -> l.endsWith("-pet-> pegasus")).count());
    }

    private static String describe(Demigod d) {
        return d.getName() + " " + d.getAge() + " father=" + d.getFather().getName() + "/"
                + d.getFather().getFather().getName() + " brothers=" + names(d.getFather().getBrothers())
                + " mother=" + d.getMother().getName() + " battled=" + names(d.getBattled())
                + " homes=" + d.getBattled().stream().map(m -> m.getHome() == null ? "-" : m.getHome().getName())
                        .sorted().toList();
    }

    private static List<String> names(Collection<? extends Named> entities) {
        return entities == null ? List.of() : entities.stream().map(Named::getName).sorted().toList();
    }

    private static <T> T await(Uni<T> uni) {
        return uni.await().atMost(TIMEOUT);
    }
}
