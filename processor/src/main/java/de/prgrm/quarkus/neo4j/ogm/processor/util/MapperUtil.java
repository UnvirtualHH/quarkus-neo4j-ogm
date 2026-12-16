package de.prgrm.quarkus.neo4j.ogm.processor.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.NodeId;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Property;

public class MapperUtil {

    /**
     * Matches a type-use annotation embedded in a {@link javax.lang.model.type.TypeMirror#toString()}
     * rendering, e.g. {@code @jakarta.validation.constraints.NotNull } in
     * {@code com.example.@jakarta.validation.constraints.NotNull Company}. Includes an optional
     * argument list and trailing whitespace so the surrounding type name is reassembled cleanly.
     */
    private static final java.util.regex.Pattern TYPE_USE_ANNOTATION = java.util.regex.Pattern
            .compile("@[\\w.]+(\\s*\\([^)]*\\))?\\s*");

    /**
     * The entity currently being processed. Field types are resolved as members of this type, so that
     * fields inherited from a generic superclass (e.g. {@code BaseEntity<ID>}) get their concrete type,
     * and getters/setters are looked up among all of its (inherited) methods. Set by the processor
     * before an entity is validated and generated; the processor runs single-threaded.
     */
    private static ProcessingEnvironment env;
    private static TypeElement currentEntity;
    private static Map<String, List<ExecutableElement>> currentMethods = Map.of();

    /**
     * Sets the entity that the following calls refer to.
     */
    public static void enterEntity(ProcessingEnvironment processingEnv, TypeElement entityType) {
        env = processingEnv;
        currentEntity = entityType;
        Map<String, List<ExecutableElement>> methods = new HashMap<>();
        if (entityType != null) {
            for (ExecutableElement m : ElementFilter.methodsIn(processingEnv.getElementUtils().getAllMembers(entityType))) {
                methods.computeIfAbsent(m.getSimpleName().toString(), k -> new ArrayList<>()).add(m);
            }
        }
        currentMethods = methods;
    }

    public static TypeElement currentEntity() {
        return currentEntity;
    }

    /**
     * Removes type-use annotations (e.g. {@code @NotNull}) from a type string so it can be fed to
     * {@code ClassName.bestGuess(...)} / {@code ClassName.get(...)}. Without this, fields or record
     * components annotated with a {@code @Target(TYPE_USE)} annotation produce strings like
     * {@code com.example.@jakarta.validation.constraints.NotNull Company}, which break code generation.
     */
    public static String stripAnnotations(String type) {
        if (type == null || type.indexOf('@') < 0) {
            return type;
        }
        return TYPE_USE_ANNOTATION.matcher(type).replaceAll("");
    }

    public static String capitalize(String input) {
        if (input == null || input.isEmpty())
            return input;
        return input.substring(0, 1).toUpperCase() + input.substring(1);
    }

    // ======================================================================
    // Fields
    // ======================================================================

    /**
     * Collects the instance fields of a type and of its superclasses up to {@code java.lang.Object}.
     * Superclass fields come first; a field of a subclass shadows a superclass field of the same name.
     * Static fields are never part of the result.
     */
    public static List<VariableElement> collectFields(TypeElement type) {
        Deque<TypeElement> chain = new ArrayDeque<>();
        TypeElement current = type;
        while (current != null && !"java.lang.Object".contentEquals(current.getQualifiedName())) {
            chain.push(current);
            TypeMirror superclass = current.getSuperclass();
            current = superclass.getKind() == TypeKind.DECLARED
                    ? (TypeElement) ((DeclaredType) superclass).asElement()
                    : null;
        }
        LinkedHashMap<String, VariableElement> byName = new LinkedHashMap<>();
        for (TypeElement t : chain) {
            for (VariableElement field : ElementFilter.fieldsIn(t.getEnclosedElements())) {
                if (field.getModifiers().contains(Modifier.STATIC)) {
                    continue;
                }
                String name = field.getSimpleName().toString();
                byName.remove(name);
                byName.put(name, field);
            }
        }
        return new ArrayList<>(byName.values());
    }

    /**
     * The type of a field as a member of the current entity: type variables of generic superclasses are
     * resolved to the entity's type arguments.
     */
    public static TypeMirror typeOf(VariableElement field) {
        if (env != null && currentEntity != null && currentEntity.asType() instanceof DeclaredType declared) {
            try {
                return env.getTypeUtils().asMemberOf(declared, field);
            } catch (IllegalArgumentException e) {
                // not a member of the current entity
            }
        }
        return field.asType();
    }

    /**
     * The id field of the current entity (first {@code @NodeId} field), if any.
     */
    public static Optional<VariableElement> idField(TypeElement type) {
        return collectFields(type).stream().filter(f -> f.getAnnotation(NodeId.class) != null).findFirst();
    }

    public static boolean isId(VariableElement field) {
        return field.getAnnotation(NodeId.class) != null;
    }

    public static String getPropertyName(VariableElement field) {
        Property prop = field.getAnnotation(Property.class);
        NodeId nodeId = field.getAnnotation(NodeId.class);
        return (nodeId != null)
                ? field.getSimpleName().toString()
                : (prop != null && !prop.name().isEmpty()) ? prop.name() : field.getSimpleName().toString();
    }

    // ======================================================================
    // Accessors
    // ======================================================================

    /**
     * Getter names tried for a field, in order of preference. The first one is used when none exists
     * (e.g. when Lombok generates the accessors after this processor ran); it follows the Lombok
     * convention: {@code isX()} for {@code boolean}, {@code isActive()} for a {@code boolean isActive}.
     */
    public static List<String> getterCandidates(VariableElement field) {
        String name = field.getSimpleName().toString();
        String cap = capitalize(name);
        TypeKind kind = typeOf(field).getKind();
        List<String> candidates = new ArrayList<>();
        if (kind == TypeKind.BOOLEAN) {
            if (hasIsPrefix(name)) {
                candidates.add(name);
            }
            candidates.add("is" + cap);
            candidates.add("get" + cap);
        } else {
            candidates.add("get" + cap);
            if ("java.lang.Boolean".equals(stripAnnotations(typeOf(field).toString()))) {
                candidates.add("is" + cap);
            }
        }
        return candidates;
    }

    /**
     * Setter names tried for a field, in order of preference ({@code setActive} for a
     * {@code boolean isActive} first, like Lombok).
     */
    public static List<String> setterCandidates(VariableElement field) {
        String name = field.getSimpleName().toString();
        List<String> candidates = new ArrayList<>();
        if (typeOf(field).getKind() == TypeKind.BOOLEAN && hasIsPrefix(name)) {
            candidates.add("set" + name.substring(2));
        }
        candidates.add("set" + capitalize(name));
        return candidates;
    }

    private static boolean hasIsPrefix(String name) {
        return name.length() > 2 && name.startsWith("is") && Character.isUpperCase(name.charAt(2));
    }

    public static String resolveSetterName(VariableElement field) {
        List<String> candidates = setterCandidates(field);
        return candidates.stream().filter(c -> findSetter(field, c).isPresent()).findFirst().orElse(candidates.get(0));
    }

    public static String resolveGetterName(VariableElement field) {
        List<String> candidates = getterCandidates(field);
        return candidates.stream().filter(c -> findGetter(field, c).isPresent()).findFirst().orElse(candidates.get(0));
    }

    /** True if the field has a getter the generated code can call. */
    public static boolean hasGetter(VariableElement field) {
        return findGetter(field, resolveGetterName(field)).isPresent();
    }

    /** True if the field has a setter the generated code can call. */
    public static boolean hasSetter(VariableElement field) {
        return findSetter(field, resolveSetterName(field)).isPresent();
    }

    /**
     * A no-arg method of the given name whose return type is assignable to the field type.
     */
    private static Optional<ExecutableElement> findGetter(VariableElement field, String name) {
        TypeMirror fieldType = typeOf(field);
        return findAccessor(name, 0, m -> {
            TypeMirror returned = memberType(m).getReturnType();
            return returned.getKind() != TypeKind.VOID && isAssignableErased(returned, fieldType);
        });
    }

    /**
     * A one-arg method of the given name that accepts values of the field type.
     */
    private static Optional<ExecutableElement> findSetter(VariableElement field, String name) {
        TypeMirror fieldType = typeOf(field);
        return findAccessor(name, 1, m -> isAssignableErased(fieldType, memberType(m).getParameterTypes().get(0)));
    }

    private static boolean isAssignableErased(TypeMirror from, TypeMirror to) {
        if (env == null) {
            return true;
        }
        Types types = env.getTypeUtils();
        return types.isAssignable(types.erasure(from), types.erasure(to));
    }

    private static javax.lang.model.type.ExecutableType memberType(ExecutableElement method) {
        if (env != null && currentEntity != null && currentEntity.asType() instanceof DeclaredType declared) {
            try {
                return (javax.lang.model.type.ExecutableType) env.getTypeUtils().asMemberOf(declared, method);
            } catch (IllegalArgumentException e) {
                // fall through
            }
        }
        return (javax.lang.model.type.ExecutableType) method.asType();
    }

    /**
     * Finds an instance method of the current entity (declared or inherited) with the given name and
     * number of parameters that the generated code (in the entity's package) can call.
     */
    public static Optional<ExecutableElement> findAccessor(String name, int parameterCount) {
        return findAccessor(name, parameterCount, m -> true);
    }

    private static Optional<ExecutableElement> findAccessor(String name, int parameterCount,
            java.util.function.Predicate<ExecutableElement> matches) {
        for (ExecutableElement m : currentMethods.getOrDefault(name, List.of())) {
            if (m.getParameters().size() == parameterCount
                    && !m.getModifiers().contains(Modifier.STATIC)
                    && isAccessibleFromEntityPackage(m)
                    && matches.test(m)) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }

    private static boolean isAccessibleFromEntityPackage(Element member) {
        if (member.getModifiers().contains(Modifier.PUBLIC)) {
            return true;
        }
        if (member.getModifiers().contains(Modifier.PRIVATE)) {
            return false;
        }
        // package-private or protected: the generated mapper lives in the entity's package
        return env != null && currentEntity != null
                && packageOf(member).equals(packageOf(currentEntity));
    }

    private static String packageOf(Element e) {
        Element current = e;
        while (current != null && current.getKind() != ElementKind.PACKAGE) {
            current = current.getEnclosingElement();
        }
        return current == null ? "" : ((PackageElement) current).getQualifiedName().toString();
    }

    // ======================================================================
    // Types
    // ======================================================================

    /**
     * Compares the erasure of the field type with the erasure of the given type, so {@code List<String>}
     * matches {@code java.util.List}.
     */
    public static boolean isOfType(VariableElement field, String fqcn, Types types, Elements elements) {
        return isOfType(typeOf(field), fqcn, types, elements);
    }

    public static boolean isOfType(TypeMirror type, String fqcn, Types types, Elements elements) {
        if (type.getKind().isPrimitive()) {
            return type.getKind().name().toLowerCase(java.util.Locale.ROOT).equals(fqcn);
        }
        if (type.getKind() != TypeKind.DECLARED) {
            return false;
        }
        TypeElement te = elements.getTypeElement(fqcn);
        if (te == null) {
            return false;
        }
        return types.isSameType(types.erasure(type), types.erasure(te.asType()));
    }

    /**
     * The supported collection kinds of fields (relationships and properties).
     */
    public enum CollectionKind {
        NONE(null),
        LIST(java.util.ArrayList.class),
        SET(java.util.LinkedHashSet.class),
        COLLECTION(java.util.ArrayList.class);

        private final Class<?> implementation;

        CollectionKind(Class<?> implementation) {
            this.implementation = implementation;
        }

        /** The class instantiated for a field of this kind. */
        public Class<?> implementation() {
            return implementation;
        }
    }

    /**
     * The collection kind of a type: {@code List}, {@code Set} or {@code Collection} (exactly these
     * interfaces), {@link CollectionKind#NONE} otherwise.
     */
    public static CollectionKind collectionKind(TypeMirror type, Types types, Elements elements) {
        if (isOfType(type, "java.util.List", types, elements)) {
            return CollectionKind.LIST;
        }
        if (isOfType(type, "java.util.Set", types, elements)) {
            return CollectionKind.SET;
        }
        if (isOfType(type, "java.util.Collection", types, elements)) {
            return CollectionKind.COLLECTION;
        }
        return CollectionKind.NONE;
    }

    /**
     * The element type of a collection type ({@code List<X>} gives {@code X}); for a wildcard the upper
     * bound ({@code List<? extends X>} gives {@code X}). Empty for raw types, unbounded or lower-bounded
     * wildcards.
     */
    public static Optional<TypeMirror> elementType(TypeMirror collectionType) {
        if (!(collectionType instanceof DeclaredType declared) || declared.getTypeArguments().size() != 1) {
            return Optional.empty();
        }
        TypeMirror arg = declared.getTypeArguments().get(0);
        if (arg.getKind() == TypeKind.WILDCARD) {
            TypeMirror bound = ((WildcardType) arg).getExtendsBound();
            return Optional.ofNullable(bound);
        }
        return Optional.of(arg);
    }

    /**
     * True if the collection type's element type argument is a wildcard.
     */
    public static boolean hasWildcardElement(TypeMirror collectionType) {
        return collectionType instanceof DeclaredType declared
                && declared.getTypeArguments().size() == 1
                && declared.getTypeArguments().get(0).getKind() == TypeKind.WILDCARD;
    }

    /**
     * The type element a (declared) type refers to, or {@code null}.
     */
    public static TypeElement asTypeElement(TypeMirror type, Types types) {
        if (type == null || type.getKind() != TypeKind.DECLARED) {
            return null;
        }
        Element e = types.asElement(type);
        return e instanceof TypeElement te ? te : null;
    }

    /**
     * The fully qualified name of a type without type arguments and type-use annotations.
     */
    public static String rawName(TypeMirror type, Types types) {
        TypeElement te = asTypeElement(type, types);
        if (te != null) {
            return te.getQualifiedName().toString();
        }
        return stripAnnotations(types.erasure(type).toString());
    }

    /**
     * Strips a single quote from user-facing type names in messages.
     */
    public static String displayName(TypeMirror type) {
        return stripAnnotations(type.toString());
    }
}
