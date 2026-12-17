package de.prgrm.quarkus.neo4j.ogm.it.model.bench;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Benchmark model: a product in a category.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class BenchProduct {

    @NodeId
    private String id;

    private String name;

    private Double price;

    @Relationship(type = "IN_CATEGORY", direction = Direction.OUTGOING)
    private BenchCategory category;

    public BenchProduct() {
    }

    public BenchProduct(String id) {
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

    public Double getPrice() {
        return price;
    }

    public void setPrice(Double price) {
        this.price = price;
    }

    public BenchCategory getCategory() {
        return category;
    }

    public void setCategory(BenchCategory category) {
        this.category = category;
    }
}
