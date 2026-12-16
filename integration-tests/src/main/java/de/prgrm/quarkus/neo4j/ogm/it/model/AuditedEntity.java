package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.time.Instant;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GeneratedValue;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeId;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Property;

/**
 * Base class without {@code @NodeEntity}: its fields, the id included, are mapped for every subclass.
 *
 * @param <ID> the id type
 */
public abstract class AuditedEntity<ID> {

    @NodeId
    @GeneratedValue
    private ID id;

    private Instant createdAt;

    @Property(name = "created_by")
    private String createdBy;

    public ID getId() {
        return id;
    }

    public void setId(ID id) {
        this.id = id;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
    }
}
