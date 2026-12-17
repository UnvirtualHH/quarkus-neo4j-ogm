package de.prgrm.quarkus.neo4j.ogm.it.model.tree;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Relationship-tree model: a leaf.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class TreeE {

    @NodeId
    private String id;

    private String name;

    public TreeE() {
    }

    public TreeE(String id) {
        this.id = id;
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
}
