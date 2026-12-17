package de.prgrm.quarkus.neo4j.ogm.it.model.bench;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Benchmark model: a customer.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class BenchCustomer {

    @NodeId
    private String id;

    private String name;

    private String email;

    private Integer tier;

    public BenchCustomer() {
    }

    public BenchCustomer(String id) {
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

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public Integer getTier() {
        return tier;
    }

    public void setTier(Integer tier) {
        this.tier = tier;
    }
}
