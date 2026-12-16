package de.prgrm.quarkus.neo4j.ogm.processor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;

import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.processor.util.RelationshipField;
import de.prgrm.quarkus.neo4j.ogm.runtime.config.FieldMappingStrategy;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Convert;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Enumerated;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository.RepositoryType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeId;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Property;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Relationship;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Transient;

/**
 * The fields of an entity as all generators see them: collected along the superclass chain (see
 * {@link MapperUtil#collectFields}), split into stored properties and relationships.
 */
public final class EntityModel {

    private final TypeElement type;
    private final FieldMappingStrategy strategy;
    private final List<VariableElement> fields;
    private final List<VariableElement> properties = new ArrayList<>();
    private final List<RelationshipField> relationships = new ArrayList<>();

    private EntityModel(TypeElement type, ProcessingEnvironment env) {
        this.type = type;
        NodeEntity nodeEntity = type.getAnnotation(NodeEntity.class);
        this.strategy = nodeEntity == null ? FieldMappingStrategy.IMPLICIT : nodeEntity.fieldMappingStrategy();
        this.fields = MapperUtil.collectFields(type);
        for (VariableElement field : fields) {
            Optional<RelationshipField> rel = RelationshipField.of(field, env.getTypeUtils(), env.getElementUtils());
            if (rel.isPresent()) {
                if (!isJavaTransient(field)) {
                    relationships.add(rel.get());
                }
            } else if (isPropertyCandidate(field) && TypeHandlerRegistry.findHandler(field).isPresent()) {
                properties.add(field);
            }
        }
    }

    /**
     * Builds the model of an entity; sets the entity as {@link MapperUtil#enterEntity current entity}.
     */
    public static EntityModel of(TypeElement type, ProcessingEnvironment env) {
        TypeHandlerRegistry.init(env);
        if (MapperUtil.currentEntity() != type) {
            MapperUtil.enterEntity(env, type);
        }
        return new EntityModel(type, env);
    }

    public TypeElement type() {
        return type;
    }

    public FieldMappingStrategy strategy() {
        return strategy;
    }

    /** All instance fields, including inherited ones. */
    public List<VariableElement> fields() {
        return fields;
    }

    /** The fields stored as node properties (the id included), in declaration order. */
    public List<VariableElement> properties() {
        return properties;
    }

    /** The relationship fields. */
    public List<RelationshipField> relationships() {
        return relationships;
    }

    public Optional<VariableElement> idField() {
        return fields.stream().filter(f -> f.getAnnotation(NodeId.class) != null).findFirst();
    }

    public String label() {
        return RelationshipField.labelOf(type);
    }

    public RepositoryType repositoryType() {
        return repositoryType(type);
    }

    public static RepositoryType repositoryType(TypeElement type) {
        GenerateRepository genRepo = type.getAnnotation(GenerateRepository.class);
        return genRepo == null ? RepositoryType.BOTH : genRepo.value();
    }

    /**
     * True if the field is meant to be stored as a property: not a relationship, not {@code @Transient}
     * or {@code transient}, and in {@code EXPLICIT} mode annotated with a mapping annotation. Whether its
     * type is supported is not checked.
     */
    public boolean isPropertyCandidate(VariableElement field) {
        if (field.getAnnotation(Relationship.class) != null
                || field.getAnnotation(Transient.class) != null
                || isJavaTransient(field)) {
            return false;
        }
        if (strategy == FieldMappingStrategy.EXPLICIT) {
            return isExplicitlyMapped(field);
        }
        return true;
    }

    /** True if the field carries an annotation that asks for it to be stored. */
    public static boolean isExplicitlyMapped(VariableElement field) {
        return field.getAnnotation(Property.class) != null
                || field.getAnnotation(NodeId.class) != null
                || field.getAnnotation(Convert.class) != null
                || field.getAnnotation(Enumerated.class) != null;
    }

    private static boolean isJavaTransient(VariableElement field) {
        return field.getModifiers().contains(Modifier.TRANSIENT);
    }
}
