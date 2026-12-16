package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.EnumType;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.ReturnType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository.RepositoryType;

/**
 * Entity whose {@code @NodeId} is a {@code Long} stored under a property name other than {@code id}.
 */
@Queries({
        @Query(name = "findByOptionalName", cypher = "MATCH (n:Gadget) WHERE $name IS NULL OR n.name = $name RETURN n", returnType = ReturnType.LIST),
        @Query(name = "findByElevenSerials", cypher = "MATCH (n:Gadget) WHERE n.serial IN "
                + "[$s1, $s2, $s3, $s4, $s5, $s6, $s7, $s8, $s9, $s10, $s11] RETURN n", returnType = ReturnType.LIST),
        @Query(name = "renameAll", cypher = "MATCH (n:Gadget) SET n.name = $name", returnType = ReturnType.VOID, transactional = true),
        @Query(name = "findByKind", cypher = "MATCH (n:Gadget) WHERE n.kind = $kind RETURN n", returnType = ReturnType.LIST),
        @Query(name = "findByCategory", cypher = "MATCH (n:Gadget) WHERE n.category = $category RETURN n", returnType = ReturnType.LIST),
        @Query(name = "findByGrade", cypher = "MATCH (n:Gadget) WHERE n.grade = $grade RETURN n", returnType = ReturnType.LIST),
        @Query(name = "findByKindParam", cypher = "MATCH (n:Gadget) WHERE n.kind = $k RETURN n", returnType = ReturnType.LIST, paramTypes = @Query.Param(name = "k", type = GadgetKind.class))
})
@NodeEntity(label = "Gadget")
@GenerateRepository(RepositoryType.BOTH)
public class Gadget {

    @NodeId
    private Long serial;

    private String name;

    /** Stored by name. */
    @Enumerated
    private GadgetKind kind;

    /** Stored by ordinal. */
    @Enumerated(EnumType.ORDINAL)
    private GadgetKind grade;

    /** No @Enumerated: stored by name. */
    private GadgetKind category;

    @Relationship(type = "HAS_PART", direction = Direction.OUTGOING)
    private List<Gadget> parts;

    public Long getSerial() {
        return serial;
    }

    public void setSerial(Long serial) {
        this.serial = serial;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<Gadget> getParts() {
        return parts;
    }

    public void setParts(List<Gadget> parts) {
        this.parts = parts;
    }

    public GadgetKind getKind() {
        return kind;
    }

    public void setKind(GadgetKind kind) {
        this.kind = kind;
    }

    public GadgetKind getGrade() {
        return grade;
    }

    public void setGrade(GadgetKind grade) {
        this.grade = grade;
    }

    public GadgetKind getCategory() {
        return category;
    }

    public void setCategory(GadgetKind category) {
        this.category = category;
    }
}
