package de.prgrm.quarkus.neo4j.ogm.it.model.gods;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.ReturnType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Jupiter, neptune, pluto: brothers in both directions, a father, a home, pets and children.
 */
@Queries({
        @Query(name = "brothersOf", returnType = ReturnType.LIST, cypher = "MATCH (:God {name: $name})-[:brother]-(n:God) RETURN DISTINCT n ORDER BY n.name", paramTypes = @Query.Param(name = "name", type = String.class)),
        @Query(name = "moveOut", returnType = ReturnType.VOID, transactional = true, cypher = "MATCH (:God {name: $name})-[r:lives]->() DELETE r", paramTypes = @Query.Param(name = "name", type = String.class))
})
@NodeEntity(label = "God")
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class God extends Being {

    @Relationship(type = "father", direction = Direction.OUTGOING)
    private Titan father;

    @Relationship(type = "brother", direction = Direction.BOTH)
    private List<God> brothers;

    @Relationship(type = "lives", direction = Direction.OUTGOING)
    private Location home;

    @Relationship(type = "pet", direction = Direction.OUTGOING)
    private List<Monster> pets;

    @Relationship(type = "father", direction = Direction.INCOMING)
    private List<Demigod> children;

    public God() {
    }

    public God(String name, Integer age) {
        setName(name);
        setAge(age);
    }

    public Titan getFather() {
        return father;
    }

    public void setFather(Titan father) {
        this.father = father;
    }

    public List<God> getBrothers() {
        return brothers;
    }

    public void setBrothers(List<God> brothers) {
        this.brothers = brothers;
    }

    public Location getHome() {
        return home;
    }

    public void setHome(Location home) {
        this.home = home;
    }

    public List<Monster> getPets() {
        return pets;
    }

    public void setPets(List<Monster> pets) {
        this.pets = pets;
    }

    public List<Demigod> getChildren() {
        return children;
    }

    public void setChildren(List<Demigod> children) {
        this.children = children;
    }
}
