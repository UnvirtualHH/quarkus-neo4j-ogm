package de.prgrm.quarkus.neo4j.ogm.it.model.tree;

import java.util.List;
import java.util.Set;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Relationship-tree model, the root: every relationship kind the tree supports. The types form no cycle
 * (A to B, C; B to C, D; C to D; D to E), so their relationships load in one query; the same node can be reached
 * on paths of different length.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class TreeA {

    @NodeId
    private String id;

    private String name;

    @Relationship(type = "HAS", direction = Direction.OUTGOING)
    private List<TreeB> bs;

    @Relationship(type = "LINKED", direction = Direction.BOTH)
    private Set<TreeC> cs;

    @Relationship(type = "POINTS", direction = Direction.INCOMING)
    private TreeC pointedBy;

    @Relationship(type = "SHALLOW", direction = Direction.OUTGOING, maxDepth = 1)
    private List<TreeB> shallowBs;

    public TreeA() {
    }

    public TreeA(String id) {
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

    public List<TreeB> getBs() {
        return bs;
    }

    public void setBs(List<TreeB> bs) {
        this.bs = bs;
    }

    public Set<TreeC> getCs() {
        return cs;
    }

    public void setCs(Set<TreeC> cs) {
        this.cs = cs;
    }

    public TreeC getPointedBy() {
        return pointedBy;
    }

    public void setPointedBy(TreeC pointedBy) {
        this.pointedBy = pointedBy;
    }

    public List<TreeB> getShallowBs() {
        return shallowBs;
    }

    public void setShallowBs(List<TreeB> shallowBs) {
        this.shallowBs = shallowBs;
    }
}
