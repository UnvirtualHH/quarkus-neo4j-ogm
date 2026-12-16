package de.prgrm.quarkus.neo4j.ogm.runtime.mapping;

public interface EntityMapper<T> {
    /**
     * Maps a Neo4j record to the entity.
     *
     * @param record The Neo4j record retrieved from the database.
     * @param alias The alias for the node in the Cypher query.
     * @return The mapped entity of type T.
     */
    T map(org.neo4j.driver.Record record, String alias);

    /**
     * Converts the entity into a map of Cypher parameters.
     *
     * @param entity The entity to convert.
     * @return A map of parameters to be used in Cypher queries.
     */
    EntityWithRelations toDb(T entity);

    /**
     * Returns the node ID of the entity.
     *
     * @param entity The entity to get the node ID from.
     * @return The node ID of the entity.
     */
    Object getNodeId(T entity);

    String getNodeIdPropertyName();

    /**
     * Returns the Neo4j label of the entity, or {@code null} if the mapper does not map a node entity.
     * Generated mappers return the {@code @NodeEntity} label.
     *
     * @return the label, or {@code null}
     */
    default String getNodeLabel() {
        return null;
    }

    /**
     * Returns the stored property names of the entity (id included), or {@code null} if unknown.
     * Generated mappers return the names of all properties they write, honouring {@code @Property} names.
     *
     * @return stored property names of the entity (id included), or null if unknown
     */
    default java.util.Set<String> getPropertyNames() {
        return null;
    }

    void setRelation(T entity, String relationType, Object relatedEntity);

    /**
     * Maps an entity from a raw Neo4j Value (node).
     * Used for mapping relationship data returned as additional columns in custom queries.
     *
     * @param nodeValue The Neo4j Value representing a node.
     * @return The mapped entity of type T.
     */
    default T mapFromValue(org.neo4j.driver.Value nodeValue) {
        throw new UnsupportedOperationException("mapFromValue not implemented for " + getClass().getName());
    }

    /**
     * Applies context-aware converters after relationships have been loaded.
     * This method should be called after all relationships are set on the entity.
     *
     * @param entity The entity with loaded relationships.
     */
    default void applyPostLoadConverters(T entity) {
        // Default implementation does nothing - mappers with context-aware converters will override
    }

    default Object convertValue(Object value) {
        return value;
    }
}
