package de.prgrm.quarkus.neo4j.ogm.it.modelbased;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Peer;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerActions.Action;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerModel.ExpectedFailure;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.NotFoundRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.RepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.TransientRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.TransactionManager;
import io.quarkus.test.junit.QuarkusTest;
import net.jqwik.api.Arbitraries;
import net.jqwik.engine.SourceOfRandomness;

/**
 * The OGM under concurrency, for the blocking and the reactive API, against the {@link PeerModel reference model}:
 * <ul>
 * <li><b>Writes are serializable.</b> Several saves, deletes and explicit transactions of them run at the same
 * time; the database afterwards, and which of them failed how, must be what running them one after another in
 * <em>some</em> order gives in the model (every order is tried). Half of the rounds crowd all writes onto two
 * nodes. A transaction that failed transiently (a deadlock in an explicit transaction, which the OGM does not
 * retry) must have had no effect. A failing round is minimized: the fewest of its actions that still fail
 * when run again on the state before.</li>
 * <li><b>Concurrent reads return what the model has</b>, on a graph that does not change: no state is shared
 * between concurrent operations.</li>
 * <li><b>Reads during writes do not fail</b> and return complete entities, also when nodes vanish between the
 * queries of one load.</li>
 * </ul>
 * Tune with {@code -Dconcurrency.seed=...}, {@code -Dconcurrency.rounds=...}, {@code -Dconcurrency.width=...} and
 * {@code -Dconcurrency.graphs=...}.
 */
@QuarkusTest
public class ConcurrentPeerTest {

    private static final int ROUNDS = Integer.getInteger("concurrency.rounds", 60);
    private static final int WIDTH = Integer.getInteger("concurrency.width", 5);
    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    private static final int GRAPHS = Integer.getInteger("concurrency.graphs", 8);
    private static final int READS_PER_GRAPH = 200;
    private static final int READERS = 16;
    /** How often a set of actions is run again to see whether it still fails, when minimizing. */
    private static final int REPEATS = 60;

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
        try (Session s = driver.session()) {
            s.run("MATCH (n:Peer) DETACH DELETE n").consume();
        }
    }

    @Test
    void concurrentBlockingWritesAreSerializable() throws Exception {
        check(PeerStores.blocking(peers, txManager));
    }

    @Test
    void concurrentReactiveWritesAreSerializable() throws Exception {
        check(PeerStores.reactive(reactivePeers, reactiveTxManager, null));
    }

    @Test
    void concurrentBlockingReadsMatchTheModel() throws Exception {
        checkReads(PeerStores.blocking(peers, null));
    }

    @Test
    void concurrentReactiveReadsMatchTheModel() throws Exception {
        checkReads(PeerStores.reactive(reactivePeers, null, null));
    }

    /**
     * Many reads at the same time on a graph that does not change: each must return exactly what the model
     * has, as when run alone (no state shared between concurrent operations of the OGM).
     */
    private void checkReads(PeerActions.PeerStore store) throws Exception {
        long seed = Long.getLong("concurrency.seed", new Random().nextLong());
        SourceOfRandomness.create(Long.toString(seed));
        ExecutorService pool = Executors.newFixedThreadPool(READERS);
        int reads = 0;
        try {
            for (int graph = 0; graph < GRAPHS; graph++) {
                clean();
                PeerModel model = new PeerModel();
                for (int step = 0; step < 30; step++) {
                    Action write = PeerActions.action(model).sample();
                    if (!concurrent(write)) {
                        continue;
                    }
                    try {
                        write.apply(model);
                    } catch (ExpectedFailure e) {
                        continue;
                    }
                    write.run(store, null);
                }
                assertEquals(model.snapshot(), PeerStores.snapshot(driver), "graph written serially");

                List<Action> batch = new ArrayList<>();
                while (batch.size() < READS_PER_GRAPH) {
                    Action read = PeerActions.action(model).sample();
                    if (read instanceof PeerActions.Check || read instanceof PeerActions.CheckAll
                            || read instanceof PeerActions.Query) {
                        batch.add(read);
                    }
                }
                CountDownLatch start = new CountDownLatch(1);
                List<Future<String>> futures = new ArrayList<>();
                PeerModel state = model;
                for (Action read : batch) {
                    ExpectedFailure expected = null;
                    try {
                        read.apply(state.copy()); // a read changes nothing, but may be expected to fail
                    } catch (ExpectedFailure e) {
                        expected = e;
                    }
                    ExpectedFailure expectedFailure = expected;
                    futures.add(pool.submit(() -> {
                        start.await();
                        try {
                            read.run(store, state);
                            return expectedFailure == null ? null : read + "\n    did not fail, expected " + expectedFailure;
                        } catch (AssertionError | RuntimeException e) {
                            return expectedFailure != null && expectedFailure.type.isInstance(e) ? null
                                    : read + "\n    " + e;
                        }
                    }));
                }
                start.countDown();
                List<String> failures = new ArrayList<>();
                for (Future<String> future : futures) {
                    String failure = future.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                    if (failure != null) {
                        failures.add(failure);
                    }
                }
                reads += batch.size();
                if (!failures.isEmpty()) {
                    fail(failures.size() + " of " + batch.size() + " concurrent reads differ from the model on graph "
                            + (graph + 1) + " (replay with -Dconcurrency.seed=" + seed + "), e.g.:\n  "
                            + String.join("\n  ", failures.subList(0, Math.min(5, failures.size()))));
                }
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.println("Concurrency test, seed " + seed + ": " + reads + " reads, " + READERS
                + " at a time, all as the model");
    }

    @Test
    void blockingReadsDuringWritesDoNotFail() throws Exception {
        checkReadsDuringWrites(PeerStores.blocking(peers, txManager));
    }

    @Test
    void reactiveReadsDuringWritesDoNotFail() throws Exception {
        checkReadsDuringWrites(PeerStores.reactive(reactivePeers, reactiveTxManager, null));
    }

    /**
     * Reads while saves and deletes run: what they return depends on the timing (each statement sees what is
     * committed when it runs), but they must not fail other than as documented (a node not found), and every
     * entity they return must be complete, also when nodes vanish between the queries of one load.
     */
    private void checkReadsDuringWrites(PeerActions.PeerStore store) throws Exception {
        long seed = Long.getLong("concurrency.seed", new Random().nextLong());
        SourceOfRandomness.create(Long.toString(seed));
        clean();
        PeerModel model = new PeerModel();
        List<Action> writes = new ArrayList<>();
        List<Action> reads = new ArrayList<>();
        while (writes.size() < 300 || reads.size() < 600) {
            Action action = PeerActions.action(model).sample();
            if (concurrent(action) && writes.size() < 300) {
                try {
                    action.apply(model); // keeps the generated writes meaningful
                } catch (ExpectedFailure e) {
                    // the database will tell
                }
                writes.add(action);
            } else if ((action instanceof PeerActions.Check || action instanceof PeerActions.CheckAll
                    || action instanceof PeerActions.Query) && reads.size() < 600) {
                reads.add(action);
            }
        }
        ExecutorService pool = Executors.newFixedThreadPool(4 + READERS);
        java.util.Queue<Action> pendingWrites = new java.util.concurrent.ConcurrentLinkedQueue<>(writes);
        java.util.Queue<Action> pendingReads = new java.util.concurrent.ConcurrentLinkedQueue<>(reads);
        List<String> failures = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicInteger readCount = new java.util.concurrent.atomic.AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    for (Action write = pendingWrites.poll(); write != null; write = pendingWrites.poll()) {
                        try {
                            write.run(store, null);
                        } catch (RepositoryException expected) {
                            // e.g. creating a node that exists: the state depends on the timing
                        }
                    }
                }));
            }
            for (int i = 0; i < READERS; i++) {
                futures.add(pool.submit(() -> {
                    for (Action read = pendingReads.poll(); read != null; read = pendingReads.poll()) {
                        try {
                            for (Peer peer : read(store, read)) {
                                assertComplete(peer, new java.util.IdentityHashMap<>());
                            }
                            readCount.incrementAndGet();
                        } catch (NotFoundRepositoryException expected) {
                            readCount.incrementAndGet();
                        } catch (RuntimeException | AssertionError e) {
                            failures.add(read + "\n    " + e);
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.MINUTES);
            }
        } finally {
            pool.shutdownNow();
        }
        if (!failures.isEmpty()) {
            fail(failures.size() + " reads failed during writes (seed " + seed + "), e.g.:\n  "
                    + String.join("\n  ", failures.subList(0, Math.min(5, failures.size()))));
        }
        System.out.println("Concurrency test, seed " + seed + ": " + readCount + " reads during " + writes.size()
                + " writes, none failed");
    }

    /** The entities a read returns, read without comparing them to a model. */
    private static List<Peer> read(PeerActions.PeerStore store, Action read) {
        return switch (read) {
            case PeerActions.Check check -> {
                Peer peer = store.findById(check.id());
                yield peer == null ? List.of() : List.of(peer);
            }
            case PeerActions.CheckAll all -> store.findAll();
            case PeerActions.Query query -> store.queryPaged(query.base().cypher, query.filter().build(),
                    de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable.of(query.page(), query.size()),
                    de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable.by()).content();
            default -> throw new IllegalArgumentException(read.toString());
        };
    }

    /** Every entity reachable from the peer has its id, and its relationship lists hold no nulls. */
    private static void assertComplete(Peer peer, java.util.Map<Peer, Boolean> seen) {
        if (seen.put(peer, Boolean.TRUE) != null) {
            return;
        }
        if (peer.getId() == null) {
            throw new AssertionError("an entity without id");
        }
        for (List<Peer> list : java.util.Arrays.asList(peer.getFriends(), peer.getNeighbours(), peer.getReports(),
                peer.getPeers())) {
            if (list != null) {
                for (Peer related : list) {
                    if (related == null) {
                        throw new AssertionError(peer.getId() + " has a null in a relationship list");
                    }
                    assertComplete(related, seen);
                }
            }
        }
        if (peer.getMentor() != null) {
            assertComplete(peer.getMentor(), seen);
        }
    }

    /** What one concurrent action did. */
    record Outcome(Action action, RuntimeException failure) {
        @Override
        public String toString() {
            return action + (failure == null ? " -> ok" : " -> " + failure);
        }
    }

    private void check(PeerActions.PeerStore store) throws Exception {
        long seed = Long.getLong("concurrency.seed", new Random().nextLong());
        SourceOfRandomness.create(Long.toString(seed));
        clean();
        PeerModel model = new PeerModel();
        ExecutorService pool = Executors.newFixedThreadPool(WIDTH);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                List<Action> actions = new ArrayList<>();
                // half of the rounds: every action on one of two roots, so that they collide
                boolean crowded = Arbitraries.of(true, false).sample();
                while (actions.size() < WIDTH) {
                    Action action = Arbitraries.integers().between(0, 4).withoutEdgeCases().sample() == 0
                            ? transaction(model)
                            : PeerActions.action(model).sample();
                    if (concurrent(action) && (!crowded || crowds(action))) {
                        actions.add(action);
                    }
                }
                List<Outcome> outcomes = runConcurrently(model, actions, store, pool);
                List<String> actual = PeerStores.snapshot(driver);
                PeerModel serial = findSerialOrder(model, outcomes, actual);
                if (serial == null) {
                    lastOutcomes = null;
                    List<Action> minimal = minimize(model, actions, store, pool);
                    String reproduced = lastOutcomes == null ? "\n(not reproduced when run again)"
                            : "\nbefore: " + model.snapshot() + "\nminimized to " + minimal.size() + " concurrent actions:\n"
                                    + lastOutcomes.stream().map(o -> "  " + o).collect(Collectors.joining("\n"))
                                    + "\n" + closest(model, lastOutcomes, lastActual);
                    fail("Round " + (round + 1) + " is not serializable (replay with -Dconcurrency.seed=" + seed
                            + "):\n" + outcomes.stream().map(o -> "  " + o).collect(Collectors.joining("\n"))
                            + "\n" + closest(model, outcomes, actual) + reproduced);
                }
                model = serial;
                outcomes.stream().filter(o -> o.failure() instanceof TransientRepositoryException)
                        .forEach(o -> transientFailures++);
                transactions += (int) actions.stream().filter(a -> a instanceof PeerActions.Atomic).count();
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.println("Concurrency test, seed " + seed + ": " + ROUNDS + " rounds of " + WIDTH
                + " concurrent writes (" + transactions + " explicit transactions), all serializable; "
                + transientFailures + " failed transiently (deadlock in an explicit transaction)");
    }

    /**
     * Writes that are one transaction: saves, deletes and explicit transactions of them (a load-modify-save
     * is two transactions; reads are checked by the read tests).
     */
    private static boolean concurrent(Action action) {
        return action instanceof PeerActions.Save || action instanceof PeerActions.Delete
                || action instanceof PeerActions.Atomic atomic && atomic.actions().stream()
                        .allMatch(a -> a instanceof PeerActions.Save || a instanceof PeerActions.Delete);
    }

    private static boolean crowds(Action action) {
        List<String> roots = switch (action) {
            case PeerActions.Save save -> save.roots();
            case PeerActions.Delete delete -> delete.ids();
            case PeerActions.Atomic atomic -> atomic.actions().stream()
                    .flatMap(a -> a instanceof PeerActions.Save save ? save.roots().stream()
                            : ((PeerActions.Delete) a).ids().stream())
                    .toList();
            default -> List.of();
        };
        return roots.stream().allMatch(id -> id.equals("p0") || id.equals("p1"));
    }

    /** An explicit transaction of two or three writes, generated on the state they will see, maybe rolled back. */
    private static Action transaction(PeerModel model) {
        PeerModel copy = model.copy();
        List<Action> writes = new ArrayList<>();
        int count = Arbitraries.integers().between(2, 3).withoutEdgeCases().sample();
        while (writes.size() < count) {
            Action write = PeerActions.action(copy).sample();
            if (write instanceof PeerActions.Save || write instanceof PeerActions.Delete) {
                try {
                    write.apply(copy);
                } catch (ExpectedFailure e) {
                    // fails the transaction, as in the model
                }
                writes.add(write);
            }
        }
        return new PeerActions.Atomic(writes, Arbitraries.integers().between(0, 3).withoutEdgeCases().sample() == 0);
    }

    private static List<Outcome> runConcurrently(PeerModel before, List<Action> actions,
            PeerActions.PeerStore store, ExecutorService pool) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Outcome>> futures = new ArrayList<>();
        for (Action action : actions) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    action.run(store, before); // writes do not read it
                    return new Outcome(action, null);
                } catch (RuntimeException e) {
                    return new Outcome(action, e);
                }
            }));
        }
        start.countDown();
        List<Outcome> outcomes = new ArrayList<>();
        for (Future<Outcome> future : futures) {
            outcomes.add(future.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
        }
        return outcomes;
    }

    private int transientFailures;
    private int transactions;
    private List<Outcome> lastOutcomes;
    private List<String> lastActual;

    /**
     * The fewest of the actions that still give a result no serial order explains, when run concurrently on
     * the state before, again and again. Leaves the last such run in {@link #lastOutcomes} and
     * {@link #lastActual}.
     */
    private List<Action> minimize(PeerModel before, List<Action> actions, PeerActions.PeerStore store,
            ExecutorService pool) throws Exception {
        List<Action> current = new ArrayList<>(actions);
        if (!failsAgain(before, current, store, pool)) {
            return current;
        }
        boolean smaller = true;
        while (smaller && current.size() > 1) {
            smaller = false;
            for (int i = 0; i < current.size(); i++) {
                List<Action> fewer = new ArrayList<>(current);
                fewer.remove(i);
                if (failsAgain(before, fewer, store, pool)) {
                    current = fewer;
                    smaller = true;
                    break;
                }
            }
        }
        failsAgain(before, current, store, pool); // its outcomes for the report
        return current;
    }

    private boolean failsAgain(PeerModel before, List<Action> actions, PeerActions.PeerStore store,
            ExecutorService pool) throws Exception {
        for (int attempt = 0; attempt < REPEATS; attempt++) {
            PeerStores.restore(driver, before);
            List<Outcome> outcomes = runConcurrently(before, actions, store, pool);
            List<String> actual = PeerStores.snapshot(driver);
            if (findSerialOrder(before, outcomes, actual) == null) {
                lastOutcomes = outcomes;
                lastActual = actual;
                return true;
            }
        }
        return false;
    }

    /**
     * The model after running the actions in the given order, or null if that does not explain which of them
     * failed how. An action that failed with a {@link TransientRepositoryException} (a deadlock in an explicit
     * transaction, retries exhausted) must have had no effect.
     */
    private static PeerModel replay(PeerModel before, List<Outcome> outcomes, List<Integer> order) {
        PeerModel model = before.copy();
        for (int index : order) {
            Outcome outcome = outcomes.get(index);
            if (outcome.failure() instanceof TransientRepositoryException) {
                continue;
            }
            try {
                outcome.action().apply(model);
                if (outcome.failure() != null) {
                    return null;
                }
            } catch (ExpectedFailure expected) {
                if (!expected.type.isInstance(outcome.failure())) {
                    return null;
                }
            }
        }
        return model;
    }

    /** The model after the first serial order that explains every outcome and the database, or null. */
    private static PeerModel findSerialOrder(PeerModel before, List<Outcome> outcomes, List<String> actual) {
        for (List<Integer> order : permutations(outcomes.size())) {
            PeerModel model = replay(before, outcomes, order);
            if (model != null && model.snapshot().equals(actual)) {
                return model;
            }
        }
        return null;
    }

    /** The serial order that explains the outcomes and is closest to the database, with the difference. */
    private static String closest(PeerModel before, List<Outcome> outcomes, List<String> actual) {
        String best = "no serial order explains which actions failed how";
        int bestDistance = Integer.MAX_VALUE;
        for (List<Integer> order : permutations(outcomes.size())) {
            PeerModel model = replay(before, outcomes, order);
            if (model == null) {
                continue;
            }
            List<String> expected = model.snapshot();
            List<String> extra = actual.stream().filter(l -> !expected.contains(l)).toList();
            List<String> missing = expected.stream().filter(l -> !actual.contains(l)).toList();
            if (extra.size() + missing.size() < bestDistance) {
                bestDistance = extra.size() + missing.size();
                best = "closest serial order " + order.stream().map(i -> i + 1).toList()
                        + ", the database has in addition:\n"
                        + extra.stream().map(l -> "  + " + l).collect(Collectors.joining("\n"))
                        + "\nand lacks:\n" + missing.stream().map(l -> "  - " + l).collect(Collectors.joining("\n"));
            }
        }
        return best;
    }

    private static List<List<Integer>> permutations(int n) {
        List<List<Integer>> result = new ArrayList<>();
        permute(new ArrayList<>(), n, result);
        return result;
    }

    private static void permute(List<Integer> prefix, int n, List<List<Integer>> result) {
        if (prefix.size() == n) {
            result.add(List.copyOf(prefix));
            return;
        }
        for (int i = 0; i < n; i++) {
            if (!prefix.contains(i)) {
                prefix.add(i);
                permute(prefix, n, result);
                prefix.removeLast();
            }
        }
    }

}
