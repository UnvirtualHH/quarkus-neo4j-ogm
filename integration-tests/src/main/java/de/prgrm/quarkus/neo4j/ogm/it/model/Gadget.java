package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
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
        @Query(name = "renameAll", cypher = "MATCH (n:Gadget) SET n.name = $name", returnType = ReturnType.VOID, transactional = true)
})
@NodeEntity(label = "Gadget")
@GenerateRepository(RepositoryType.BOTH)
public class Gadget {

    @NodeId
    private Long serial;

    private String name;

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
}
