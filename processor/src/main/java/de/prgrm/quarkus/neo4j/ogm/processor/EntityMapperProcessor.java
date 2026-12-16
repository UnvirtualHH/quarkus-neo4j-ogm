package de.prgrm.quarkus.neo4j.ogm.processor;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;

import com.google.auto.service.AutoService;

import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity;

@AutoService(Processor.class)
@SupportedAnnotationTypes("de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity")
public class EntityMapperProcessor extends AbstractProcessor {

    private final RepositoryGenerator repositoryGenerator = new RepositoryGenerator();
    private final ReactiveRepositoryGenerator reactiveRepositoryGenerator = new ReactiveRepositoryGenerator();
    private final RelationLoaderGenerator relationLoaderGenerator = new RelationLoaderGenerator();

    /** Generated class name (fully qualified) to the entity it was generated for. */
    private final Map<String, String> generatedClasses = new HashMap<>();

    /**
     * Supports whatever source level the compiling JDK supports, so the processor works on Java 21
     * and on newer JDKs without a "supported source version" warning.
     */
    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (roundEnv.processingOver()) {
            return false;
        }

        for (Element element : roundEnv.getElementsAnnotatedWith(NodeEntity.class)) {
            try {
                processEntity(element);
            } catch (RuntimeException e) {
                // Never let the processor crash the compiler: report it on the entity instead.
                StringWriter trace = new StringWriter();
                e.printStackTrace(new PrintWriter(trace));
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                        "Internal error of the Neo4j OGM processor while processing " + element.getSimpleName()
                                + ": " + e + "\n" + trace,
                        element);
            } finally {
                MapperUtil.enterEntity(processingEnv, null);
            }
        }

        return true;
    }

    private void processEntity(Element element) {
        EntityValidator validator = new EntityValidator(processingEnv);
        if (!validator.validateType(element)) {
            return;
        }

        TypeElement entityType = (TypeElement) element;
        MapperUtil.enterEntity(processingEnv, entityType);
        EntityModel model = EntityModel.of(entityType, processingEnv);

        String packageName = processingEnv.getElementUtils().getPackageOf(entityType).getQualifiedName().toString();
        String entityName = entityType.getSimpleName().toString();
        String entityFqn = entityType.getQualifiedName().toString();
        String label = model.label();

        String mapperClassName = entityName + "Mapper";
        String mapperFQN = packageName + "." + mapperClassName;
        String owner = generatedClasses.get(mapperFQN);
        if (owner != null && !owner.equals(entityFqn)) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "The generated classes of " + entityFqn + " (" + mapperFQN + ", ...) clash with those of " + owner
                            + ": entities in one package need distinct simple names",
                    entityType);
            return;
        }

        if (!validator.validateEntity(model)) {
            return;
        }
        if (owner != null) {
            return; // already generated in an earlier round
        }
        generatedClasses.put(mapperFQN, entityFqn);

        new MapperGenerator(model.strategy()).generateMapper(packageName, entityType, mapperClassName, processingEnv);

        GenerateRepository.RepositoryType repoType = model.repositoryType();
        if (repoType == GenerateRepository.RepositoryType.BLOCKING || repoType == GenerateRepository.RepositoryType.BOTH) {
            repositoryGenerator.generateRepository(packageName, entityType, entityName + "BaseRepository",
                    mapperClassName, label, processingEnv);
        }
        if (repoType == GenerateRepository.RepositoryType.REACTIVE || repoType == GenerateRepository.RepositoryType.BOTH) {
            reactiveRepositoryGenerator.generateReactiveRepository(packageName, entityType,
                    entityName + "BaseReactiveRepository", mapperClassName, label, processingEnv);
        }

        String loaderClassName = repoType == GenerateRepository.RepositoryType.REACTIVE
                ? entityName + "ReactiveRelationLoader"
                : entityName + "RelationLoader";
        relationLoaderGenerator.generateRelationLoader(packageName, entityType, loaderClassName, processingEnv,
                repoType);
    }
}
