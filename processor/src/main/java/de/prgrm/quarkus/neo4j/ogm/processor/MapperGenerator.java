package de.prgrm.quarkus.neo4j.ogm.processor;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.*;
import javax.tools.Diagnostic;

import jakarta.enterprise.context.ApplicationScoped;

import com.palantir.javapoet.*;

import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.processor.util.RelationshipField;
import de.prgrm.quarkus.neo4j.ogm.runtime.config.FieldMappingStrategy;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Convert;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Direction;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;

public class MapperGenerator {

    private final FieldMappingStrategy strategy;
    private EntityModel model;

    public MapperGenerator(FieldMappingStrategy strategy) {
        this.strategy = strategy;
    }

    // ======================================================================
    // Entry
    // ======================================================================

    public void generateMapper(
            String packageName,
            TypeElement entityType,
            String mapperClassName,
            ProcessingEnvironment processingEnv) {

        TypeHandlerRegistry.init(processingEnv);
        this.model = EntityModel.of(entityType, processingEnv);

        boolean hasContextAwareConverters = hasContextAwareConverters(entityType, processingEnv);

        MethodSpec mapFromValueMethod = generateMapFromValueMethod(entityType, processingEnv);
        MethodSpec mapMethod = generateMapMethod(entityType, processingEnv, hasContextAwareConverters);
        MethodSpec toDbMethod = generateToDbMethod(entityType, processingEnv);
        MethodSpec getNodeIdMethod = generateGetNodeIdMethod(entityType);
        MethodSpec getNodeIdPropertyNameMethod = generateGetNodeIdPropertyName(entityType);
        MethodSpec getNodeLabelMethod = MethodSpec.methodBuilder("getNodeLabel")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(String.class)
                .addStatement("return $S", model.label())
                .build();
        MethodSpec getPropertyNamesMethod = generateGetPropertyNamesMethod();
        MethodSpec setRelationMethod = generateSetRelationMethod(entityType);
        MethodSpec registerSelfMethod = generateRegisterSelfMethod(entityType);
        MethodSpec applyPostLoadConvertersMethod = generateApplyPostLoadConvertersMethod(entityType, processingEnv);

        TypeSpec.Builder mapperBuilder = TypeSpec.classBuilder(mapperClassName)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addAnnotation(ApplicationScoped.class)
                .addAnnotation(ClassName.get("io.quarkus.runtime", "Startup"))
                .addSuperinterface(ParameterizedTypeName.get(
                        ClassName.get(EntityMapper.class),
                        TypeName.get(entityType.asType())))
                .addField(FieldSpec.builder(
                        ClassName.get(EntityMapperRegistry.class),
                        "registry",
                        Modifier.PRIVATE)
                        .addAnnotation(ClassName.get("jakarta.inject", "Inject"))
                        .build());

        // Only add the raw value store if the entity has context-aware converters. The mapper is an
        // @ApplicationScoped singleton shared by all threads: the store keys entities by identity, holds them
        // weakly (an entity that is never post-processed does not leak) and takes no global lock.
        if (hasContextAwareConverters) {
            mapperBuilder.addField(FieldSpec.builder(
                    ParameterizedTypeName.get(
                            ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.mapping", "RawValueStore"),
                            TypeName.get(entityType.asType())),
                    "_rawValuesByEntity",
                    Modifier.PRIVATE, Modifier.FINAL)
                    .initializer("new $T<>()",
                            ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.mapping", "RawValueStore"))
                    .build());
        }

        mapperBuilder.addMethod(mapFromValueMethod)
                .addMethod(mapMethod)
                .addMethod(toDbMethod)
                .addMethod(getNodeIdMethod)
                .addMethod(getNodeIdPropertyNameMethod)
                .addMethod(getNodeLabelMethod)
                .addMethod(getPropertyNamesMethod)
                .addMethod(setRelationMethod)
                .addMethod(registerSelfMethod);

        // Only add applyPostLoadConverters if it's not empty
        if (applyPostLoadConvertersMethod != null) {
            mapperBuilder.addMethod(applyPostLoadConvertersMethod);
        }

        TypeSpec mapperClass = mapperBuilder.build();

        try {
            JavaFile.builder(packageName, mapperClass)
                    .build()
                    .writeTo(processingEnv.getFiler());

            processingEnv.getMessager().printMessage(
                    Diagnostic.Kind.NOTE,
                    "Generated mapper: " + packageName + "." + mapperClassName);
        } catch (IOException e) {
            processingEnv.getMessager().printMessage(
                    Diagnostic.Kind.ERROR,
                    e.toString());
        }
    }

    // ======================================================================
    // mapFromValue()
    // ======================================================================

    private MethodSpec generateMapFromValueMethod(TypeElement entityType, ProcessingEnvironment env) {
        MethodSpec.Builder b = MethodSpec.methodBuilder("mapFromValue")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeName.get(entityType.asType()))
                .addParameter(ClassName.get("org.neo4j.driver", "Value"), "nodeValue");

        b.addStatement("$T instance = new $T()",
                TypeName.get(entityType.asType()),
                TypeName.get(entityType.asType()));

        for (VariableElement field : model.fields()) {
            if (!shouldIncludeField(field, env))
                continue;

            Optional<TypeHandler> handler = TypeHandlerRegistry.findHandler(field, env.getTypeUtils(), env.getElementUtils());

            if (handler.isPresent()) {
                String name = MapperUtil.getPropertyName(field);
                b.beginControlFlow(
                        "if (nodeValue.get($S) != null && !nodeValue.get($S).isNull())",
                        name, name);
                b.addCode(handler.get().generateSetterCode(field, "instance", "nodeValue"));
                b.endControlFlow();
            }
        }

        b.addStatement("return instance");
        return b.build();
    }

    // ======================================================================
    // map()
    // ======================================================================

    private MethodSpec generateMapMethod(TypeElement entityType, ProcessingEnvironment env,
            boolean hasContextAwareConverters) {
        MethodSpec.Builder b = MethodSpec.methodBuilder("map")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeName.get(entityType.asType()))
                .addParameter(ClassName.get("org.neo4j.driver", "Record"), "record")
                .addParameter(String.class, "alias");

        b.addStatement("$T instance = mapFromValue(record.get(alias))",
                TypeName.get(entityType.asType()));

        // Map DESIGN_ONLY relationships from additional record columns
        for (RelationshipField rel : model.relationships()) {
            if (rel.mode() != RelationshipMode.DESIGN_ONLY)
                continue;

            VariableElement field = rel.field();
            String fieldName = rel.name();
            String setter = MapperUtil.resolveSetterName(field);
            ClassName targetClass = rel.targetClass();

            b.beginControlFlow("if (!record.get($S).isNull())", fieldName);
            b.addStatement("$T<$T> _relMapper = registry.get($T.class)",
                    EntityMapper.class, targetClass, targetClass);

            if (rel.isCollection()) {
                b.addStatement("$T<$T> _relItems = new $T<>()",
                        rel.kind().implementation(), targetClass, rel.kind().implementation());
                b.beginControlFlow("for ($T _item : record.get($S).values())",
                        ClassName.get("org.neo4j.driver", "Value"), fieldName);
                b.beginControlFlow("if (!_item.isNull())");
                b.addStatement("_relItems.add(_relMapper.mapFromValue(_item))");
                b.endControlFlow();
                b.endControlFlow();
                b.addStatement("instance.$L(_relItems)", setter);
            } else {
                b.addStatement("instance.$L(_relMapper.mapFromValue(record.get($S)))", setter, fieldName);
            }

            b.endControlFlow();
        }

        b.addStatement("return instance");
        return b.build();
    }

    // ======================================================================
    // toDb()
    // ======================================================================

    private MethodSpec generateToDbMethod(TypeElement entityType, ProcessingEnvironment env) {
        MethodSpec.Builder b = MethodSpec.methodBuilder("toDb")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(ClassName.get(EntityWithRelations.class))
                .addParameter(TypeName.get(entityType.asType()), "entity")
                // Cycle guard: in a cyclic object graph an entity that is already being converted
                // further up the stack is returned as a reference (properties only) instead of
                // recursing into its relationships again.
                .addStatement("boolean _cycleOwner = $T.enter(entity)", ToDbCycleGuard.class)
                .beginControlFlow("try")
                .addStatement("$T<String,Object> properties = new $T<>()",
                        Map.class, java.util.HashMap.class)
                .addStatement("$T<$T> relationships = new $T<>()",
                        List.class, RelationshipData.class, java.util.ArrayList.class);

        // Properties
        for (VariableElement field : model.fields()) {
            if (!shouldIncludeField(field, env))
                continue;

            Optional<TypeHandler> handler = TypeHandlerRegistry.findHandler(field, env.getTypeUtils(), env.getElementUtils());

            handler.ifPresent(h -> b.addCode(h.generateToDbCode(field, "entity", "properties")));
        }

        b.beginControlFlow("if (!_cycleOwner)")
                .addStatement("return new $T($T.class, properties, relationships, $T.of())",
                        EntityWithRelations.class, TypeName.get(entityType.asType()), Set.class)
                .endControlFlow();

        // Relationships
        boolean hasPersistableRelationships = model.relationships().stream().anyMatch(RelationshipField::isPersisted);

        if (hasPersistableRelationships) {
            // Keys ("TYPE_DIRECTION") of relationship fields that are non-null on this instance.
            // A non-null field (even an empty collection) means the relationship is "managed" and
            // must be cleared before re-persisting, so emptying a collection detaches the existing
            // edges (issue #69). A null field is left untouched.
            b.addStatement("$T<String> _persistableKeys = new $T<>()", Set.class, java.util.HashSet.class);
        }

        for (RelationshipField rel : model.relationships()) {
            if (!rel.isPersisted())
                continue;

            String getter = MapperUtil.resolveGetterName(rel.field());
            // Key includes the target label so that multiple relationships sharing the same type but
            // pointing to different node types (issue #60) are cleared independently. The '|'
            // delimiter is safe because Cypher identifiers only contain [A-Za-z0-9_].
            String relKey = rel.type() + "|" + rel.relationship().direction().name() + "|" + rel.targetLabel();

            if (rel.isCollection()) {
                b.beginControlFlow("if (entity.$L() != null)", getter)
                        .addStatement("_persistableKeys.add($S)", relKey)
                        .beginControlFlow("for (var related : entity.$L())", getter)
                        .beginControlFlow("if (related != null)")
                        .addCode(buildRelationshipAddCode(rel, "related"))
                        .endControlFlow()
                        .endControlFlow()
                        .endControlFlow();
            } else {
                b.beginControlFlow("if (entity.$L() != null)", getter)
                        .addStatement("_persistableKeys.add($S)", relKey)
                        .addCode(buildRelationshipAddCode(rel, "entity." + getter + "()"))
                        .endControlFlow();
            }
        }

        b.addStatement("return new $T($T.class, properties, relationships, $L)",
                EntityWithRelations.class,
                TypeName.get(entityType.asType()),
                hasPersistableRelationships ? CodeBlock.of("_persistableKeys") : CodeBlock.of("$T.of()", Set.class));

        b.nextControlFlow("finally")
                .beginControlFlow("if (_cycleOwner)")
                .addStatement("$T.exit(entity)", ToDbCycleGuard.class)
                .endControlFlow()
                .endControlFlow();

        return b.build();
    }

    private CodeBlock buildRelationshipAddCode(
            RelationshipField relField,
            String accessExpr) {

        Relationship rel = relField.relationship();
        ClassName targetClass = relField.targetClass();
        CodeBlock.Builder cb = CodeBlock.builder();

        cb.addStatement(
                "$T relatedWithRels = null",
                EntityWithRelations.class);

        cb.beginControlFlow(
                "if ($T.$L == $T.PERSIST_ONLY || $T.$L == $T.FETCH_AND_PERSIST)",
                RelationshipMode.class,
                rel.mode().name(),
                RelationshipMode.class,
                RelationshipMode.class,
                rel.mode().name(),
                RelationshipMode.class);

        cb.addStatement(
                "relatedWithRels = registry.get($T.class).toDb($L)",
                targetClass,
                accessExpr);

        cb.endControlFlow();

        cb.addStatement(
                "Object targetId = registry.get($T.class).getNodeId($L)",
                targetClass,
                accessExpr);

        cb.addStatement(
                "relationships.add(new $T($S, $T.$L, $T.$L, targetId, relatedWithRels))",
                RelationshipData.class,
                rel.type(),
                Direction.class,
                rel.direction().name(),
                RelationshipMode.class,
                rel.mode().name());

        return cb.build();
    }

    // ======================================================================
    // NodeId
    // ======================================================================

    private MethodSpec generateGetNodeIdMethod(TypeElement entityType) {
        VariableElement field = model.idField().orElseThrow();
        String getter = MapperUtil.resolveGetterName(field);

        MethodSpec.Builder b = MethodSpec.methodBuilder("getNodeId")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(Object.class)
                .addParameter(TypeName.get(entityType.asType()), "entity");

        if (MapperUtil.isOfType(field, "java.util.UUID", TypeHandlerRegistry.types(), TypeHandlerRegistry.elements())) {
            b.addStatement("return entity.$L() != null ? entity.$L().toString() : null", getter, getter);
        } else {
            b.addStatement("return entity.$L()", getter);
        }
        return b.build();
    }

    private MethodSpec generateGetNodeIdPropertyName(TypeElement entityType) {
        return MethodSpec.methodBuilder("getNodeIdPropertyName")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(String.class)
                .addStatement("return $S", MapperUtil.getPropertyName(model.idField().orElseThrow()))
                .build();
    }

    /**
     * The names of the stored properties (id included), e.g. to allow-list sort and filter properties.
     */
    private MethodSpec generateGetPropertyNamesMethod() {
        List<String> names = model.properties().stream().map(MapperUtil::getPropertyName).distinct().toList();
        CodeBlock args = names.stream().map(n -> CodeBlock.of("$S", n)).collect(CodeBlock.joining(", "));
        return MethodSpec.methodBuilder("getPropertyNames")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(ParameterizedTypeName.get(Set.class, String.class))
                .addStatement("return $T.of($L)", Set.class, args)
                .build();
    }

    // ======================================================================
    // setRelation (fetch side)
    // ======================================================================

    private MethodSpec generateSetRelationMethod(TypeElement entityType) {
        List<RelationshipField> relFields = model.relationships();

        MethodSpec.Builder b = MethodSpec.methodBuilder("setRelation")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .addParameter(TypeName.get(entityType.asType()), "entity")
                .addParameter(String.class, "relationType")
                .addParameter(Object.class, "relatedEntity");

        if (relFields.isEmpty()) {
            b.addStatement("// no relations");
            return b.build();
        }

        // Group by relationship type: multiple fields may share the same type but point to
        // different target node types (issue #60). Within such a group we dispatch on the runtime
        // type of relatedEntity via instanceof (no reflection).
        Map<String, List<RelationshipField>> byType = new java.util.LinkedHashMap<>();
        for (RelationshipField field : relFields) {
            byType.computeIfAbsent(field.type(), k -> new java.util.ArrayList<>()).add(field);
        }

        b.beginControlFlow("switch (relationType)");
        for (Map.Entry<String, List<RelationshipField>> entry : byType.entrySet()) {
            List<RelationshipField> fields = entry.getValue();
            b.beginControlFlow("case $S ->", entry.getKey());

            if (fields.size() == 1) {
                RelationshipField field = fields.get(0);
                emitRelationAssignment(b, field, CodeBlock.of("($T) relatedEntity", field.targetClass()));
            } else {
                boolean firstBranch = true;
                java.util.Set<ClassName> seen = new java.util.HashSet<>();
                for (RelationshipField field : fields) {
                    ClassName targetClass = field.targetClass();
                    if (!seen.add(targetClass)) {
                        continue; // same type and target class: the first field wins
                    }
                    if (firstBranch) {
                        b.beginControlFlow("if (relatedEntity instanceof $T related)", targetClass);
                        firstBranch = false;
                    } else {
                        b.nextControlFlow("else if (relatedEntity instanceof $T related)", targetClass);
                    }
                    emitRelationAssignment(b, field, CodeBlock.of("related"));
                }
                b.endControlFlow();
            }

            b.addStatement("break");
            b.endControlFlow();
        }
        b.beginControlFlow("default ->").addStatement("break").endControlFlow();
        b.endControlFlow();

        return b.build();
    }

    /**
     * Emits the assignment of a related entity to its field, handling both collection and
     * single-valued relationships. {@code relatedExpr} already evaluates to the correct target type.
     */
    private void emitRelationAssignment(MethodSpec.Builder b, RelationshipField rel, CodeBlock relatedExpr) {
        String setter = MapperUtil.resolveSetterName(rel.field());
        String getter = MapperUtil.resolveGetterName(rel.field());

        if (rel.isCollection() && rel.wildcard()) {
            // A collection of "? extends X" accepts no add(): copy it into a new collection.
            b.addStatement("$T<$T> _items = entity.$L() == null ? new $T<>() : new $T<>(entity.$L())",
                    rel.kind().implementation(), rel.targetClass(), getter,
                    rel.kind().implementation(), rel.kind().implementation(), getter)
                    .addStatement("_items.add($L)", relatedExpr)
                    .addStatement("entity.$L(_items)", setter);
        } else if (rel.isCollection()) {
            b.beginControlFlow("if (entity.$L() == null)", getter)
                    .addStatement("entity.$L(new $T<>())", setter, rel.kind().implementation())
                    .endControlFlow()
                    .addStatement("entity.$L().add($L)", getter, relatedExpr);
        } else {
            b.addStatement("entity.$L($L)", setter, relatedExpr);
        }
    }

    private MethodSpec generateRegisterSelfMethod(TypeElement entityType) {
        return MethodSpec.methodBuilder("registerSelf")
                .addAnnotation(ClassName.get("jakarta.annotation", "PostConstruct"))
                .addStatement("registry.registerSelf($T.class, this)", TypeName.get(entityType.asType()))
                .build();
    }

    // ======================================================================
    // applyPostLoadConverters()
    // ======================================================================

    private MethodSpec generateApplyPostLoadConvertersMethod(TypeElement entityType, ProcessingEnvironment env) {
        MethodSpec.Builder b = MethodSpec.methodBuilder("applyPostLoadConverters")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .addParameter(TypeName.get(entityType.asType()), "entity");

        boolean hasPostLoadConverters = false;

        for (VariableElement field : model.fields()) {
            if (!shouldIncludeField(field, env))
                continue;

            Optional<TypeHandler> handler = TypeHandlerRegistry.findHandler(field, env.getTypeUtils(), env.getElementUtils());

            if (handler.isPresent()) {
                CodeBlock postLoadCode = handler.get().generatePostLoadConverterCode(field, "entity");
                if (postLoadCode != null) {
                    b.addCode(postLoadCode);
                    hasPostLoadConverters = true;
                }
            }
        }

        if (hasPostLoadConverters) {
            // Release the staged raw values for this entity so the singleton mapper does not
            // retain entity references indefinitely.
            b.addStatement("_rawValuesByEntity.remove(entity)");
        }

        // Only return the method if there are context-aware converters
        return hasPostLoadConverters ? b.build() : null;
    }

    // ======================================================================
    // Helpers
    // ======================================================================

    private boolean hasContextAwareConverters(TypeElement entityType, ProcessingEnvironment processingEnv) {
        for (VariableElement field : model.fields()) {
            if (field.getAnnotation(Convert.class) != null && shouldIncludeField(field, processingEnv)) {
                Optional<TypeHandler> handler = TypeHandlerRegistry.findHandler(field,
                        processingEnv.getTypeUtils(), processingEnv.getElementUtils());
                if (handler.isPresent()
                        && handler.get() instanceof de.prgrm.quarkus.neo4j.ogm.processor.types.ConverterTypeHandler) {
                    de.prgrm.quarkus.neo4j.ogm.processor.types.ConverterTypeHandler converterHandler = (de.prgrm.quarkus.neo4j.ogm.processor.types.ConverterTypeHandler) handler
                            .get();
                    if (converterHandler.generatePostLoadConverterCode(field, "entity") != null) {
                        return true; // Found at least one context-aware converter
                    }
                }
            }
        }
        return false;
    }

    /**
     * True for fields stored as node properties: see {@link EntityModel#isPropertyCandidate}; relationship,
     * {@code @Transient}, {@code transient} and static fields are never included, and the type must have a
     * handler.
     */
    private boolean shouldIncludeField(VariableElement field, ProcessingEnvironment env) {
        return model.isPropertyCandidate(field)
                && TypeHandlerRegistry.findHandler(
                        field,
                        env.getTypeUtils(),
                        env.getElementUtils()).isPresent();
    }
}
