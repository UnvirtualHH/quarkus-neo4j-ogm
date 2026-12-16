package de.prgrm.quarkus.neo4j.ogm.runtime.processor.relations;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.ElementFilter;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeId;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Relationship;

abstract class AbstractRelationLoaderGenerator {

    protected boolean shouldFetchRelationship(Relationship rel) {
        return rel.mode() == RelationshipMode.FETCH_ONLY
                || rel.mode() == RelationshipMode.FETCH_AND_PERSIST;
    }

    /**
     * Builds the query that fetches the targets of one relationship. The source node is matched by its
     * {@code @NodeId} property, the target by its resolved label.
     */
    protected String buildQuery(String sourceLabel, String sourceIdProperty, Direction direction, String relationType,
            String targetLabel) {
        String left = direction == Direction.INCOMING ? "<-" : "-";
        String right = direction == Direction.OUTGOING ? "->" : "-";
        return String.format("MATCH (n:%s {%s: $id})%s[:%s]%s(m:%s) RETURN m AS node",
                sourceLabel, sourceIdProperty, left, relationType, right, targetLabel);
    }

    /**
     * Resolves the Neo4j label of an entity type: the {@code @NodeEntity(label = ...)} value if present,
     * otherwise the simple class name.
     */
    protected String resolveLabel(TypeElement type) {
        NodeEntity nodeEntity = type.getAnnotation(NodeEntity.class);
        if (nodeEntity != null && !nodeEntity.label().isEmpty()) {
            return nodeEntity.label();
        }
        return type.getSimpleName().toString();
    }

    /**
     * Resolves the label for a fully qualified type name, falling back to the simple name when the type
     * cannot be resolved.
     */
    protected String resolveLabel(String qualifiedType, ProcessingEnvironment env) {
        TypeElement te = env.getElementUtils().getTypeElement(qualifiedType);
        if (te != null) {
            return resolveLabel(te);
        }
        int lastDot = qualifiedType.lastIndexOf('.');
        return (lastDot >= 0) ? qualifiedType.substring(lastDot + 1) : qualifiedType;
    }

    /**
     * Resolves the property name of the {@code @NodeId} field (the field name), defaulting to {@code id}.
     */
    protected String resolveIdProperty(TypeElement type) {
        for (VariableElement field : ElementFilter.fieldsIn(type.getEnclosedElements())) {
            if (field.getAnnotation(NodeId.class) != null) {
                return field.getSimpleName().toString();
            }
        }
        return "id";
    }

    protected String resolveSetterName(VariableElement field) {
        String name = field.getSimpleName().toString();
        return "set" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    protected String resolveGetterName(VariableElement field) {
        String name = field.getSimpleName().toString();
        return "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    abstract void generateRelationLoader(
            String packageName,
            TypeElement entityType,
            String loaderClassName,
            javax.annotation.processing.ProcessingEnvironment processingEnv);
}
