package de.prgrm.quarkus.neo4j.ogm.it.model.gods;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.ReturnType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Hercules: son of a god and a human, battled monsters.
 */
@Queries({
        @Query(name = "battleCount", returnType = ReturnType.LONG, cypher = "MATCH (:Demigod {name: $name})-[:battled]->(m:Monster) RETURN count(m)", paramTypes = @Query.Param(name = "name", type = String.class)),
        @Query(name = "hasDivineFather", returnType = ReturnType.BOOLEAN, cypher = "MATCH (d:Demigod {name: $name}) RETURN exists((d)-[:father]->(:God))", paramTypes = @Query.Param(name = "name", type = String.class))
})
@NodeEntity(label = "Demigod")
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class Demigod extends Being {

    @Relationship(type = "father", direction = Direction.OUTGOING)
    private God father;

    @Relationship(type = "mother", direction = Direction.OUTGOING)
    private Human mother;

    @Relationship(type = "battled", direction = Direction.OUTGOING)
    private List<Monster> battled;

    public Demigod() {
    }

    public Demigod(String name, Integer age) {
        setName(name);
        setAge(age);
    }

    public God getFather() {
        return father;
    }

    public void setFather(God father) {
        this.father = father;
    }

    public Human getMother() {
        return mother;
    }

    public void setMother(Human mother) {
        this.mother = mother;
    }

    public List<Monster> getBattled() {
        return battled;
    }

    public void setBattled(List<Monster> battled) {
        this.battled = battled;
    }
}
