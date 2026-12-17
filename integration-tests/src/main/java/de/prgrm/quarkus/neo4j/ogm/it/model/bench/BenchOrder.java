package de.prgrm.quarkus.neo4j.ogm.it.model.bench;

import java.time.Instant;
import java.util.List;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

/**
 * Benchmark model: an order placed by a customer, with products and their categories (depth 2).
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
public class BenchOrder {

    @NodeId
    private String id;

    private String status;

    private Double total;

    private Instant placedAt;

    @Relationship(type = "PLACED_BY", direction = Direction.OUTGOING)
    private BenchCustomer customer;

    @Relationship(type = "CONTAINS", direction = Direction.OUTGOING)
    private List<BenchProduct> items;

    public BenchOrder() {
    }

    public BenchOrder(String id) {
        this.id = id;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Double getTotal() {
        return total;
    }

    public void setTotal(Double total) {
        this.total = total;
    }

    public Instant getPlacedAt() {
        return placedAt;
    }

    public void setPlacedAt(Instant placedAt) {
        this.placedAt = placedAt;
    }

    public BenchCustomer getCustomer() {
        return customer;
    }

    public void setCustomer(BenchCustomer customer) {
        this.customer = customer;
    }

    public List<BenchProduct> getItems() {
        return items;
    }

    public void setItems(List<BenchProduct> items) {
        this.items = items;
    }
}
