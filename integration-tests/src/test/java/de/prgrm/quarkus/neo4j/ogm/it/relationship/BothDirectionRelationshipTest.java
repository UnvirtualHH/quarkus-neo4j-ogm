package de.prgrm.quarkus.neo4j.ogm.it.relationship;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Peer;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.PeerBaseRepository;
import io.quarkus.test.junit.QuarkusTest;

/**
 * A {@code BOTH} relationship is matched without direction; edges in both directions between the same
 * nodes must not load a peer twice.
 */
@QuarkusTest
public class BothDirectionRelationshipTest {

    @Inject
    PeerBaseRepository peers;

    @Inject
    PeerBaseReactiveRepository reactivePeers;

    @Inject
    Driver driver;

    @BeforeEach
    @AfterEach
    void clean() {
        run("MATCH (n:Peer) DETACH DELETE n");
    }

    @Test
    void edgesInBothDirectionsLoadEachPeerOnce() {
        run("CREATE (a:Peer {id: 'a'}), (b:Peer {id: 'b'}), (c:Peer {id: 'c'}), "
                + "(a)-[:PEERS_WITH]->(b), (b)-[:PEERS_WITH]->(a), (c)-[:PEERS_WITH]->(a)");

        assertEquals(List.of("b", "c"), ids(peers.findById("a")));
        assertEquals(List.of("a"), ids(peers.findById("b")));
        assertEquals(List.of("a"), ids(peers.findById("c")));
        assertEquals(List.of("b", "c"), ids(reactivePeers.findById("a").await().indefinitely()));
    }

    @Test
    void batchLoadKeepsPeersPerSource() {
        run("CREATE (a:Peer {id: 'a'}), (b:Peer {id: 'b'}), (a)-[:PEERS_WITH]->(b), (b)-[:PEERS_WITH]->(a)");
        for (Peer p : peers.findAll()) {
            assertEquals(1, p.getPeers().size(), p.getId() + ": " + ids(p));
        }
    }

    @Test
    void savedBothRelationshipLoadsOnce() {
        Peer a = new Peer("a");
        a.setPeers(List.of(new Peer("b")));
        peers.create(a);
        assertEquals(List.of("b"), ids(peers.findById("a")));
    }

    private static List<String> ids(Peer p) {
        return p.getPeers().stream().map(Peer::getId).sorted().toList();
    }

    private void run(String cypher) {
        try (Session s = driver.session()) {
            s.run(cypher).consume();
        }
    }
}
