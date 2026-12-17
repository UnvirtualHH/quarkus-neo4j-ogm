package de.prgrm.quarkus.neo4j.ogm.processor.relations;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.ParameterizedTypeName;
import com.palantir.javapoet.TypeSpec;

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

    // ------------------------------------------------------------------ relationship tree

    /** The depth limit of the traversal (the visitors' maximum depth): entities deeper are not expanded. */
    static final int TREE_MAX_DEPTH = 5;

    /** Above this many relationship lists the relationships are loaded level by level. */
    static final int TREE_MAX_LISTS = 32;

    /**
     * The relationship tree of an entity type bound to {@code n}: one map with an entry {@code __r<i>} per
     * relationship field <i>i</i> loaded at depth 0, each a list of the related nodes' properties with their own
     * entries, nested as deep as the depth limits allow, so that the relationships load with the entity in one
     * query (see the runtime's {@code RelationTree}). {@code null} if they are loaded level by level instead: if
     * there are none, if the related types form a cycle (the tree would repeat entities the level-by-level load
     * skips as already visited, possibly many times) or if the tree would get too large.
     */
    protected String relationTree(TypeElement entityType, ProcessingEnvironment env) {
        List<String> path = new ArrayList<>();
        path.add(entityType.getQualifiedName().toString());
        int[] lists = { 0 };
        String entries = treeEntries(entityType, "n", 0, path, lists, env);
        return entries == null || entries.isEmpty() ? null : "{" + entries + "}";
    }

    /** The tree entries of the node bound to {@code var} at {@code depth}; {@code null} if there is no tree. */
    private String treeEntries(TypeElement type, String var, int depth, List<String> path, int[] lists,
            ProcessingEnvironment env) {
        if (depth > TREE_MAX_DEPTH) {
            return "";
        }
        List<String> entries = new ArrayList<>();
        int field = 0;
        for (RelationshipField rel : EntityModel.of(type, env).relationships()) {
            if (!rel.isFetched()) {
                continue;
            }
            int index = field++;
            int maxDepth = rel.relationship().maxDepth();
            if (maxDepth >= 0 && depth >= maxDepth) {
                continue; // not loaded at this depth
            }
            if (rel.target() == null || path.contains(rel.target().getQualifiedName().toString())
                    || ++lists[0] > TREE_MAX_LISTS) {
                return null;
            }
            String node = "t" + lists[0];
            path.add(rel.target().getQualifiedName().toString());
            String nested = treeEntries(rel.target(), node, depth + 1, path, lists, env);
            path.removeLast();
            if (nested == null) {
                return null;
            }
            String projection = node + "{.*" + (nested.isEmpty() ? "" : ", " + nested) + "}";
            Direction direction = rel.relationship().direction();
            String left = direction == Direction.INCOMING ? "<-" : "-";
            String right = direction == Direction.OUTGOING ? "->" : "-";
            String list;
            if (direction == Direction.BOTH || direction == Direction.UNDIRECTED) {
                // each related node once, as the level-by-level query (DISTINCT) returns it
                String match = node + "m";
                String seen = node + "s";
                list = "[" + node + " IN reduce(" + seen + " = [], " + match + " IN [(" + var + ")" + left + "[:"
                        + rel.type() + "]" + right + "(" + match + ":" + rel.targetLabel() + ") | " + match
                        + "] | CASE WHEN " + match + " IN " + seen + " THEN " + seen + " ELSE " + seen + " + ["
                        + match + "] END) | " + projection + "]";
            } else {
                list = "[(" + var + ")" + left + "[:" + rel.type() + "]" + right + "(" + node + ":"
                        + rel.targetLabel() + ") | " + projection + "]";
            }
            entries.add("__r" + index + ": " + list);
        }
        return String.join(", ", entries);
    }

    /**
     * Emits {@code relationTree()} and {@code assignTree(...)}: the relationships of a batch of entities at one
     * depth, assigned from their trees exactly as the level-by-level loader assigns the results of its queries.
     *
     * @param repository the expression of the repository of a related type, with {@code $T} for the type
     */
    protected void addTreeMethods(TypeSpec.Builder loader, ClassName entity, TypeElement entityType,
            List<RelationField> fields, String repository, ProcessingEnvironment env) {
        if (fields.isEmpty()) {
            return;
        }
        String tree = relationTree(entityType, env);
        if (tree != null) {
            loader.addMethod(MethodSpec.methodBuilder("relationTree")
                    .addAnnotation(Override.class)
                    .addModifiers(Modifier.PUBLIC)
                    .returns(String.class)
                    .addStatement("return $S", tree)
                    .build());
        }
        MethodSpec.Builder method = MethodSpec.methodBuilder("assignTree")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .addParameter(ParameterizedTypeName.get(ClassName.get(List.class), entity), "entities")
                .addParameter(ParameterizedTypeName.get(ClassName.get(List.class), VALUE), "trees")
                .addParameter(int.class, "currentDepth")
                .addParameter(TREE_LEVEL, "level")
                // the same grouping as loadRelations: entities sharing an id are expanded together
                .addStatement("$T<Object, $T<$T>> groups = new $T<>()", Map.class, List.class, entity,
                        LinkedHashMap.class)
                .addStatement("$T<Object, $T> groupTrees = new $T<>()", Map.class, VALUE, HashMap.class)
                .beginControlFlow("for (int i = 0; i < entities.size(); i++)")
                .addStatement("$T entity = entities.get(i)", entity)
                .addStatement("Object id = getNodeId(entity)")
                .beginControlFlow("if (id == null)")
                .addStatement("continue")
                .endControlFlow()
                .addStatement("Object key = $T.key(id)", RELATION_BATCH)
                .addStatement("$T<$T> group = groups.get(key)", List.class, entity)
                .beginControlFlow("if (group != null)")
                .addStatement("group.add(entity)")
                .nextControlFlow("else if (level.visit(entity, currentDepth))")
                .addStatement("groups.put(key, new $T<>($T.of(entity)))", ArrayList.class, List.class)
                .addStatement("groupTrees.put(key, trees.get(i))")
                .endControlFlow()
                .endControlFlow()
                .beginControlFlow("if (groups.isEmpty())")
                .addStatement("return")
                .endControlFlow();
        for (int i = 0; i < fields.size(); i++) {
            RelationField field = fields.get(i);
            method.addComment("Relation $L (max depth: $L)", field.name(), field.maxDepth())
                    .beginControlFlow("if (level.loads(currentDepth, $L))", field.maxDepth())
                    .addStatement("var repository = " + repository, field.relatedType())
                    .addStatement("var mapper = repository.getEntityMapper()")
                    .beginControlFlow("for (var group : groups.entrySet())")
                    .addStatement("$T<$T> values = $T.field(groupTrees.get(group.getKey()), $S)", List.class, VALUE,
                            RELATION_TREE, "__r" + i)
                    .addStatement("$T<$T> items = new $T<>(values.size())", List.class, field.relatedType(),
                            ArrayList.class)
                    .beginControlFlow("for ($T value : values)", VALUE)
                    .addStatement("items.add(mapper.mapFromValue(value))")
                    .endControlFlow()
                    .beginControlFlow("for (var entity : group.getValue())");
            if (field.isCollection()) {
                method.addStatement("entity.$L(new $T<>(items))", field.setter(), field.kind().implementation())
                        .endControlFlow()
                        .beginControlFlow("for (int j = 0; j < items.size(); j++)")
                        .addStatement("level.add(repository, items.get(j), values.get(j))")
                        .endControlFlow();
            } else {
                method.addStatement("entity.$L(items.isEmpty() ? null : items.get(0))", field.setter())
                        .endControlFlow()
                        .beginControlFlow("if (!items.isEmpty())")
                        .addStatement("level.add(repository, items.get(0), values.get(0))")
                        .endControlFlow();
            }
            method.endControlFlow().endControlFlow();
        }
        loader.addMethod(method.build());
    }

    protected static final ClassName VALUE = ClassName.get("org.neo4j.driver", "Value");

    protected static final ClassName RELATION_TREE = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
            "RelationTree");

    protected static final ClassName TREE_LEVEL = RELATION_TREE.nestedClass("Level");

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
