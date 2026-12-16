package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Convert;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository.RepositoryType;

/**
 * Entity used to test retries of managed transactions: its {@code marker} goes through
 * {@link FailOnceConverter}, which can fail once in the middle of a transaction.
 */
@NodeEntity(label = "RetryProbe")
@GenerateRepository(RepositoryType.BLOCKING)
public class RetryProbe {

    @NodeId
    private String id;

    @Convert(FailOnceConverter.class)
    private String marker;

    @Relationship(type = "LINKS", direction = Direction.OUTGOING, mode = RelationshipMode.FETCH_AND_PERSIST)
    private List<RetryProbe> links;

    public RetryProbe() {
    }

    public RetryProbe(String id, String marker, List<RetryProbe> links) {
        this.id = id;
        this.marker = marker;
        this.links = links;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getMarker() {
        return marker;
    }

    public void setMarker(String marker) {
        this.marker = marker;
    }

    public List<RetryProbe> getLinks() {
        return links;
    }

    public void setLinks(List<RetryProbe> links) {
        this.links = links;
    }
}
