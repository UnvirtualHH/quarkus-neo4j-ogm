package de.prgrm.quarkus.neo4j.ogm.it.model.tree;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Relationship-tree model: above E, whose relationship is only loaded up to depth 3 (the default).
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class TreeD {

    @NodeId
    private String id;

    private String name;

    @Relationship(type = "HAS", direction = Direction.OUTGOING)
    private List<TreeE> es;

    public TreeD() {
    }

    public TreeD(String id) {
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

    public List<TreeE> getEs() {
        return es;
    }

    public void setEs(List<TreeE> es) {
        this.es = es;
    }
}
