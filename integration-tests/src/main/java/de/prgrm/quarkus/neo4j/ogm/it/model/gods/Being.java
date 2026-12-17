package de.prgrm.quarkus.neo4j.ogm.it.model.gods;

/**
 * A character with an age (titans, gods, demigods, humans). Two levels of inherited fields.
 */
public abstract class Being extends Named {

    private Integer age;

    public Integer getAge() {
        return age;
    }

    public void setAge(Integer age) {
        this.age = age;
    }
}
