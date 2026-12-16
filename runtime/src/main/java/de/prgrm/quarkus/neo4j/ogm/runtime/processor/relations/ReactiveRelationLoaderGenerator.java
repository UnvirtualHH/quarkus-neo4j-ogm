package de.prgrm.quarkus.neo4j.ogm.runtime.processor.relations;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;

import com.palantir.javapoet.*;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.ReactiveRelationLoader;

/**
 * Generates the reactive relation loader of an entity. The loader works on a batch of entities: one
 * query per relationship field and traversal level. Fields are loaded one after the other, so the
 * traversal context is never mutated concurrently.
 */
public class ReactiveRelationLoaderGenerator extends AbstractRelationLoaderGenerator {

    private static final ClassName UNI = ClassName.get("io.smallrye.mutiny", "Uni");
    private static final ClassName VISITOR_CONTEXT = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
            "ReactiveRelationVisitor", "VisitorContext");

    @Override
    public void generateRelationLoader(
            String packageName,
            TypeElement entityType,
            String loaderClassName,
            ProcessingEnvironment processingEnv) {

        ClassName entity = ClassName.bestGuess(entityType.getQualifiedName().toString());

        TypeSpec.Builder classBuilder = buildClassBase(loaderClassName, entity);
        classBuilder.addMethod(buildLoader(entity, relationFields(entityType, processingEnv)));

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

    private TypeSpec.Builder buildClassBase(String loaderClassName, ClassName entity) {
        ClassName reactiveRegistryClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "ReactiveRepositoryRegistry");
        ClassName relationVisitorClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "ReactiveRelationVisitor");

        return TypeSpec.classBuilder(loaderClassName)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addAnnotation(ClassName.get("jakarta.enterprise.context", "ApplicationScoped"))
                .addSuperinterface(ParameterizedTypeName.get(ClassName.get(ReactiveRelationLoader.class), entity))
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
                        .addParameter(entity, "entity")
                        .addStatement(
                                "return reactiveRegistry.getReactiveRepository($T.class).getEntityMapper().getNodeId(entity)",
                                entity)
                        .build());
    }

    private MethodSpec buildLoader(ClassName entity, List<RelationField> fields) {
        TypeName entityList = ParameterizedTypeName.get(ClassName.get(List.class), entity);

        MethodSpec.Builder builder = MethodSpec.methodBuilder("loadRelations")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(ParameterizedTypeName.get(UNI, entityList))
                .addParameter(entityList, "entities")
                .addParameter(int.class, "currentDepth")
                .addParameter(VISITOR_CONTEXT, "ctx");

        if (fields.isEmpty()) {
            return builder.addStatement("return $T.createFrom().item(entities)", UNI).build();
        }

        builder.addCode(groupEntities(entity, "relationVisitor.visit(entity, currentDepth, ctx)", null));
        builder.beginControlFlow("if (groups.isEmpty())")
                .addStatement("return $T.createFrom().item(entities)", UNI)
                .endControlFlow()
                .addStatement("$T<Object> ids = new $T<>(groups.keySet())", List.class, ArrayList.class)
                .addStatement("$T<Void> chain = $T.createFrom().voidItem()", UNI, UNI);

        for (RelationField field : fields) {
            // Beyond the depth limit the field is left untouched (null). It must not be set to an empty
            // collection: on a later update a non-null collection is treated as "managed" and would
            // detach every existing edge of that relationship.
            builder.addComment("Relation $L (max depth: $L)", field.name(), field.maxDepth())
                    .beginControlFlow("if (relationVisitor.allowsRelationship(currentDepth, $L, ctx))",
                            field.maxDepth())
                    .addCode("chain = chain.chain(() -> {\n$>")
                    .addStatement("var repository = reactiveRegistry.getReactiveRepository($T.class)",
                            field.relatedType())
                    .addCode("return repository.queryRelated($S, ids).chain(related -> {\n$>", field.query())
                    .addCode(assignRelated(field))
                    .addStatement("return $T.loadNested(repository, next, currentDepth + 1, ctx)", RELATION_BATCH)
                    .addCode("$<});\n")
                    .addCode("$<});\n")
                    .endControlFlow();
        }

        return builder.addStatement("return chain.replaceWith(entities)").build();
    }
}
