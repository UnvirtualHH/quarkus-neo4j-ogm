package de.prgrm.quarkus.neo4j.ogm.it.model.tree;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Relationship-tree model: below A and B, above D.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class TreeC {

    @NodeId
    private String id;

    private String name;

    @Relationship(type = "HAS", direction = Direction.OUTGOING)
    private List<TreeD> ds;

    public TreeC() {
    }

    public TreeC(String id) {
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

    public List<TreeD> getDs() {
        return ds;
    }

    public void setDs(List<TreeD> ds) {
        this.ds = ds;
    }
}
