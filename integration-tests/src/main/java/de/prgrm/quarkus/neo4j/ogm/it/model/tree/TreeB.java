package de.prgrm.quarkus.neo4j.ogm.it.model.tree;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Relationship-tree model: below A, above C and D.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class TreeB {

    @NodeId
    private String id;

    private String name;

    @Relationship(type = "HAS", direction = Direction.OUTGOING)
    private List<TreeC> cs;

    @Relationship(type = "DEEP", direction = Direction.OUTGOING)
    private TreeD d;

    public TreeB() {
    }

    public TreeB(String id) {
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

    public List<TreeC> getCs() {
        return cs;
    }

    public void setCs(List<TreeC> cs) {
        this.cs = cs;
    }

    public TreeD getD() {
        return d;
    }

    public void setD(TreeD d) {
        this.d = d;
    }
}
