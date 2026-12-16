package de.prgrm.quarkus.neo4j.ogm.runtime.repository.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A composable Cypher {@code WHERE} filter. Property names are validated (they cannot be parameters), values
 * are always passed as parameters.
 *
 * <pre>{@code
 * // name = 'Alice' AND age >= 18
 * Filter.by("name", EQ, "Alice").add("age", GTE, 18);
 * // (name = 'Alice' AND age >= 18) OR (admin = true)
 * Filter.by("name", EQ, "Alice").add("age", GTE, 18).or(Filter.by("admin", EQ, true));
 * // city = 'Hamburg' OR city = 'Berlin'
 * Filter.or().add("city", EQ, "Hamburg").add("city", EQ, "Berlin");
 * }</pre>
 *
 * <p>
 * Operators:
 * <ul>
 * <li>{@code EQ}, {@code NE}, {@code LT}, {@code LTE}, {@code GT}, {@code GTE}: exact comparison, can use an
 * index. {@code EQ} / {@code NE} with a {@code null} value test for {@code IS NULL} / {@code IS NOT NULL}.</li>
 * <li>{@code EQ_IGNORE_CASE}, {@code NE_IGNORE_CASE}: case-insensitive for {@code String} values (cannot use a
 * plain index).</li>
 * <li>{@code CONTAINS}, {@code STARTS_WITH}, {@code ENDS_WITH}: case-insensitive for {@code String} values.</li>
 * <li>{@code IN}: one collection or array value, or the values themselves; exact.</li>
 * <li>{@code BETWEEN}: exactly two values, both bounds inclusive.</li>
 * <li>{@code IS_NULL}, {@code IS_NOT_NULL}: no value.</li>
 * </ul>
 */
public class Filter {

    private enum Connector {
        AND,
        OR
    }

    private record Term(Connector connector, Condition condition, Filter group) {
    }

    private final List<Term> terms = new ArrayList<>();
    private final Connector connector;

    private Filter(Connector connector) {
        this.connector = connector;
    }

    /** An empty filter whose {@link #add added} conditions are combined with AND. */
    public static Filter and() {
        return new Filter(Connector.AND);
    }

    /** An empty filter whose {@link #add added} conditions are combined with OR. */
    public static Filter or() {
        return new Filter(Connector.OR);
    }

    /** A filter with one condition; further {@link #add added} conditions are combined with AND. */
    public static Filter by(String property, Operator op, Object... values) {
        return and().add(property, op, values);
    }

    /**
     * Adds a condition, combined with this filter's connector (AND for {@link #and()} and {@link #by}, OR for
     * {@link #or()}).
     */
    public Filter add(String property, Operator op, Object... values) {
        Condition condition = new Condition(property, op, values);
        condition.validate();
        terms.add(new Term(connector, condition, null));
        return this;
    }

    /** Combines everything so far with {@code other} by OR: {@code (this) OR (other)}. */
    public Filter or(Filter other) {
        return group(Connector.OR, other);
    }

    /** Combines everything so far with {@code other} by AND: {@code (this) AND (other)}. */
    public Filter and(Filter other) {
        return group(Connector.AND, other);
    }

    private Filter group(Connector groupConnector, Filter other) {
        if (other == null) {
            throw new IllegalArgumentException("Filter group must not be null");
        }
        if (other == this) {
            throw new IllegalArgumentException("A filter cannot contain itself");
        }
        terms.add(new Term(groupConnector, null, other));
        return this;
    }

    /**
     * The property names used by this filter and its groups.
     */
    public java.util.Set<String> properties() {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (Term term : terms) {
            if (term.condition() != null) {
                names.add(term.condition().property());
            } else {
                names.addAll(term.group().properties());
            }
        }
        return names;
    }

    /**
     * Converts this filter to a Cypher WHERE clause and parameter map. An empty filter gives an empty clause.
     */
    public CypherFragment toCypher(String alias) {
        CypherIdentifier.requireValidIdentifier(alias);
        Map<String, Object> params = new LinkedHashMap<>();
        String cypher = buildClause(alias, new AtomicInteger(0), params);
        return new CypherFragment(cypher.isEmpty() ? "" : "WHERE " + cypher, params);
    }

    private String buildClause(String alias, AtomicInteger counter, Map<String, Object> params) {
        StringBuilder expression = new StringBuilder();
        Connector previous = null;
        for (Term term : terms) {
            String part = term.condition() != null
                    ? term.condition().toCypher(alias, counter, params)
                    : term.group().buildClause(alias, counter, params);
            if (part.isEmpty()) {
                continue;
            }
            if (term.group() != null) {
                part = "(" + part + ")";
            }
            if (expression.isEmpty()) {
                expression.append(part);
            } else {
                // AND binds tighter than OR in Cypher: parenthesise what came before when the connector changes,
                // so that the filter reads left to right
                if (previous != null && previous != term.connector()) {
                    expression.insert(0, '(').append(')');
                }
                expression.append(' ').append(term.connector()).append(' ').append(part);
                previous = term.connector();
            }
        }
        return expression.toString();
    }

    /**
     * A single condition like {@code n.name = $name_0}.
     */
    public record Condition(String property, Operator op, Object... values) {

        void validate() {
            CypherIdentifier.requireValidProperty(property);
            if (op == null) {
                throw new IllegalArgumentException("Filter operator must not be null");
            }
            int count = values == null ? 0 : values.length;
            switch (op) {
                case IS_NULL, IS_NOT_NULL -> {
                    if (count != 0) {
                        throw new IllegalArgumentException(op + " takes no value");
                    }
                }
                case BETWEEN -> {
                    if (count != 2 || values[0] == null || values[1] == null) {
                        throw new IllegalArgumentException("BETWEEN takes exactly two non-null values");
                    }
                }
                case IN -> {
                    if (count == 0) {
                        throw new IllegalArgumentException("IN takes at least one value");
                    }
                }
                case EQ, NE, EQ_IGNORE_CASE, NE_IGNORE_CASE -> {
                    if (count > 1) {
                        throw new IllegalArgumentException(op + " takes one value");
                    }
                }
                default -> {
                    if (count != 1 || values[0] == null) {
                        throw new IllegalArgumentException(op + " takes exactly one non-null value");
                    }
                }
            }
        }

        String toCypher(String alias, AtomicInteger counter, Map<String, Object> params) {
            String nodeProp = alias + "." + CypherIdentifier.requireValidProperty(property);
            Object value = (values != null && values.length > 0) ? values[0] : null;

            return switch (op) {
                case IS_NULL -> nodeProp + " IS NULL";
                case IS_NOT_NULL -> nodeProp + " IS NOT NULL";
                // "= null" is never true in Cypher; compare with null the way callers mean it
                case EQ, EQ_IGNORE_CASE -> value == null ? nodeProp + " IS NULL" : compare(nodeProp, value, counter, params);
                case NE, NE_IGNORE_CASE ->
                    value == null ? nodeProp + " IS NOT NULL" : compare(nodeProp, value, counter, params);
                case BETWEEN -> {
                    String lower = parameter(counter, params, values[0]);
                    String upper = parameter(counter, params, values[1]);
                    yield nodeProp + " >= $" + lower + " AND " + nodeProp + " <= $" + upper;
                }
                case IN -> nodeProp + " IN $" + parameter(counter, params, inValues());
                default -> compare(nodeProp, value, counter, params);
            };
        }

        private String compare(String nodeProp, Object value, AtomicInteger counter, Map<String, Object> params) {
            String param = parameter(counter, params, value);
            // toLower() only for String values: on a number, boolean or temporal it is a type error in Cypher
            if (op.ignoresCase && value instanceof CharSequence) {
                return "toLower(" + nodeProp + ") " + op.symbol + " toLower($" + param + ")";
            }
            return nodeProp + " " + op.symbol + " $" + param;
        }

        private List<Object> inValues() {
            if (values.length == 1 && values[0] instanceof Collection<?> collection) {
                return new ArrayList<>(collection);
            }
            if (values.length == 1 && values[0] instanceof Object[] array) {
                return Arrays.asList(array);
            }
            return Arrays.asList(values);
        }

        private String parameter(AtomicInteger counter, Map<String, Object> params, Object value) {
            String name = property + "_" + counter.getAndIncrement();
            params.put(name, value instanceof CharSequence ? value.toString() : value);
            return name;
        }
    }

    /**
     * Supported operators for Cypher WHERE clauses.
     */
    public enum Operator {
        EQ("=", false),
        NE("<>", false),
        EQ_IGNORE_CASE("=", true),
        NE_IGNORE_CASE("<>", true),
        LT("<", false),
        LTE("<=", false),
        GT(">", false),
        GTE(">=", false),
        CONTAINS("CONTAINS", true),
        STARTS_WITH("STARTS WITH", true),
        ENDS_WITH("ENDS WITH", true),
        IN("IN", false),
        BETWEEN("BETWEEN", false),
        IS_NULL("IS NULL", false),
        IS_NOT_NULL("IS NOT NULL", false);

        final String symbol;
        final boolean ignoresCase;

        Operator(String symbol, boolean ignoresCase) {
            this.symbol = symbol;
            this.ignoresCase = ignoresCase;
        }
    }

    /**
     * Returned from toCypher() – both WHERE clause and param map.
     */
    public record CypherFragment(String clause, Map<String, Object> params) {
    }
}
