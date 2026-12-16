package de.prgrm.quarkus.neo4j.ogm.runtime.repository.util;

import java.util.HashMap;
import java.util.Map;

/**
 * Builds the parameter map of generated {@code @Query} methods.
 *
 * <p>
 * Unlike {@code Map.of} it accepts {@code null} values (sent to Neo4j as {@code null}) and any number of
 * parameters.
 */
public final class QueryParameters {

    private QueryParameters() {
    }

    /**
     * @param namesAndValues alternating parameter names ({@code String}) and values
     * @return a mutable map of the parameters
     */
    public static Map<String, Object> of(Object... namesAndValues) {
        if (namesAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("Expected alternating names and values, got " + namesAndValues.length
                    + " arguments");
        }
        Map<String, Object> params = new HashMap<>(Math.max(4, namesAndValues.length));
        for (int i = 0; i < namesAndValues.length; i += 2) {
            params.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return params;
    }
}
