package de.prgrm.quarkus.neo4j.ogm.processor;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;

import de.prgrm.quarkus.neo4j.ogm.processor.types.ConverterTypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil.CollectionKind;
import de.prgrm.quarkus.neo4j.ogm.processor.util.RelationshipField;
import de.prgrm.quarkus.neo4j.ogm.runtime.config.FieldMappingStrategy;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Convert;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.RelationshipMode;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository.RepositoryType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GeneratedValue;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeEntity;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeId;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Queries;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Query;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Relationship;

/**
 * Checks a {@code @NodeEntity} before any code is generated for it. Every problem is reported as a
 * compiler diagnostic anchored on the offending element; an entity with errors is not generated.
 */
final class EntityValidator {

    /** The runtime's {@code CypherIdentifier} rule: labels, types and property names are concatenated into Cypher. */
    static final Pattern CYPHER_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    private static final String REPOSITORY = "de.prgrm.quarkus.neo4j.ogm.runtime.repository.Repository";
    private static final String REACTIVE_REPOSITORY = "de.prgrm.quarkus.neo4j.ogm.runtime.repository.ReactiveRepository";

    private final ProcessingEnvironment env;
    private final Messager messager;
    private final Types types;
    private final Elements elements;
    private boolean valid = true;

    EntityValidator(ProcessingEnvironment env) {
        this.env = env;
        this.messager = env.getMessager();
        this.types = env.getTypeUtils();
        this.elements = env.getElementUtils();
    }

    private void error(Element element, String message) {
        valid = false;
        messager.printMessage(Diagnostic.Kind.ERROR, message, element);
    }

    private void warning(Element element, String message) {
        messager.printMessage(Diagnostic.Kind.WARNING, message, element);
    }

    /**
     * Validates the shape of an annotated element; true if code can be generated for it.
     */
    boolean validateType(Element element) {
        valid = true;
        String what = switch (element.getKind()) {
            case RECORD -> "a record";
            case INTERFACE -> "an interface";
            case ENUM -> "an enum";
            case ANNOTATION_TYPE -> "an annotation type";
            default -> null;
        };
        if (what != null) {
            error(element, "@NodeEntity is not supported on " + what + ": " + element.getSimpleName()
                    + " must be a concrete class with a no-arg constructor and getters/setters");
            return false;
        }
        if (element.getKind() != ElementKind.CLASS) {
            error(element, "@NodeEntity is only supported on classes");
            return false;
        }
        TypeElement type = (TypeElement) element;
        if (type.getModifiers().contains(Modifier.ABSTRACT)) {
            error(type, "@NodeEntity class " + type.getSimpleName()
                    + " must not be abstract: the generated mapper instantiates it. Put shared fields into a superclass without @NodeEntity");
        }
        if (!type.getTypeParameters().isEmpty()) {
            error(type, "@NodeEntity class " + type.getSimpleName() + " must not be generic");
        }
        if (type.getNestingKind() == NestingKind.MEMBER && !type.getModifiers().contains(Modifier.STATIC)) {
            error(type, "@NodeEntity class " + type.getSimpleName() + " must be a top-level or static nested class");
        }
        if (type.getNestingKind() == NestingKind.LOCAL || type.getNestingKind() == NestingKind.ANONYMOUS) {
            error(type, "@NodeEntity class must be a top-level or static nested class");
        }
        if (type.getModifiers().contains(Modifier.PRIVATE)) {
            error(type, "@NodeEntity class " + type.getSimpleName() + " must not be private");
        }
        if (valid && !hasAccessibleNoArgConstructor(type)) {
            error(type, "@NodeEntity class " + type.getSimpleName()
                    + " needs a non-private no-arg constructor: the generated mapper instantiates it");
        }
        return valid;
    }

    private boolean hasAccessibleNoArgConstructor(TypeElement type) {
        for (ExecutableElement c : ElementFilter.constructorsIn(type.getEnclosedElements())) {
            if (c.getParameters().isEmpty() && !c.getModifiers().contains(Modifier.PRIVATE)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Validates fields, relationships and queries of an entity whose shape is valid.
     */
    boolean validateEntity(EntityModel model) {
        valid = true;
        TypeElement type = model.type();

        String label = model.label();
        if (!CYPHER_IDENTIFIER.matcher(label).matches()) {
            error(type, "Invalid label '" + label + "' of " + type.getSimpleName()
                    + ": labels are used in Cypher and must match " + CYPHER_IDENTIFIER.pattern());
        }

        boolean checkAccessors = !usesLombok(type, model);

        validateId(model);
        validateProperties(model, checkAccessors);
        validateRelationships(model, checkAccessors);
        validateQueries(model);
        return valid;
    }

    private void validateId(EntityModel model) {
        List<VariableElement> ids = model.fields().stream().filter(f -> f.getAnnotation(NodeId.class) != null).toList();
        if (ids.isEmpty()) {
            error(model.type(), "@NodeEntity class " + model.type().getSimpleName()
                    + " has no @NodeId field (declared in the class or one of its superclasses)");
        }
        for (int i = 1; i < ids.size(); i++) {
            error(ids.get(i), "More than one @NodeId field in " + model.type().getSimpleName() + ": '"
                    + ids.get(0).getSimpleName() + "' and '" + ids.get(i).getSimpleName() + "'");
        }
        for (VariableElement field : model.fields()) {
            GeneratedValue generated = field.getAnnotation(GeneratedValue.class);
            if (generated == null) {
                continue;
            }
            TypeMirror type = MapperUtil.typeOf(field);
            if (type.getKind().isPrimitive()) {
                error(field, "@GeneratedValue is not supported on primitive field '" + field.getSimpleName()
                        + "': only UUID values can be generated");
            } else if (!MapperUtil.isOfType(type, "java.util.UUID", types, elements)) {
                error(field, "@GeneratedValue is not supported on field '" + field.getSimpleName() + "' of type "
                        + MapperUtil.displayName(type) + ": only UUID values can be generated");
            } else if (generated.strategy() != GeneratedValue.Strategy.UUID) {
                error(field, "@GeneratedValue(strategy = " + generated.strategy()
                        + ") is not supported: only Strategy.UUID is implemented");
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        VariableElement id = ids.get(0);
        if (id.getAnnotation(Convert.class) != null) {
            error(id, "@Convert is not supported on the @NodeId field '" + id.getSimpleName()
                    + "': ids are stored as they are");
        }
        if (id.getAnnotation(Relationship.class) != null) {
            error(id, "The @NodeId field '" + id.getSimpleName() + "' cannot be a @Relationship");
        }
    }

    private void validateProperties(EntityModel model, boolean checkAccessors) {
        Map<String, VariableElement> byProperty = new HashMap<>();
        for (VariableElement field : model.fields()) {
            if (field.getAnnotation(Relationship.class) != null) {
                continue;
            }
            boolean isId = field.getAnnotation(NodeId.class) != null;
            if (!model.isPropertyCandidate(field)) {
                if (isId) {
                    error(field, "The @NodeId field '" + field.getSimpleName() + "' must not be transient");
                }
                continue;
            }
            TypeMirror type = MapperUtil.typeOf(field);
            String typeName = MapperUtil.displayName(type);

            if (field.getAnnotation(Convert.class) != null) {
                validateConverter(field);
            } else if (MapperUtil.isOfType(type, "java.util.Map", types, elements)) {
                error(field, "Field '" + field.getSimpleName() + "' of type " + typeName
                        + " cannot be stored as a node property (Neo4j properties cannot hold maps): use @Convert to store it as a single value or mark it @Transient");
                continue;
            } else if (TypeHandlerRegistry.findHandler(field).isEmpty()) {
                if (isId || EntityModel.isExplicitlyMapped(field)) {
                    error(field, "Field '" + field.getSimpleName() + "' has the unsupported type " + typeName
                            + "; use a supported type or a @Convert converter");
                } else if (model.strategy() == FieldMappingStrategy.IMPLICIT) {
                    warning(field, "Field '" + field.getSimpleName() + "' is not persisted: unsupported type "
                            + typeName + "; annotate with @Transient or @Convert");
                }
                continue;
            }

            String property = MapperUtil.getPropertyName(field);
            if (!CYPHER_IDENTIFIER.matcher(property).matches()) {
                error(field, "Invalid property name '" + property + "' of field '" + field.getSimpleName()
                        + "': property names are used in Cypher and must match " + CYPHER_IDENTIFIER.pattern());
            }
            VariableElement previous = byProperty.putIfAbsent(property, field);
            if (previous != null) {
                error(field, "Fields '" + previous.getSimpleName() + "' and '" + field.getSimpleName()
                        + "' are both stored as property '" + property + "'");
            }
            if (checkAccessors) {
                checkAccessors(field);
            }
        }
    }

    private void validateConverter(VariableElement field) {
        TypeMirror converter = ConverterTypeHandler.getConverterType(field);
        TypeMirror graphType = ConverterTypeHandler.graphType(converter, types, elements);
        if (graphType == null) {
            error(field, "Cannot determine the graph type of converter " + MapperUtil.displayName(converter)
                    + ": it must implement AttributeConverter<X, G> with a concrete G");
            return;
        }
        if (ConverterTypeHandler.readGraphValue(graphType, com.palantir.javapoet.CodeBlock.of("v"), types).isEmpty()) {
            error(field, "Converter " + MapperUtil.displayName(converter) + " has the unsupported graph type "
                    + MapperUtil.displayName(graphType)
                    + "; supported are String, Long, Integer, Short, Byte, Double, Float, Boolean, LocalDate, LocalDateTime, LocalTime, OffsetDateTime, ZonedDateTime, byte[] and Object");
        }
    }

    private void validateRelationships(EntityModel model, boolean checkAccessors) {
        Set<RepositoryType> sourceKinds = kinds(model.repositoryType());
        Map<String, RelationshipField> byKey = new HashMap<>();
        for (RelationshipField rel : model.relationships()) {
            VariableElement field = rel.field();
            TypeMirror type = MapperUtil.typeOf(field);

            if (!CYPHER_IDENTIFIER.matcher(rel.type()).matches()) {
                error(field, "Invalid relationship type '" + rel.type() + "' on field '" + field.getSimpleName()
                        + "': relationship types are used in Cypher and must match " + CYPHER_IDENTIFIER.pattern());
            }
            if (rel.kind() == CollectionKind.NONE && isOtherContainer(type)) {
                error(field, "Unsupported relationship collection type " + MapperUtil.displayName(type)
                        + " on field '" + field.getSimpleName() + "': use List, Set or Collection");
                continue;
            }
            if (rel.target() == null) {
                error(field, "Cannot determine the target entity of relationship field '" + field.getSimpleName()
                        + "' (" + MapperUtil.displayName(type)
                        + "): use a @NodeEntity type, or List<X>, Set<X> or Collection<X>");
                continue;
            }
            if (rel.target().getAnnotation(NodeEntity.class) == null) {
                error(field, "The target " + rel.target().getQualifiedName() + " of relationship field '"
                        + field.getSimpleName() + "' is not a @NodeEntity");
                continue;
            }
            if (rel.mode() != RelationshipMode.DESIGN_ONLY) {
                Set<RepositoryType> targetKinds = kinds(EntityModel.repositoryType(rel.target()));
                if (!targetKinds.containsAll(sourceKinds)) {
                    Set<RepositoryType> missing = EnumSet.copyOf(sourceKinds);
                    missing.removeAll(targetKinds);
                    error(field, "Relationship field '" + field.getSimpleName() + "' needs a " + describe(missing)
                            + " repository of " + rel.target().getSimpleName() + " (to load and save it), but "
                            + rel.target().getSimpleName() + " has @GenerateRepository("
                            + EntityModel.repositoryType(rel.target()) + "); generate the missing repository kind for "
                            + rel.target().getSimpleName() + " or use mode = DESIGN_ONLY");
                }
                String key = rel.type() + "|" + rel.relationship().direction() + "|" + rel.targetLabel();
                RelationshipField previous = byKey.putIfAbsent(key, rel);
                if (previous != null) {
                    error(field, "Ambiguous relationship mapping: fields '" + previous.name() + "' and '" + rel.name()
                            + "' both map (" + rel.type() + ", " + rel.relationship().direction() + ", "
                            + rel.targetLabel() + "); they cannot be told apart when loading and saving");
                }
            }
            if (checkAccessors) {
                checkAccessors(field);
            }
        }
    }

    private boolean isOtherContainer(TypeMirror type) {
        return type.getKind() == TypeKind.ARRAY
                || isAssignableToErasure(type, "java.lang.Iterable")
                || isAssignableToErasure(type, "java.util.Map");
    }

    private boolean isAssignableToErasure(TypeMirror type, String fqcn) {
        TypeElement te = elements.getTypeElement(fqcn);
        return te != null && type.getKind() == TypeKind.DECLARED
                && types.isAssignable(types.erasure(type), types.erasure(te.asType()));
    }

    private static Set<RepositoryType> kinds(RepositoryType type) {
        return switch (type) {
            case BLOCKING -> EnumSet.of(RepositoryType.BLOCKING);
            case REACTIVE -> EnumSet.of(RepositoryType.REACTIVE);
            case BOTH -> EnumSet.of(RepositoryType.BLOCKING, RepositoryType.REACTIVE);
        };
    }

    private static String describe(Set<RepositoryType> kinds) {
        return kinds.size() == 2 ? "blocking and a reactive" : kinds.iterator().next().name().toLowerCase();
    }

    private void checkAccessors(VariableElement field) {
        if (!MapperUtil.hasGetter(field)) {
            error(field, "Missing getter for field '" + field.getSimpleName() + "': expected a non-private "
                    + String.join("() or ", MapperUtil.getterCandidates(field)) + "()");
        }
        if (!MapperUtil.hasSetter(field)) {
            error(field, "Missing setter for field '" + field.getSimpleName() + "': expected a non-private "
                    + String.join("(..) or ", MapperUtil.setterCandidates(field)) + "(..)");
        }
    }

    /**
     * Lombok may add the accessors after this processor ran; their presence is then not checked.
     */
    private boolean usesLombok(TypeElement type, EntityModel model) {
        TypeElement current = type;
        while (current != null) {
            if (hasLombokAnnotation(current)) {
                return true;
            }
            TypeMirror superclass = current.getSuperclass();
            current = MapperUtil.asTypeElement(superclass, types);
        }
        return model.fields().stream().anyMatch(this::hasLombokAnnotation);
    }

    private boolean hasLombokAnnotation(Element element) {
        for (AnnotationMirror annotation : element.getAnnotationMirrors()) {
            if (annotation.getAnnotationType().toString().startsWith("lombok.")) {
                return true;
            }
        }
        return false;
    }

    private void validateQueries(EntityModel model) {
        Queries queries = model.type().getAnnotation(Queries.class);
        if (queries == null) {
            return;
        }
        Set<String> reserved = new HashSet<>();
        RepositoryType repoType = model.repositoryType();
        if (repoType != RepositoryType.REACTIVE) {
            reserved.addAll(methodNames(REPOSITORY));
        }
        if (repoType != RepositoryType.BLOCKING) {
            reserved.addAll(methodNames(REACTIVE_REPOSITORY));
        }
        reserved.add("registerSelf");
        Set<String> names = new HashSet<>();
        for (Query q : queries.value()) {
            String name = q.name();
            if (!SourceVersion.isName(name) || name.contains(".")) {
                error(model.type(), "@Query name '" + name + "' is not a valid Java method name");
            } else if (reserved.contains(name)) {
                error(model.type(), "@Query name '" + name
                        + "' clashes with a method of the generated base repository; choose another name");
            } else if (!names.add(name)) {
                error(model.type(), "Duplicate @Query name '" + name + "'");
            }
        }
    }

    private List<String> methodNames(String fqcn) {
        TypeElement repository = elements.getTypeElement(fqcn);
        if (repository == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (ExecutableElement m : ElementFilter.methodsIn(elements.getAllMembers(repository))) {
            if (!m.getModifiers().contains(Modifier.PRIVATE)) {
                names.add(m.getSimpleName().toString());
            }
        }
        return names;
    }
}
