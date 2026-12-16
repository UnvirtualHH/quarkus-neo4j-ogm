package de.prgrm.quarkus.neo4j.ogm.runtime.processor;

import java.util.HashSet;
import java.util.Set;

import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;

import com.google.auto.service.AutoService;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity;

@AutoService(Processor.class)
@SupportedAnnotationTypes("de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity")
public class EntityMapperProcessor extends AbstractProcessor {

    private MapperGenerator mapperGenerator;
    private final RepositoryGenerator repositoryGenerator = new RepositoryGenerator();
    private final ReactiveRepositoryGenerator reactiveRepositoryGenerator = new ReactiveRepositoryGenerator();
    private final RelationLoaderGenerator relationLoaderGenerator = new RelationLoaderGenerator();

    private final Set<String> generatedClasses = new HashSet<>();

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

        for (Element element : roundEnv
                .getElementsAnnotatedWith(NodeEntity.class)) {
            if (element.getKind() != ElementKind.CLASS)
                continue;

            TypeElement entityType = (TypeElement) element;
            String packageName = processingEnv.getElementUtils().getPackageOf(entityType).getQualifiedName().toString();
            String entityName = entityType.getSimpleName().toString();
            String label = entityName;

            NodeEntity nodeEntity = entityType.getAnnotation(NodeEntity.class);
            if (nodeEntity != null && !nodeEntity.label().isEmpty()) {
                label = nodeEntity.label();
            }

            // Mapper
            String mapperClassName = entityName + "Mapper";
            String mapperFQN = packageName + "." + mapperClassName;

            mapperGenerator = new MapperGenerator(nodeEntity.fieldMappingStrategy());

            if (generatedClasses.add(mapperFQN)) {
                mapperGenerator.generateMapper(packageName, entityType, mapperClassName, processingEnv);
            }

            // Repositories
            GenerateRepository genRepo = entityType.getAnnotation(GenerateRepository.class);
            GenerateRepository.RepositoryType repoType = (genRepo == null)
                    ? GenerateRepository.RepositoryType.BOTH
                    : genRepo.value();

            if (repoType == GenerateRepository.RepositoryType.BLOCKING || repoType == GenerateRepository.RepositoryType.BOTH) {
                String repoClassName = entityName + "BaseRepository";
                String repoFQN = packageName + "." + repoClassName;
                if (generatedClasses.add(repoFQN)) {
                    repositoryGenerator.generateRepository(packageName, entityType, repoClassName, mapperClassName, label,
                            processingEnv);
                }
            }

            if (repoType == GenerateRepository.RepositoryType.REACTIVE || repoType == GenerateRepository.RepositoryType.BOTH) {
                String reactiveClassName = entityName + "BaseReactiveRepository";
                String reactiveFQN = packageName + "." + reactiveClassName;
                if (generatedClasses.add(reactiveFQN)) {
                    reactiveRepositoryGenerator.generateReactiveRepository(packageName, entityType, reactiveClassName,
                            mapperClassName, label, processingEnv);
                }
            }

            // Generate RelationLoader for the entity if it has relationships
            String loaderClassName = repoType == GenerateRepository.RepositoryType.REACTIVE
                    ? entityName + "ReactiveRelationLoader"
                    : entityName + "RelationLoader";
            String loaderFQN = packageName + "." + loaderClassName;
            if (generatedClasses.add(loaderFQN)) {
                if (repoType == GenerateRepository.RepositoryType.BOTH) {
                    // Generate both imperative and reactive loaders
                    relationLoaderGenerator.generateRelationLoader(packageName, entityType, entityName + "RelationLoader",
                            processingEnv,
                            GenerateRepository.RepositoryType.BLOCKING);
                    relationLoaderGenerator.generateRelationLoader(packageName, entityType,
                            entityName + "ReactiveRelationLoader", processingEnv,
                            GenerateRepository.RepositoryType.REACTIVE);
                } else {
                    relationLoaderGenerator.generateRelationLoader(packageName, entityType, loaderClassName, processingEnv,
                            repoType);
                }
            }
        }

        return true;
    }
}
