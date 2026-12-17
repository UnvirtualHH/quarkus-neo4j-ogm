package de.prgrm.quarkus.neo4j.ogm.it.model.gods;

import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Alcmene.
 */
@NodeEntity(label = "Human")
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class Human extends Being {

    @Relationship(type = "mother", direction = Direction.INCOMING)
    private List<Demigod> children;

    public Human() {
    }

    public Human(String name, Integer age) {
        setName(name);
        setAge(age);
    }

    public List<Demigod> getChildren() {
        return children;
    }

    public void setChildren(List<Demigod> children) {
        this.children = children;
    }
}
