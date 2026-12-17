package de.prgrm.quarkus.neo4j.ogm.processor.relations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.EntityModel;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil.CollectionKind;
import de.prgrm.quarkus.neo4j.ogm.processor.util.RelationshipField;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;

abstract class AbstractRelationLoaderGenerator {

    /**
     * Builds the batch query that fetches the targets of one relationship for many source nodes at once.
     * The sources are matched by their {@code @NodeId} property ({@code $ids}), the targets by their
     * resolved label. Every row carries the field index as {@code __f}, the source id as {@code __src} and
     * the target as {@code node}, so that the queries of all fields of an entity combine into one
     * {@code UNION ALL} query. Undirected patterns ({@code BOTH}, {@code UNDIRECTED}) return each (source,
     * target) pair once, even if edges exist in both directions.
     */
    protected String buildBatchQuery(int fieldIndex, String sourceLabel, String sourceIdProperty,
            Direction direction, String relationType, String targetLabel) {
        String left = direction == Direction.INCOMING ? "<-" : "-";
        String right = direction == Direction.OUTGOING ? "->" : "-";
        String distinct = direction == Direction.BOTH || direction == Direction.UNDIRECTED ? "DISTINCT " : "";
        return String.format(
                "MATCH (n:%s)%s[:%s]%s(m:%s) WHERE n.%s IN $ids RETURN %s%d AS __f, n.%s AS __src, m AS node",
                sourceLabel, left, relationType, right, targetLabel, sourceIdProperty, distinct, fieldIndex,
                sourceIdProperty);
    }

    /**
     * A relationship field that is loaded by the generated loader.
     */
    protected record RelationField(String name, String setter, CollectionKind kind, ClassName relatedType,
            int maxDepth, String query) {

        boolean isCollection() {
            return kind != CollectionKind.NONE;
        }
    }

    /**
     * Collects the fetchable relationship fields of an entity type (inherited ones included) in
     * declaration order.
     */
    protected List<RelationField> relationFields(TypeElement entityType, ProcessingEnvironment env) {
        EntityModel model = EntityModel.of(entityType, env);
        String sourceLabel = model.label();
        String sourceIdProperty = model.idField().map(MapperUtil::getPropertyName).orElse("id");

        List<RelationField> fields = new ArrayList<>();
        for (RelationshipField rel : model.relationships()) {
            if (!rel.isFetched()) {
                continue;
            }
            fields.add(new RelationField(rel.name(), MapperUtil.resolveSetterName(rel.field()), rel.kind(),
                    rel.targetClass(), rel.relationship().maxDepth(),
                    buildBatchQuery(fields.size(), sourceLabel, sourceIdProperty, rel.relationship().direction(),
                            rel.type(), rel.targetLabel())));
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
        if (field.isCollection()) {
            code.addStatement("entity.$L(new $T<>(items))", field.setter(), field.kind().implementation());
        } else {
            code.addStatement("entity.$L(items.isEmpty() ? null : items.get(0))", field.setter());
        }
        code.endControlFlow();
        if (field.isCollection()) {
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

    protected static final ClassName RELATION_QUERY = ClassName.get(
            "de.prgrm.quarkus.neo4j.ogm.runtime.repository", "RelationBatch", "Query");

    protected static final ClassName RELATION_BATCH = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
            "RelationBatch");

    abstract void generateRelationLoader(
            String packageName,
            TypeElement entityType,
            String loaderClassName,
            javax.annotation.processing.ProcessingEnvironment processingEnv);
}
