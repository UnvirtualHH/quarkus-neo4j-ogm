package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.util.Set;
import java.util.UUID;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Relationship;

/**
 * Entity whose id and audit fields are inherited from {@link AuditedEntity}, with a {@code Set}
 * relationship.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class Article extends AuditedEntity<UUID> {

    private String title;

    @Relationship(type = "TAGGED_WITH", direction = Direction.OUTGOING)
    private Set<Topic> topics;

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public Set<Topic> getTopics() {
        return topics;
    }

    public void setTopics(Set<Topic> topics) {
        this.topics = topics;
    }
}
