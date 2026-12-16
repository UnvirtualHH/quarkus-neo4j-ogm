package de.prgrm.quarkus.neo4j.ogm.processor.util;

import java.util.Optional;

import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.ClassName;

import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil.CollectionKind;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Relationship;

/**
 * A {@code @Relationship} field: single-valued or a {@code List}, {@code Set} or {@code Collection} of
 * the target entity. The target type is derived from the field's type mirror; for a wildcard element
 * type ({@code List<? extends X>}) the upper bound.
 *
 * @param field the field
 * @param relationship its annotation
 * @param kind the collection kind, {@link CollectionKind#NONE} for a single-valued relationship
 * @param target the target type element, {@code null} if it cannot be determined
 * @param wildcard true if the collection's element type is a wildcard
 */
public record RelationshipField(VariableElement field, Relationship relationship, CollectionKind kind,
        TypeElement target, boolean wildcard) {

    /**
     * Analyses a field; empty if it has no {@code @Relationship}.
     */
    public static Optional<RelationshipField> of(VariableElement field, Types types, Elements elements) {
        Relationship rel = field.getAnnotation(Relationship.class);
        if (rel == null) {
            return Optional.empty();
        }
        TypeMirror type = MapperUtil.typeOf(field);
        CollectionKind kind = MapperUtil.collectionKind(type, types, elements);
        TypeMirror targetType = kind == CollectionKind.NONE ? type : MapperUtil.elementType(type).orElse(null);
        return Optional.of(new RelationshipField(field, rel, kind, MapperUtil.asTypeElement(targetType, types),
                kind != CollectionKind.NONE && MapperUtil.hasWildcardElement(type)));
    }

    public boolean isCollection() {
        return kind != CollectionKind.NONE;
    }

    public ClassName targetClass() {
        return ClassName.get(target);
    }

    public String name() {
        return field.getSimpleName().toString();
    }

    public String type() {
        return relationship.type();
    }

    public RelationshipMode mode() {
        return relationship.mode();
    }

    public boolean isFetched() {
        return mode() == RelationshipMode.FETCH_ONLY || mode() == RelationshipMode.FETCH_AND_PERSIST;
    }

    public boolean isPersisted() {
        return mode() == RelationshipMode.PERSIST_ONLY || mode() == RelationshipMode.FETCH_AND_PERSIST;
    }

    /** The label of the target entity. */
    public String targetLabel() {
        return labelOf(target);
    }

    /**
     * The Neo4j label of an entity type: the {@code @NodeEntity(label = ...)} value if present, otherwise
     * the simple class name.
     */
    public static String labelOf(TypeElement type) {
        NodeEntity nodeEntity = type.getAnnotation(NodeEntity.class);
        if (nodeEntity != null && !nodeEntity.label().isEmpty()) {
            return nodeEntity.label();
        }
        return type.getSimpleName().toString();
    }
}
