package de.prgrm.quarkus.neo4j.ogm.it.model.gods;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.ReturnType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * A place: sky, sea, tartarus.
 */
@Queries({
        @Query(name = "homesOfPetsOf", returnType = ReturnType.LIST, cypher = "MATCH (:God {name: $name})-[:pet]->(:Monster)-[:lives]->(n:Location) RETURN DISTINCT n", paramTypes = @Query.Param(name = "name", type = String.class))
})
@NodeEntity(label = "Location")
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class Location extends Named {

    @Relationship(type = "lives", direction = Direction.INCOMING)
    private List<God> residents;

    @Relationship(type = "lives", direction = Direction.INCOMING)
    private List<Monster> monsters;

    public Location() {
    }

    public Location(String name) {
        setName(name);
    }

    public List<God> getResidents() {
        return residents;
    }

    public void setResidents(List<God> residents) {
        this.residents = residents;
    }

    public List<Monster> getMonsters() {
        return monsters;
    }

    public void setMonsters(List<Monster> monsters) {
        this.monsters = monsters;
    }
}
