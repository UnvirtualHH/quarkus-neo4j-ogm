package de.prgrm.quarkus.neo4j.ogm.runtime.repository.util;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Represents a composable Cypher WHERE filter.
 *
 * Supports AND, OR, nested filters, and operators like:
 * =, <>, <, <=, >, >=, CONTAINS, STARTS WITH, ENDS WITH, IN, BETWEEN, IS NULL, IS NOT NULL
 *
 * String operators (EQ, NE, CONTAINS, STARTS_WITH, ENDS_WITH) are case-insensitive when the value is a
 * {@code String}; other values (numbers, booleans, temporals, ...) are compared as they are.
 * {@code EQ} / {@code NE} with a {@code null} value test for {@code IS NULL} / {@code IS NOT NULL}.
 */
public class Filter {

    private final List<Condition> conditions = new ArrayList<>();
    private final List<Filter> orGroups = new ArrayList<>();
    private final String logicalOperator;

    private Filter(String logicalOperator) {
        this.logicalOperator = logicalOperator;
    }

    public static Filter and() {
        return new Filter("AND");
    }

    public static Filter or() {
        return new Filter("OR");
    }

    public static Filter by(String property, Operator op, Object... values) {
        Filter f = new Filter("AND");
        f.conditions.add(new Condition(property, op, values));
        return f;
    }

    public Filter add(String property, Operator op, Object... values) {
        this.conditions.add(new Condition(property, op, values));
        return this;
    }

    public Filter or(Filter other) {
        this.orGroups.add(other);
        return this;
    }

    /**
     * Converts this filter to a Cypher WHERE clause and parameter map.
     */
    public CypherFragment toCypher(String alias) {
        AtomicInteger paramCounter = new AtomicInteger(0);
        Map<String, Object> params = new LinkedHashMap<>();
        String cypher = buildClause(alias, paramCounter, params);
        if (!cypher.isBlank()) {
            cypher = "WHERE " + cypher;
        }
        return new CypherFragment(cypher, params);
    }

    private String buildClause(String alias, AtomicInteger paramCounter, Map<String, Object> params) {
        List<String> parts = new ArrayList<>();
        for (Condition c : conditions) {
            parts.add(c.toCypher(alias, paramCounter, params));
        }
        for (Filter group : orGroups) {
            parts.add("(" + group.buildClause(alias, paramCounter, params) + ")");
        }
        return String.join(" " + logicalOperator + " ", parts);
    }

    /**
     * A single condition like toLower(n.name) CONTAINS toLower($param_1)
     */
    public record Condition(String property, Operator op, Object... values) {

        String toCypher(String alias, AtomicInteger counter, Map<String, Object> params) {
            // Property names cannot be parameterized in Cypher and may originate from request input,
            // so validate them against a strict allow-list to prevent Cypher injection.
            String safeProperty = CypherIdentifier.requireValidProperty(property);
            String nodeProp = alias + "." + safeProperty;

            Object value = (values != null && values.length > 0) ? values[0] : null;

            // "= null" is never true in Cypher; compare with null the way callers mean it.
            if (value == null && op == Operator.EQ) {
                return nodeProp + " IS NULL";
            }
            if (value == null && op == Operator.NE) {
                return nodeProp + " IS NOT NULL";
            }

            // String comparisons are case-insensitive. Only for String values: toLower() on a number,
            // boolean or temporal value is a type error in Cypher.
            boolean stringOperator = op == Operator.CONTAINS ||
                    op == Operator.STARTS_WITH ||
                    op == Operator.ENDS_WITH ||
                    op == Operator.EQ ||
                    op == Operator.NE;

            if (stringOperator && value instanceof CharSequence) {
                String paramName = generateParamName(counter);
                params.put(paramName, value.toString());
                return "toLower(" + nodeProp + ") "
                        + op.symbol + " toLower($" + paramName + ")";
            }

            // Default operators
            return switch (op) {
                case IS_NULL -> nodeProp + " IS NULL";
                case IS_NOT_NULL -> nodeProp + " IS NOT NULL";
                case BETWEEN -> {
                    String param1 = generateParamName(counter);
                    String param2 = generateParamName(counter);
                    params.put(param1, values[0]);
                    params.put(param2, values[1]);
                    yield nodeProp + " >= $" + param1 + " AND " + nodeProp + " <= $" + param2;
                }
                case IN -> {
                    String paramName = generateParamName(counter);
                    params.put(paramName, values[0]);
                    yield nodeProp + " IN $" + paramName;
                }
                default -> {
                    String paramName = generateParamName(counter);
                    params.put(paramName, values[0]);
                    yield nodeProp + " " + op.symbol + " $" + paramName;
                }
            };
        }

        private String generateParamName(AtomicInteger counter) {
            return property + "_" + counter.getAndIncrement();
        }
    }

    /**
     * Supported operators for Cypher WHERE clauses.
     */
    public enum Operator {
        EQ("="),
        NE("<>"),
        LT("<"),
        LTE("<="),
        GT(">"),
        GTE(">="),
        CONTAINS("CONTAINS"),
        STARTS_WITH("STARTS WITH"),
        ENDS_WITH("ENDS WITH"),
        IN("IN"),
        BETWEEN("BETWEEN"),
        IS_NULL("IS NULL"),
        IS_NOT_NULL("IS NOT NULL");

        final String symbol;

        Operator(String symbol) {
            this.symbol = symbol;
        }
    }

    /**
     * Returned from toCypher() – both WHERE clause and param map.
     */
    public record CypherFragment(String clause, Map<String, Object> params) {
    }
}
