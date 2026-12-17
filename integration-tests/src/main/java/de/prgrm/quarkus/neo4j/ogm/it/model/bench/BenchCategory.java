package de.prgrm.quarkus.neo4j.ogm.it.model.bench;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Benchmark model: a product category.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class BenchCategory {

    @NodeId
    private String id;

    private String name;

    public BenchCategory() {
    }

    public BenchCategory(String id) {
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
}
