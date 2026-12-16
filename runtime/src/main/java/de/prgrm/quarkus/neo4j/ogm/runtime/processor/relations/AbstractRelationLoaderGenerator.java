package de.prgrm.quarkus.neo4j.ogm.runtime.processor.relations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeId;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Relationship;
import de.prgrm.quarkus.neo4j.ogm.runtime.processor.util.MapperUtil;

abstract class AbstractRelationLoaderGenerator {

    protected boolean shouldFetchRelationship(Relationship rel) {
        return rel.mode() == RelationshipMode.FETCH_ONLY
                || rel.mode() == RelationshipMode.FETCH_AND_PERSIST;
    }

    /**
     * Builds the batch query that fetches the targets of one relationship for many source nodes at once.
     * The sources are matched by their {@code @NodeId} property ({@code $ids}), the targets by their
     * resolved label. Every row carries the source id as {@code __src} and the target as {@code node}.
     */
    protected String buildBatchQuery(String sourceLabel, String sourceIdProperty, Direction direction,
            String relationType, String targetLabel) {
        String left = direction == Direction.INCOMING ? "<-" : "-";
        String right = direction == Direction.OUTGOING ? "->" : "-";
        return String.format("MATCH (n:%s)%s[:%s]%s(m:%s) WHERE n.%s IN $ids RETURN n.%s AS __src, m AS node",
                sourceLabel, left, relationType, right, targetLabel, sourceIdProperty, sourceIdProperty);
    }

    /**
     * A relationship field that is loaded by the generated loader.
     */
    protected record RelationField(String name, String setter, boolean isList, ClassName relatedType, int maxDepth,
            String query) {
    }

    /**
     * Collects the fetchable relationship fields of an entity type in declaration order.
     */
    protected List<RelationField> relationFields(TypeElement entityType, ProcessingEnvironment env) {
        Types types = env.getTypeUtils();
        TypeMirror listType = types.erasure(env.getElementUtils().getTypeElement("java.util.List").asType());
        String sourceLabel = resolveLabel(entityType);
        String sourceIdProperty = resolveIdProperty(entityType);

        List<RelationField> fields = new ArrayList<>();
        for (VariableElement field : ElementFilter.fieldsIn(entityType.getEnclosedElements())) {
            Relationship rel = field.getAnnotation(Relationship.class);
            if (rel == null || !shouldFetchRelationship(rel)) {
                continue;
            }
            String fieldType = MapperUtil.stripAnnotations(field.asType().toString());
            boolean isList = types.isAssignable(field.asType(), listType);
            String relatedType = isList
                    ? fieldType.substring(fieldType.indexOf('<') + 1, fieldType.lastIndexOf('>'))
                    : fieldType;
            fields.add(new RelationField(field.getSimpleName().toString(), resolveSetterName(field), isList,
                    ClassName.bestGuess(relatedType), rel.maxDepth(),
                    buildBatchQuery(sourceLabel, sourceIdProperty, rel.direction(), rel.type(),
                            resolveLabel(relatedType, env))));
        }
        return fields;
    }

    /**
     * Emits the code that assigns the loaded targets of one relationship field to every entity of the
     * current batch and collects them into {@code next} for the next traversal level. Expects
     * {@code groups} (source id key to entities) and {@code related} (source id key to targets).
     */
    protected CodeBlock assignRelated(RelationField field) {
        CodeBlock.Builder code = CodeBlock.builder()
                .addStatement("$T<$T> next = new $T<>()", List.class, field.relatedType(), ArrayList.class)
                .beginControlFlow("for (var group : groups.entrySet())")
                .addStatement("$T<$T> items = related.getOrDefault(group.getKey(), $T.of())", List.class,
                        field.relatedType(), List.class)
                .beginControlFlow("for (var entity : group.getValue())");
        if (field.isList()) {
            code.addStatement("entity.$L(new $T<>(items))", field.setter(), ArrayList.class);
        } else {
            code.addStatement("entity.$L(items.isEmpty() ? null : items.get(0))", field.setter());
        }
        code.endControlFlow();
        if (field.isList()) {
            code.addStatement("next.addAll(items)");
        } else {
            code.beginControlFlow("if (!items.isEmpty())")
                    .addStatement("next.add(items.get(0))")
                    .endControlFlow();
        }
        return code.endControlFlow().build();
    }

    /**
     * Emits the code that groups the entities of the batch by node id, skipping entities without id and
     * entities already visited in this operation. Entities of the batch sharing an id are queried once
     * and all receive the result.
     *
     * @param visitCheck expression that is true if the entity may be visited
     * @param markVisited statement that marks the entity as visited, or {@code null} if the check marks it
     */
    protected CodeBlock groupEntities(ClassName entityType, String visitCheck, String markVisited) {
        CodeBlock.Builder code = CodeBlock.builder()
                .addStatement("$T<Object, $T<$T>> groups = new $T<>()", Map.class, List.class, entityType,
                        LinkedHashMap.class)
                .beginControlFlow("for ($T entity : entities)", entityType)
                .addStatement("Object id = getNodeId(entity)")
                .beginControlFlow("if (id == null)")
                .addStatement("continue")
                .endControlFlow()
                .addStatement("Object key = $T.key(id)", RELATION_BATCH)
                .addStatement("$T<$T> group = groups.get(key)", List.class, entityType)
                .beginControlFlow("if (group != null)")
                .addStatement("group.add(entity)")
                .nextControlFlow("else if (" + visitCheck + ")");
        if (markVisited != null) {
            code.addStatement(markVisited);
        }
        return code.addStatement("groups.put(key, new $T<>($T.of(entity)))", ArrayList.class, List.class)
                .endControlFlow()
                .endControlFlow()
                .build();
    }

    protected static final ClassName RELATION_BATCH = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
            "RelationBatch");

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
