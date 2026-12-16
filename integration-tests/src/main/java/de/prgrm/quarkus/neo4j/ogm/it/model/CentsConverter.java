package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.math.BigDecimal;

import de.prgrm.quarkus.neo4j.ogm.runtime.converter.AttributeConverter;

/**
 * Converter with a non-String graph type: an amount is stored as a Neo4j integer (cents).
 */
public class CentsConverter implements AttributeConverter<BigDecimal, Long> {

    @Override
    public Long toGraphProperty(BigDecimal value) {
        return value.movePointRight(2).longValueExact();
    }

    @Override
    public BigDecimal toEntityAttribute(Long value) {
        return BigDecimal.valueOf(value, 2);
    }
}
