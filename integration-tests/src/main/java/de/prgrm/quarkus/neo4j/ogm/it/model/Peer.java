package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository.RepositoryType;

/**
 * Covers every relationship direction, self references and an assigned (not generated) id.
 */
@NodeEntity(label = "Peer")
@GenerateRepository(RepositoryType.BOTH)
public class Peer {

    @NodeId
    private String id;

    private String name;

    @Relationship(type = "KNOWS", direction = Direction.BOTH)
    private List<Peer> friends;

    @Relationship(type = "NEAR", direction = Direction.UNDIRECTED)
    private List<Peer> neighbours;

    @Relationship(type = "REPORTS_TO", direction = Direction.INCOMING)
    private List<Peer> reports;

    @Relationship(type = "MENTORED_BY", direction = Direction.OUTGOING)
    private Peer mentor;

    @Relationship(type = "PEERS_WITH", direction = Direction.BOTH, maxDepth = 1)
    private List<Peer> peers;

    public Peer() {
    }

    public Peer(String id) {
        this.id = id;
    }

    public Peer(String id, String name) {
        this.id = id;
        this.name = name;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<Peer> getFriends() {
        return friends;
    }

    public void setFriends(List<Peer> friends) {
        this.friends = friends;
    }

    public List<Peer> getNeighbours() {
        return neighbours;
    }

    public void setNeighbours(List<Peer> neighbours) {
        this.neighbours = neighbours;
    }

    public List<Peer> getReports() {
        return reports;
    }

    public void setReports(List<Peer> reports) {
        this.reports = reports;
    }

    public Peer getMentor() {
        return mentor;
    }

    public void setMentor(Peer mentor) {
        this.mentor = mentor;
    }

    public List<Peer> getPeers() {
        return peers;
    }

    public void setPeers(List<Peer> peers) {
        this.peers = peers;
    }
}
