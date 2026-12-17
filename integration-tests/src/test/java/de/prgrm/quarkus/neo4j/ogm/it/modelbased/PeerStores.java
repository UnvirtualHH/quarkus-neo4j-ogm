package de.prgrm.quarkus.neo4j.ogm.it.modelbased;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Peer;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerActions.PeerStore;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Paged;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager.ReactiveTxContext;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.TransactionManager;
import io.smallrye.mutiny.Uni;

/**
 * The blocking and the reactive API behind {@link PeerStore}, and a snapshot of the Peer graph.
 */
final class PeerStores {

    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private PeerStores() {
    }

    /** All Peer nodes and edges, sorted; NEAR (undirected) with its end points ordered. */
    static List<String> snapshot(Driver driver) {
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

    /** Replaces the Peer graph in the database with the model's. */
    static void restore(Driver driver, PeerModel model) {
        List<Map<String, Object>> nodes = new ArrayList<>();
        model.nameById().forEach((id, name) -> {
            Map<String, Object> node = new java.util.HashMap<>();
            node.put("id", id);
            node.put("name", name);
            nodes.add(node);
        });
        Map<String, List<List<String>>> edgesByType = new java.util.TreeMap<>();
        for (String edge : model.edges()) {
            String[] parts = edge.split(" ");
            edgesByType.computeIfAbsent(parts[0], t -> new ArrayList<>()).add(List.of(parts[1], parts[2]));
        }
        try (Session s = driver.session()) {
            s.executeWriteWithoutResult(tx -> {
                tx.run("MATCH (n:Peer) DETACH DELETE n").consume();
                tx.run("UNWIND $nodes AS node CREATE (n:Peer {id: node.id}) SET n.name = node.name",
                        Map.of("nodes", nodes)).consume();
                // the types are fixed names of the model, not input
                edgesByType.forEach((type, pairs) -> tx.run("UNWIND $pairs AS pair MATCH (a:Peer {id: pair[0]}), "
                        + "(b:Peer {id: pair[1]}) CREATE (a)-[:" + type + "]->(b)", Map.of("pairs", pairs)).consume());
            });
        }
    }

    static PeerStore blocking(PeerBaseRepository peers, TransactionManager txManager) {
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

    /** The reactive API; with a context, every operation joins that transaction. */
    static PeerStore reactive(PeerBaseReactiveRepository reactivePeers, ReactiveTransactionManager reactiveTxManager,
            ReactiveTxContext ctx) {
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
                    work.accept(reactive(reactivePeers, reactiveTxManager, tx));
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
