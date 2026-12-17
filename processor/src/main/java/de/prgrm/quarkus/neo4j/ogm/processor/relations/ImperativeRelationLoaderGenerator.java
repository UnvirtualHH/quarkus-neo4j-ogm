package de.prgrm.quarkus.neo4j.ogm.processor.relations;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;

import com.palantir.javapoet.*;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationLoader;

/**
 * Generates the blocking relation loader of an entity. The loader works on a batch of entities: one
 * query per relationship field and traversal level, run in the transaction of the calling operation.
 */
public class ImperativeRelationLoaderGenerator extends AbstractRelationLoaderGenerator {

    private static final ClassName QUERY_RUNNER = ClassName.get("org.neo4j.driver", "SimpleQueryRunner");

    @Override
    public void generateRelationLoader(
            String packageName,
            TypeElement entityType,
            String loaderClassName,
            ProcessingEnvironment processingEnv) {

        ClassName entity = ClassName.get(entityType);

        TypeSpec.Builder classBuilder = buildClassBase(loaderClassName, entity);
        List<RelationField> fields = relationFields(entityType, processingEnv);
        classBuilder.addMethod(buildLoader(entity, fields));
        addTreeMethods(classBuilder, entity, entityType, fields, "registry.getRepository($T.class)", processingEnv);

        try {
            JavaFile.builder(packageName, classBuilder.build())
                    .build()
                    .writeTo(processingEnv.getFiler());
            processingEnv.getMessager().printMessage(Diagnostic.Kind.NOTE,
                    "Generated imperative relation loader: " + packageName + "." + loaderClassName);
        } catch (IOException e) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "Failed to generate imperative relation loader: " + e.getMessage());
        }
    }

    private TypeSpec.Builder buildClassBase(String loaderClassName, ClassName entity) {
        ClassName repositoryRegistryClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "RepositoryRegistry");
        ClassName relationVisitorClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "RelationVisitor");

        return TypeSpec.classBuilder(loaderClassName)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addAnnotation(ClassName.get("jakarta.enterprise.context", "ApplicationScoped"))
                .addSuperinterface(ParameterizedTypeName.get(ClassName.get(RelationLoader.class), entity))
                .addField(repositoryRegistryClass, "registry", Modifier.PRIVATE, Modifier.FINAL)
                .addField(relationVisitorClass, "relationVisitor", Modifier.PRIVATE, Modifier.FINAL)
                .addMethod(MethodSpec.constructorBuilder()
                        .addAnnotation(ClassName.get("jakarta.inject", "Inject"))
                        .addModifiers(Modifier.PUBLIC)
                        .addParameter(repositoryRegistryClass, "registry")
                        .addParameter(relationVisitorClass, "relationVisitor")
                        .addStatement("this.registry = registry")
                        .addStatement("this.relationVisitor = relationVisitor")
                        .build())
                .addMethod(MethodSpec.methodBuilder("getNodeId")
                        .addModifiers(Modifier.PRIVATE)
                        .returns(Object.class)
                        .addParameter(entity, "entity")
                        .addStatement("return registry.getRepository($T.class).getEntityMapper().getNodeId(entity)",
                                entity)
                        .build());
    }

    private MethodSpec buildLoader(ClassName entity, List<RelationField> fields) {
        MethodSpec.Builder builder = MethodSpec.methodBuilder("loadRelations")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(void.class)
                .addParameter(ParameterizedTypeName.get(ClassName.get(List.class), entity), "entities")
                .addParameter(int.class, "currentDepth")
                .addParameter(QUERY_RUNNER, "runner");

        if (fields.isEmpty()) {
            return builder.addComment("No fetchable relationships").build();
        }

        builder.addCode(groupEntities(entity, "relationVisitor.shouldVisit(entity, currentDepth)",
                "relationVisitor.markVisited(entity)"));
        builder.beginControlFlow("if (groups.isEmpty())")
                .addStatement("return")
                .endControlFlow()
                .addStatement("$T<Object> ids = new $T<>(groups.keySet())", List.class, ArrayList.class);

        // One query for all fields of this level (UNION ALL), each row tagged with its field index.
        // Beyond the depth limit a field is left untouched (null). It must not be set to an empty
        // collection: on a later update a non-null collection is treated as "managed" and would
        // detach every existing edge of that relationship.
        builder.addStatement("$T<$T> queries = new $T<>()", List.class, RELATION_QUERY, ArrayList.class);
        for (int i = 0; i < fields.size(); i++) {
            RelationField field = fields.get(i);
            builder.addComment("Relation $L (max depth: $L)", field.name(), field.maxDepth())
                    .addStatement("boolean load$L = relationVisitor.shouldLoadRelationship(currentDepth, $L)", i,
                            field.maxDepth())
                    .beginControlFlow("if (load$L)", i)
                    .addStatement("queries.add(new $T($L, $S, registry.getRepository($T.class).getEntityMapper()))",
                            RELATION_QUERY, i, field.query(), field.relatedType())
                    .endControlFlow();
        }
        builder.beginControlFlow("if (queries.isEmpty())")
                .addStatement("return")
                .endControlFlow()
                .addStatement("var all = registry.getRepository($T.class).queryRelated(runner, queries, ids)", entity);
        for (int i = 0; i < fields.size(); i++) {
            RelationField field = fields.get(i);
            builder.beginControlFlow("if (load$L)", i)
                    .addStatement("var repository = registry.getRepository($T.class)", field.relatedType())
                    .addStatement("$T<Object, $T<$T>> related = $T.results(all, $L)", Map.class, List.class,
                            field.relatedType(), RELATION_BATCH, i)
                    .addCode(assignRelated(field))
                    .addStatement("$T.loadNested(repository, next, currentDepth + 1, runner)", RELATION_BATCH)
                    .endControlFlow();
        }

        return builder.build();
    }
}
