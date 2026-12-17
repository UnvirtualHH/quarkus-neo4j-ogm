package de.prgrm.quarkus.neo4j.ogm.it.model.gods;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeId;

/**
 * Base of every entity of the "Graph of the Gods": the name is the (assigned) id.
 */
public abstract class Named {

    @NodeId
    private String name;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "(" + name + ")";
    }
}
