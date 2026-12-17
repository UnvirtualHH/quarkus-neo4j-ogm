package de.prgrm.quarkus.neo4j.ogm.runtime.repository;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;

/**
 * Builds the queries of the paged repository methods, shared by the blocking and the reactive repository.
 *
 * <p>
 * The base query must bind the entities to the variable {@code n} and must not return anything, for example
 * {@code MATCH (n:Person)-[:LIVES_IN]->(:City {name: $city})}. Each entity is counted and returned once, also
 * when the base query matches it several times.
 */
final class PagedCypher {

    private static final Pattern WHERE = Pattern.compile("(?i)\\bWHERE\\b");

    private final String base;
    private final String sortClause;
    private final Map<String, Object> countParameters;
    private final Map<String, Object> contentParameters;

    private PagedCypher(String base, String sortClause, Map<String, Object> countParameters,
            Map<String, Object> contentParameters) {
        this.base = base;
        this.sortClause = sortClause;
        this.countParameters = countParameters;
        this.contentParameters = contentParameters;
    }

    /**
     * @param baseCypher the base query, binding {@code n}
     * @param filter an optional filter on {@code n}
     * @param parameters the parameters of the base query; must not use the names {@code skip} and {@code limit}
     * @param pageable the page, required
     * @param sortable an optional sort order
     */
    static PagedCypher of(String baseCypher, Filter filter, Map<String, Object> parameters, Pageable pageable,
            Sortable sortable, java.util.Set<String> mappedProperties) {
        requireMapped(filter, sortable, mappedProperties);
        if (baseCypher == null || baseCypher.isBlank()) {
            throw new IllegalArgumentException("Base query must not be empty");
        }
        Map<String, Object> params = new HashMap<>(parameters != null ? parameters : Map.of());
        requirePageable(pageable);
        if (params.containsKey("skip") || params.containsKey("limit")) {
            throw new IllegalArgumentException("The parameter names 'skip' and 'limit' are reserved for paging");
        }
        String base = baseCypher;
        if (filter != null) {
            Filter.CypherFragment fragment = filter.toCypher("n");
            if (!fragment.clause().isEmpty()) {
                for (String name : fragment.params().keySet()) {
                    if (params.containsKey(name)) {
                        throw new IllegalArgumentException("Parameter '" + name + "' is used by the filter");
                    }
                }
                params.putAll(fragment.params());
                // a second WHERE would be a syntax error: filter after the base query instead
                base = WHERE.matcher(baseCypher).find()
                        ? baseCypher + " WITH n " + fragment.clause()
                        : baseCypher + " " + fragment.clause();
            }
        }
        Map<String, Object> content = new HashMap<>(params);
        content.put("skip", pageable.skip());
        content.put("limit", pageable.size());
        return new PagedCypher(base, sortable != null ? sortable.toCypher("n") : "", params, content);
    }

    /**
     * Rejects sorting and filtering on properties the entity does not map: they may come from request input,
     * and comparing on arbitrary stored properties would let a caller probe data the entity does not expose.
     *
     * @param mappedProperties the entity's mapped property names; {@code null} skips the check (hand-written
     *        mappers)
     */
    static void requireMapped(Filter filter, Sortable sortable, java.util.Set<String> mappedProperties) {
        if (mappedProperties == null) {
            return;
        }
        if (filter != null) {
            for (String property : filter.properties()) {
                if (!mappedProperties.contains(property)) {
                    throw new IllegalArgumentException("Filter on a property that is not mapped by the entity");
                }
            }
        }
        if (sortable != null && sortable.orders() != null) {
            for (var order : sortable.orders()) {
                if (order == null || !mappedProperties.contains(order.property())) {
                    throw new IllegalArgumentException("Sort on a property that is not mapped by the entity");
                }
            }
        }
    }

    static Pageable requirePageable(Pageable pageable) {
        if (pageable == null) {
            throw new IllegalArgumentException("Pageable must not be null");
        }
        return pageable;
    }

    /** Parameters of a query with {@code SKIP $skip LIMIT $limit}. */
    static Map<String, Object> pageParameters(Map<String, Object> parameters, Pageable pageable) {
        requirePageable(pageable);
        Map<String, Object> all = new HashMap<>(parameters != null ? parameters : Map.of());
        all.put("skip", pageable.skip());
        all.put("limit", pageable.size());
        return all;
    }

    String countQuery() {
        return base + " RETURN count(DISTINCT n) AS count";
    }

    String contentQuery() {
        return contentQuery("RETURN n AS node");
    }

    /** The page, sorted, returned by {@code returnClause} (which may load relationships: only for the page). */
    String contentQuery(String returnClause) {
        return base + " WITH DISTINCT n " + sortClause + " SKIP $skip LIMIT $limit " + returnClause;
    }

    Map<String, Object> countParameters() {
        return countParameters;
    }

    Map<String, Object> contentParameters() {
        return contentParameters;
    }
}
