package de.prgrm.quarkus.neo4j.ogm.it.model.gods;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.ReturnType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Nemean lion, hydra, cerberus.
 */
@Queries({
        @Query(name = "foughtByIn", returnType = ReturnType.LIST, cypher = "MATCH (:Demigod {name: $hero})-[:battled]->(n:Monster)-[:lives]->(:Location {name: $place}) RETURN n", paramTypes = {
                @Query.Param(name = "hero", type = String.class), @Query.Param(name = "place", type = String.class) })
})
@NodeEntity(label = "Monster")
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class Monster extends Named {

    @Relationship(type = "lives", direction = Direction.OUTGOING)
    private Location home;

    public Monster() {
    }

    public Monster(String name) {
        setName(name);
    }

    public Location getHome() {
        return home;
    }

    public void setHome(Location home) {
        this.home = home;
    }
}
