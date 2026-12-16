package de.prgrm.quarkus.neo4j.ogm.runtime.processor.relations;

import java.io.IOException;
import java.util.ArrayList;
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

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.RelationLoader;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Relationship;
import de.prgrm.quarkus.neo4j.ogm.runtime.processor.util.MapperUtil;

public class ImperativeRelationLoaderGenerator extends AbstractRelationLoaderGenerator {

    @Override
    public void generateRelationLoader(
            String packageName,
            TypeElement entityType,
            String loaderClassName,
            ProcessingEnvironment processingEnv) {

        boolean hasRelationships = ElementFilter.fieldsIn(entityType.getEnclosedElements()).stream()
                .anyMatch(f -> f.getAnnotation(Relationship.class) != null
                        && shouldFetchRelationship(f.getAnnotation(Relationship.class)));

        Types types = processingEnv.getTypeUtils();
        TypeMirror listType = processingEnv.getElementUtils()
                .getTypeElement("java.util.List").asType();

        TypeSpec.Builder classBuilder = buildImperativeClassBase(loaderClassName, entityType.getQualifiedName().toString());

        classBuilder.addMethod(buildImperativeLoaderWithDepth(
                entityType,
                entityType.getQualifiedName().toString(),
                types,
                listType,
                processingEnv).build());

        classBuilder.addMethod(buildImperativeRecursiveLoader().build());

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

    private TypeSpec.Builder buildImperativeClassBase(String loaderClassName, String qualifiedName) {
        ClassName repositoryRegistryClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "RepositoryRegistry");
        ClassName relationVisitorClass = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository",
                "RelationVisitor");

        return TypeSpec.classBuilder(loaderClassName)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addAnnotation(ClassName.get("jakarta.enterprise.context", "ApplicationScoped"))
                .addSuperinterface(ParameterizedTypeName.get(
                        ClassName.get(RelationLoader.class), ClassName.bestGuess(qualifiedName)))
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
                        .addParameter(ClassName.bestGuess(qualifiedName), "entity")
                        .addStatement("return registry.getRepository($T.class).getEntityMapper().getNodeId(entity)",
                                ClassName.bestGuess(qualifiedName))
                        .build());
    }

    private MethodSpec.Builder buildImperativeLoaderWithDepth(TypeElement entityType, String qualifiedName,
            Types types, TypeMirror listType, ProcessingEnvironment env) {
        String sourceLabel = resolveLabel(entityType);
        String sourceIdProperty = resolveIdProperty(entityType);

        MethodSpec.Builder builder = MethodSpec.methodBuilder("loadRelations")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(void.class)
                .addParameter(ClassName.bestGuess(qualifiedName), "entity")
                .addParameter(int.class, "currentDepth")
                .addStatement("Object id = getNodeId(entity)")
                .beginControlFlow("if (id == null)")
                .addStatement("return")
                .endControlFlow()
                .beginControlFlow("if (!relationVisitor.shouldVisit(entity, currentDepth))")
                .addStatement("return")
                .endControlFlow()
                .addStatement("relationVisitor.markVisited(entity)");

        for (VariableElement field : ElementFilter.fieldsIn(entityType.getEnclosedElements())) {
            Relationship rel = field.getAnnotation(Relationship.class);
            if (rel == null || !shouldFetchRelationship(rel))
                continue;

            String fieldName = field.getSimpleName().toString();
            String setter = resolveSetterName(field);
            String fieldType = MapperUtil.stripAnnotations(field.asType().toString());
            boolean isList = types.isAssignable(field.asType(), types.erasure(listType));
            String relatedType = isList
                    ? fieldType.substring(fieldType.indexOf('<') + 1, fieldType.lastIndexOf('>'))
                    : fieldType;

            String query = buildQuery(sourceLabel, sourceIdProperty, rel.direction(), rel.type(),
                    resolveLabel(relatedType, env));

            // Beyond the depth limit the field is left untouched (null). It must not be set to an empty
            // collection: on a later update a non-null collection is treated as "managed" and would
            // detach every existing edge of that relationship.
            builder.addComment("Loading relation $L (max depth: $L)", fieldName, rel.maxDepth());
            builder.beginControlFlow("if (relationVisitor.shouldLoadRelationship(currentDepth, $L))", rel.maxDepth());
            builder.addStatement("var results = registry.getRepository($T.class).queryWithoutRelations($S, $T.of($S, id))",
                    ClassName.bestGuess(relatedType), query, Map.class, "id");

            if (isList) {
                builder.addStatement("entity.$L(new $T<>(results))", setter, ArrayList.class);
                builder.beginControlFlow("for (var item : results)");
                builder.addStatement("loadRelationRecursively(item, currentDepth + 1)");
                builder.endControlFlow();
            } else {
                builder.addStatement("var result = results.isEmpty() ? null : results.get(0)");
                builder.addStatement("entity.$L(result)", setter);
                builder.beginControlFlow("if (result != null)");
                builder.addStatement("loadRelationRecursively(result, currentDepth + 1)");
                builder.endControlFlow();
            }
            builder.endControlFlow();
        }

        return builder;
    }

    /**
     * Loads the relations of a related entity through its own generated loader (which performs the
     * visit/depth checks itself) and applies its post-load converters afterwards.
     */
    private MethodSpec.Builder buildImperativeRecursiveLoader() {
        TypeName repositoryType = ParameterizedTypeName.get(
                ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.repository", "Repository"),
                ClassName.get(Object.class));
        TypeName loaderType = ParameterizedTypeName.get(
                ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.mapping", "RelationLoader"),
                ClassName.get(Object.class));
        TypeName classOfObject = ParameterizedTypeName.get(ClassName.get(Class.class), ClassName.get(Object.class));

        return MethodSpec.methodBuilder("loadRelationRecursively")
                .addModifiers(Modifier.PRIVATE)
                .addAnnotation(AnnotationSpec.builder(SuppressWarnings.class)
                        .addMember("value", "$S", "unchecked")
                        .build())
                .returns(void.class)
                .addParameter(Object.class, "entity")
                .addParameter(int.class, "depth")
                .beginControlFlow("if (entity == null)")
                .addStatement("return")
                .endControlFlow()
                .addStatement("$T type = ($T) entity.getClass()", classOfObject, classOfObject)
                .beginControlFlow("if (!registry.isRegistered(type))")
                .addStatement("return")
                .endControlFlow()
                .addStatement("$T repository = ($T) registry.getRepository(type)", repositoryType, repositoryType)
                .addStatement("$T loader = ($T) repository.getRelationLoader()", loaderType, loaderType)
                .beginControlFlow("if (loader != null)")
                .addStatement("loader.loadRelations(entity, depth)")
                .endControlFlow()
                .addStatement("repository.getEntityMapper().applyPostLoadConverters(entity)");
    }
}
