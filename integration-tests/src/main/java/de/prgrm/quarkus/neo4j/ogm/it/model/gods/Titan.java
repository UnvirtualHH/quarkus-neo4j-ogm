package de.prgrm.quarkus.neo4j.ogm.it.model.gods;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Saturn.
 */
@Queries({
        @Query(name = "grandfatherOf", cypher = "MATCH (:Demigod {name: $name})-[:father]->(:God)-[:father]->(n:Titan) RETURN n", paramTypes = @Query.Param(name = "name", type = String.class))
})
@NodeEntity(label = "Titan")
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class Titan extends Being {

    @Relationship(type = "father", direction = Direction.INCOMING)
    private List<God> children;

    public Titan() {
    }

    public Titan(String name, Integer age) {
        setName(name);
        setAge(age);
    }

    public List<God> getChildren() {
        return children;
    }

    public void setChildren(List<God> children) {
        this.children = children;
    }
}
