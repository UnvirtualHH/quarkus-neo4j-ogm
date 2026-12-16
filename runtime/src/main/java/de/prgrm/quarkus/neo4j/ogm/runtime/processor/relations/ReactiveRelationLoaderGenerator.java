package de.prgrm.quarkus.neo4j.ogm.runtime.processor.relations;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;

import com.palantir.javapoet.*;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.ReactiveRelationLoader;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Relationship;
import de.prgrm.quarkus.neo4j.ogm.runtime.processor.util.MapperUtil;

public class ReactiveRelationLoaderGenerator extends AbstractRelationLoaderGenerator {
    @Override
    public void generateRelationLoader(
            String packageName,
            TypeElement entityType,
            String loaderClassName,
            ProcessingEnvironment processingEnv) {
        Types types = processingEnv.getTypeUtils();
        TypeMirror listType = processingEnv.getElementUtils()
                .getTypeElement("java.util.List").asType();

        TypeSpec.Builder classBuilder = buildReactiveClassBase(loaderClassName, entityType.getQualifiedName().toString());

        classBuilder.addMethod(buildReactiveLoaderWithDepth(
                entityType,
                entityType.getQualifiedName().toString(),
                types,
                listType,
                processingEnv).build());

        classBuilder.addMethod(buildReactiveRecursiveLoader().build());

        try {
            JavaFile.builder(packageName, classBuilder.build())
                    .build()
                    .writeTo(processingEnv.getFiler());
            processingEnv.getMessager().printMessage(Diagnostic.Kind.NOTE,
                    "Generated reactive relation loader: " + packageName + "." + loaderClassName);
        } catch (IOException e) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "Failed to generate reactive relation loader: " + e.getMessage());
        }
    }

    private TypeSpec.Builder buildReactiveClassBase(String loaderClassName, String qualifiedName) {
        ClassName reactiveRegistryClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "ReactiveRepositoryRegistry");
        ClassName relationVisitorClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "ReactiveRelationVisitor");

        return TypeSpec.classBuilder(loaderClassName)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addAnnotation(ClassName.get("jakarta.enterprise.context", "ApplicationScoped"))
                .addSuperinterface(ParameterizedTypeName.get(
                        ClassName.get(ReactiveRelationLoader.class), ClassName.bestGuess(qualifiedName)))
                .addField(reactiveRegistryClass, "reactiveRegistry", Modifier.PRIVATE, Modifier.FINAL)
                .addField(relationVisitorClass, "relationVisitor", Modifier.PRIVATE, Modifier.FINAL)
                .addMethod(MethodSpec.constructorBuilder()
                        .addAnnotation(ClassName.get("jakarta.inject", "Inject"))
                        .addModifiers(Modifier.PUBLIC)
                        .addParameter(reactiveRegistryClass, "reactiveRegistry")
                        .addParameter(relationVisitorClass, "relationVisitor")
                        .addStatement("this.reactiveRegistry = reactiveRegistry")
                        .addStatement("this.relationVisitor = relationVisitor")
                        .build())
                .addMethod(MethodSpec.methodBuilder("getNodeId")
                        .addModifiers(Modifier.PRIVATE)
                        .returns(Object.class)
                        .addParameter(ClassName.bestGuess(qualifiedName), "entity")
                        .addStatement(
                                "return reactiveRegistry.getReactiveRepository($T.class).getEntityMapper().getNodeId(entity)",
                                ClassName.bestGuess(qualifiedName))
                        .build());
    }

    private MethodSpec.Builder buildReactiveLoaderWithDepth(TypeElement entityType, String qualifiedName,
            Types types, TypeMirror listType, ProcessingEnvironment env) {
        String sourceLabel = resolveLabel(entityType);
        String sourceIdProperty = resolveIdProperty(entityType);

        ClassName visitorContextClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "ReactiveRelationVisitor.VisitorContext");

        MethodSpec.Builder builder = MethodSpec.methodBuilder("loadRelations")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(ParameterizedTypeName.get(ClassName.get("io.smallrye.mutiny", "Uni"),
                        ClassName.bestGuess(qualifiedName)))
                .addParameter(ClassName.bestGuess(qualifiedName), "entity")
                .addParameter(int.class, "currentDepth")
                .addParameter(visitorContextClass, "ctx")
                .addStatement("Object id = getNodeId(entity)")
                .beginControlFlow("if (id == null)")
                .addStatement("return $T.createFrom().item(entity)", ClassName.get("io.smallrye.mutiny", "Uni"))
                .endControlFlow();

        builder.addCode("return relationVisitor.shouldVisit(entity, currentDepth, ctx)"
                + ".flatMap(shouldVisit -> {"
                + " if (!shouldVisit) return $T.createFrom().item(entity);"
                + " return relationVisitor.markVisited(entity, ctx)"
                + "   .flatMap(ignore -> {\n", ClassName.get("io.smallrye.mutiny", "Uni"));

        builder.addCode(buildReactiveFieldLoadBody(entityType, qualifiedName, types, listType, sourceLabel,
                sourceIdProperty, env));

        builder.addCode("\n  });\n});\n");

        return builder;
    }

    private CodeBlock buildReactiveFieldLoadBody(TypeElement entityType, String qualifiedName,
            Types types, TypeMirror listType, String sourceLabel, String sourceIdProperty, ProcessingEnvironment env) {
        List<VariableElement> relationFields = new ArrayList<>();
        for (VariableElement field : ElementFilter.fieldsIn(entityType.getEnclosedElements())) {
            Relationship rel = field.getAnnotation(Relationship.class);
            if (rel != null && shouldFetchRelationship(rel)) {
                relationFields.add(field);
            }
        }

        CodeBlock.Builder block = CodeBlock.builder();

        if (relationFields.isEmpty()) {
            block.addStatement("return $T.createFrom().item(entity)", ClassName.get("io.smallrye.mutiny", "Uni"));
            return block.build();
        }

        List<String> uniVars = new ArrayList<>();
        int idx = 1;

        for (VariableElement field : relationFields) {
            final String fieldType = MapperUtil.stripAnnotations(field.asType().toString());
            final boolean isList = types.isAssignable(field.asType(), types.erasure(listType));
            final String relatedType = isList
                    ? fieldType.substring(fieldType.indexOf('<') + 1, fieldType.lastIndexOf('>'))
                    : fieldType;
            final Relationship relAnn = field.getAnnotation(Relationship.class);
            final String query = buildQuery(sourceLabel, sourceIdProperty, relAnn.direction(), relAnn.type(),
                    resolveLabel(relatedType, env));

            final String uniVar = "u" + (idx++);
            uniVars.add(uniVar);

            if (isList) {
                block.addStatement(
                        "$T $L = relationVisitor.shouldLoadRelationship(currentDepth, $L, ctx)"
                                + ".flatMap(shouldLoad -> shouldLoad"
                                + " ? reactiveRegistry.getReactiveRepository($T.class).queryWithoutRelations($S, $T.of($S, id))"
                                + "     .onItem().transformToUniAndConcatenate(item -> loadRelationRecursively(item, currentDepth + 1, ctx).map(loaded -> ($T) loaded))"
                                + "     .collect().asList()"
                                + " : $T.createFrom().<$T<$T>>nullItem())",
                        ParameterizedTypeName.get(ClassName.get("io.smallrye.mutiny", "Uni"),
                                ParameterizedTypeName.get(ClassName.get(List.class), ClassName.bestGuess(relatedType))),
                        uniVar,
                        relAnn.maxDepth(),
                        ClassName.bestGuess(relatedType),
                        query,
                        ClassName.get(Map.class), "id",
                        ClassName.bestGuess(relatedType),
                        ClassName.get("io.smallrye.mutiny", "Uni"),
                        ClassName.get(List.class),
                        ClassName.bestGuess(relatedType));
            } else {
                block.addStatement(
                        "$T $L = relationVisitor.shouldLoadRelationship(currentDepth, $L, ctx)"
                                + ".flatMap(shouldLoad -> {"
                                + " if (!shouldLoad) return $T.createFrom().nullItem();"
                                + " return reactiveRegistry.getReactiveRepository($T.class).queryWithoutRelations($S, $T.of($S, id)).toUni()"
                                + "   .flatMap(item -> item != null"
                                + "       ? loadRelationRecursively(item, currentDepth + 1, ctx).map(loaded -> ($T) loaded)"
                                + "       : $T.createFrom().nullItem());"
                                + " })",
                        ParameterizedTypeName.get(ClassName.get("io.smallrye.mutiny", "Uni"),
                                ClassName.bestGuess(relatedType)),
                        uniVar,
                        relAnn.maxDepth(),
                        ClassName.get("io.smallrye.mutiny", "Uni"),
                        ClassName.bestGuess(relatedType),
                        query,
                        ClassName.get(Map.class), "id",
                        ClassName.bestGuess(relatedType),
                        ClassName.get("io.smallrye.mutiny", "Uni"));
            }
        }

        if (uniVars.size() == 1) {
            String u = uniVars.getFirst();
            VariableElement field = relationFields.getFirst();
            String setter = resolveSetterName(field);
            block.addStatement("return $L.map(result -> { if (result != null) entity.$L(result); return entity; })", u, setter);
        } else {
            block.add("return $T.combine().all().unis(", ClassName.get("io.smallrye.mutiny", "Uni"));
            block.add(String.join(", ", uniVars));
            block.add(").asTuple().map(tuple -> {\n");
            int i = 1;
            for (VariableElement field : relationFields) {
                String setter = resolveSetterName(field);
                block.addStatement("  if (tuple.getItem$L() != null) entity.$L(tuple.getItem$L())", i, setter, i);
                i++;
            }
            block.addStatement("  return entity");
            block.add("});");
        }

        return block.build();
    }

    /**
     * Loads the relations of a related entity through its own generated loader (which performs the
     * visit/depth checks itself) and applies its post-load converters afterwards.
     */
    private MethodSpec.Builder buildReactiveRecursiveLoader() {
        ClassName visitorContextClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "ReactiveRelationVisitor.VisitorContext");
        ClassName uni = ClassName.get("io.smallrye.mutiny", "Uni");
        TypeName repositoryType = ParameterizedTypeName.get(
                ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository", "ReactiveRepository"),
                ClassName.get(Object.class));
        TypeName loaderType = ParameterizedTypeName.get(
                ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.mapping", "ReactiveRelationLoader"),
                ClassName.get(Object.class));

        return MethodSpec.methodBuilder("loadRelationRecursively")
                .addModifiers(Modifier.PRIVATE)
                .addAnnotation(AnnotationSpec.builder(SuppressWarnings.class)
                        .addMember("value", "$S", "unchecked")
                        .build())
                .returns(ParameterizedTypeName.get(uni, ClassName.get(Object.class)))
                .addParameter(Object.class, "entity")
                .addParameter(int.class, "depth")
                .addParameter(visitorContextClass, "ctx")
                .addStatement("if (entity == null) return $T.createFrom().nullItem()", uni)
                .addStatement("$T repository = ($T) reactiveRegistry.getReactiveRepository(entity.getClass())",
                        repositoryType, repositoryType)
                .addStatement("if (repository == null) return $T.createFrom().item(entity)", uni)
                .addStatement("$T loader = ($T) repository.getRelationLoader()", loaderType, loaderType)
                .addStatement(
                        "$T<Object> loaded = (loader != null) ? loader.loadRelations(entity, depth, ctx) : $T.createFrom().item(entity)",
                        uni, uni)
                .addStatement("return loaded.invoke(e -> repository.getEntityMapper().applyPostLoadConverters(e))");
    }
}