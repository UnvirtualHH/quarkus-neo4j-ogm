package de.prgrm.quarkus.neo4j.ogm.it.modelbased;

import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Peer;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerActions.Action;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerActions.PeerStore;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerModel.ExpectedFailure;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Paged;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager.ReactiveTxContext;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.TransactionManager;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.mutiny.Uni;
import net.jqwik.engine.SourceOfRandomness;

/**
 * Model-based tests: random sequences of operations (generated with jqwik) run against the OGM and against an
 * in-memory {@link PeerModel reference model}. After every operation the whole database must equal the model,
 * every read must return what the model has, and every failure must be one the model expects. A failing
 * sequence is shrunk to a minimal one before it is reported, together with the seed to replay it.
 * <p>
 * The jqwik engine cannot inject CDI beans, so the generators are used inside {@code @QuarkusTest}. Tune with
 * {@code -Dmbt.seed=...} (replay), {@code -Dmbt.tries=...} and {@code -Dmbt.steps=...}.
 */
@QuarkusTest
public class ModelBasedPeerTest {

    private static final int TRIES = Integer.getInteger("mbt.tries", 40);
    private static final int STEPS = Integer.getInteger("mbt.steps", 30);
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Inject
    Driver driver;

    @Inject
    PeerBaseRepository peers;

    @Inject
    PeerBaseReactiveRepository reactivePeers;

    @Inject
    TransactionManager txManager;

    @Inject
    ReactiveTransactionManager reactiveTxManager;

    @AfterEach
    void clean() {
        run("MATCH (n:Peer) DETACH DELETE n");
    }

    @Test
    void blockingApiMatchesTheModel() {
        check(blockingStore(), TRIES);
    }

    @Test
    void reactiveApiMatchesTheModel() {
        check(reactiveStore(), Math.max(1, TRIES / 2));
    }

    // ------------------------------------------------------------------------ runner

    private void check(PeerStore store, int tries) {
        long baseSeed = Long.getLong("mbt.seed", new Random().nextLong());
        Statistics statistics = new Statistics();
        for (int i = 0; i < tries; i++) {
            long seed = baseSeed + i;
            List<Action> actions = generate(seed, STEPS);
            Failure failure = execute(actions, store, statistics);
            if (failure != null) {
                List<Action> failing = actions.subList(0, failure.step() + 1);
                List<Action> minimal = shrink(failing, store);
                Failure minimalFailure = execute(minimal, store);
                fail("Model-based test failed (replay with -Dmbt.seed=" + seed + " -Dmbt.tries=1), shrunk from "
                        + failing.size() + " to " + minimal.size() + " steps:\n"
                        + IntStream.range(0, minimal.size()).mapToObj(n -> "  " + (n + 1) + ". " + minimal.get(n))
                                .collect(Collectors.joining("\n"))
                        + "\n" + minimalFailure.message());
            }
        }
        System.out.println("Model-based test, seed " + baseSeed + ", " + tries + " x " + STEPS + " steps: " + statistics);
    }

    /** What the generated sequences covered, to see that they exercise something. */
    static final class Statistics {
        final Map<String, Integer> actions = new java.util.TreeMap<>();
        int expectedFailures;
        int maxNodes;
        int maxEdges;
        long edges;
        long states;

        void record(Action action, boolean expectedFailure, PeerModel model) {
            actions.merge(action.toString().split(" ")[0], 1, Integer::sum);
            if (expectedFailure) {
                expectedFailures++;
            }
            List<String> snapshot = model.snapshot();
            int edgeCount = (int) snapshot.stream().filter(l -> l.startsWith("edge")).count();
            maxNodes = Math.max(maxNodes, snapshot.size() - edgeCount);
            maxEdges = Math.max(maxEdges, edgeCount);
            edges += edgeCount;
            states++;
        }

        @Override
        public String toString() {
            return actions + ", expected failures " + expectedFailures + ", max nodes " + maxNodes + ", max edges "
                    + maxEdges + ", mean edges " + (states == 0 ? 0 : edges / states);
        }
    }

    /** A random sequence of actions; each is generated from the state the previous ones lead to. */
    private static List<Action> generate(long seed, int steps) {
        SourceOfRandomness.create(Long.toString(seed));
        PeerModel model = new PeerModel();
        List<Action> actions = new ArrayList<>();
        for (int i = 0; i < steps; i++) {
            Action action = PeerActions.next(model);
            try {
                action.apply(model);
            } catch (ExpectedFailure expected) {
                // generated on purpose: the OGM must fail the same way
            }
            actions.add(action);
        }
        return actions;
    }

    record Failure(int step, String message) {
    }

    private Failure execute(List<Action> actions, PeerStore store) {
        return execute(actions, store, null);
    }

    /** Runs the actions on an empty database; the first deviation from the model, or {@code null}. */
    private Failure execute(List<Action> actions, PeerStore store, Statistics statistics) {
        clean();
        PeerModel model = new PeerModel();
        for (int step = 0; step < actions.size(); step++) {
            Action action = actions.get(step);
            PeerModel before = model.copy();
            ExpectedFailure expected = null;
            try {
                action.apply(model);
            } catch (ExpectedFailure e) {
                expected = e;
            }
            try {
                action.run(store, before);
                if (expected != null) {
                    return new Failure(step, "step " + (step + 1) + " should have failed with "
                            + expected.type.getSimpleName() + " (" + expected.getMessage() + ")");
                }
            } catch (AssertionError e) {
                return new Failure(step, "step " + (step + 1) + " read differs from the model: " + e.getMessage());
            } catch (RuntimeException e) {
                if (expected == null || !expected.type.isInstance(e)) {
                    return new Failure(step, "step " + (step + 1) + " failed unexpectedly: " + e
                            + (expected == null ? "" : " (expected " + expected.type.getSimpleName() + ")"));
                }
            }
            if (statistics != null) {
                statistics.record(action, expected != null, model);
            }
            List<String> actual = snapshot();
            List<String> wanted = model.snapshot();
            if (!actual.equals(wanted)) {
                List<String> diff = new ArrayList<>();
                actual.stream().filter(l -> !wanted.contains(l)).forEach(l -> diff.add("  unexpected: " + l));
                wanted.stream().filter(l -> !actual.contains(l)).forEach(l -> diff.add("  missing:    " + l));
                return new Failure(step, "after step " + (step + 1) + " the database differs from the model:\n"
                        + String.join("\n", diff));
            }
        }
        return null;
    }

    /**
     * Removes chunks of actions, then single actions, then simplifies the remaining actions one by one, as
     * long as the sequence still fails.
     */
    private List<Action> shrink(List<Action> failing, PeerStore store) {
        List<Action> current = new ArrayList<>(failing);
        int[] budget = { 600 };
        int chunk = Math.max(1, current.size() / 2);
        while (chunk >= 1 && budget[0] > 0) {
            boolean removed = false;
            for (int start = current.size() - chunk; start >= 0 && budget[0] > 0; start -= chunk) {
                List<Action> candidate = new ArrayList<>(current.subList(0, start));
                candidate.addAll(current.subList(start + chunk, current.size()));
                budget[0]--;
                if (!candidate.isEmpty() && execute(candidate, store) != null) {
                    current = candidate;
                    removed = true;
                }
            }
            if (!removed) {
                chunk /= 2;
            }
        }
        boolean simplified = true;
        while (simplified && budget[0] > 0) {
            simplified = false;
            for (int i = 0; i < current.size() && budget[0] > 0; i++) {
                for (Action simpler : current.get(i).simplifications()) {
                    if (budget[0]-- <= 0) {
                        break;
                    }
                    List<Action> candidate = new ArrayList<>(current);
                    candidate.set(i, simpler);
                    if (execute(candidate, store) != null) {
                        current = candidate;
                        simplified = true;
                        break;
                    }
                }
            }
        }
        return current;
    }

    /** All Peer nodes and edges, sorted; NEAR (undirected) with its end points ordered. */
    private List<String> snapshot() {
        try (Session s = driver.session()) {
            List<String> lines = new ArrayList<>();
            s.run("MATCH (n:Peer) RETURN n.id AS id, n.name AS name, keys(n) AS keys").forEachRemaining(r -> lines
                    .add("node " + r.get("id").asString()
                            + (r.get("name").isNull() ? "" : " name=" + r.get("name").asString())
                            + (r.get("keys").size() > (r.get("name").isNull() ? 1 : 2) ? " keys=" + r.get("keys") : "")));
            s.run("MATCH (a:Peer)-[r]->(b) RETURN type(r) AS type, a.id AS a, b.id AS b, labels(b) AS labels")
                    .forEachRemaining(r -> {
                        String type = r.get("type").asString();
                        String a = r.get("a").asString();
                        String b = r.get("b").isNull() ? String.valueOf(r.get("labels")) : r.get("b").asString();
                        lines.add("edge " + (type.equals("NEAR") ? PeerModel.near(a, b) : PeerModel.edge(type, a, b)));
                    });
            return lines.stream().sorted().toList();
        }
    }

    private void run(String cypher) {
        try (Session s = driver.session()) {
            s.run(cypher, Map.of()).consume();
        }
    }

    // ------------------------------------------------------------------------ stores

    private PeerStore blockingStore() {
        return new PeerStore() {
            public void create(Peer peer) {
                peers.create(peer);
            }

            public void createAll(List<Peer> list) {
                peers.createAll(list);
            }

            public void createAllBatch(List<Peer> list) {
                peers.createAllBatch(list);
            }

            public void update(Peer peer) {
                peers.update(peer);
            }

            public void merge(Peer peer) {
                peers.merge(peer);
            }

            public void mergeAllBatch(List<Peer> list) {
                peers.mergeAllBatch(list);
            }

            public void deleteById(String id) {
                peers.deleteById(id);
            }

            public void deleteAllByIds(List<Object> ids) {
                peers.deleteAllByIds(ids);
            }

            public Peer findById(String id) {
                return peers.findById(id);
            }

            public List<Peer> findAll() {
                return peers.findAll();
            }

            public Paged<Peer> queryPaged(String base, Filter filter, Pageable pageable, Sortable sortable) {
                return peers.queryPaged(base, filter, pageable, sortable);
            }

            public void inTransaction(Consumer<PeerStore> work) {
                // what the @Transactional interceptor does
                txManager.beginScope();
                try {
                    work.accept(this);
                } catch (RuntimeException | Error e) {
                    txManager.rollbackAndClose();
                    throw e;
                }
                txManager.commitAndClose();
            }
        };
    }

    private PeerStore reactiveStore() {
        return reactiveStore(null);
    }

    /** The reactive API; with a context, every operation joins that transaction. */
    private PeerStore reactiveStore(ReactiveTxContext ctx) {
        return new PeerStore() {
            public void create(Peer peer) {
                await(ctx == null ? reactivePeers.create(peer) : reactivePeers.create(ctx, peer));
            }

            public void createAll(List<Peer> list) {
                await(ctx == null ? reactivePeers.createAll(list) : reactivePeers.createAll(ctx, list));
            }

            public void createAllBatch(List<Peer> list) {
                await(ctx == null ? reactivePeers.createAllBatch(list) : reactivePeers.createAllBatch(ctx, list));
            }

            public void update(Peer peer) {
                await(ctx == null ? reactivePeers.update(peer) : reactivePeers.update(ctx, peer));
            }

            public void merge(Peer peer) {
                await(ctx == null ? reactivePeers.merge(peer) : reactivePeers.merge(ctx, peer));
            }

            public void mergeAllBatch(List<Peer> list) {
                await(ctx == null ? reactivePeers.mergeAllBatch(list) : reactivePeers.mergeAllBatch(ctx, list));
            }

            public void deleteById(String id) {
                await(ctx == null ? reactivePeers.deleteById(id) : reactivePeers.deleteById(ctx, id));
            }

            public void deleteAllByIds(List<Object> ids) {
                await(ctx == null ? reactivePeers.deleteAllByIds(ids) : reactivePeers.deleteAllByIds(ctx, ids));
            }

            public Peer findById(String id) {
                return await(ctx == null ? reactivePeers.findById(id) : reactivePeers.findById(ctx, id));
            }

            public List<Peer> findAll() {
                return await((ctx == null ? reactivePeers.findAll() : reactivePeers.findAll(ctx)).collect().asList());
            }

            public Paged<Peer> queryPaged(String base, Filter filter, Pageable pageable, Sortable sortable) {
                return await(ctx == null ? reactivePeers.queryPaged(base, filter, pageable, sortable)
                        : reactivePeers.queryPaged(ctx, base, filter, Map.of(), pageable, sortable));
            }

            public void inTransaction(Consumer<PeerStore> work) {
                ReactiveTxContext tx = await(reactiveTxManager.begin());
                try {
                    work.accept(reactiveStore(tx));
                } catch (RuntimeException | Error e) {
                    await(reactiveTxManager.rollback(tx));
                    throw e;
                }
                await(reactiveTxManager.commit(tx));
            }
        };
    }

    private static <T> T await(Uni<T> uni) {
        return uni.await().atMost(TIMEOUT);
    }
}
