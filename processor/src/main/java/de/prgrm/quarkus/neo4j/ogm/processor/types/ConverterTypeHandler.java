package de.prgrm.quarkus.neo4j.ogm.processor.types;

import static de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil.*;

import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.MirroredTypeException;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.TypeName;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Convert;

/**
 * Fields with {@code @Convert}: stored as the graph value of their {@code AttributeConverter<X, G>}, read
 * back with the driver accessor matching {@code G}.
 */
public class ConverterTypeHandler implements TypeHandler {

    private Types typeUtils;
    private Elements elementUtils;

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        this.typeUtils = types;
        this.elementUtils = elements;
        return field.getAnnotation(Convert.class) != null;
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        TypeMirror converterType = getConverterType(field);
        TypeName converterClass = TypeName.get(converterType);
        String converterVar = field.getSimpleName().toString() + "Converter";
        boolean isContextAware = isContextAwareConverter(converterType);

        if (isContextAware) {
            // Context-aware converter: Store the raw database value WITHOUT conversion
            // The field will be set later in applyPostLoadConverters() after relationships are loaded
            // We store the raw value in a per-entity Map for later retrieval
            // Note: Null check is already done by the caller (generateMapMethod)
            CodeBlock.Builder builder = CodeBlock.builder();
            builder.addStatement("_rawValuesByEntity.computeIfAbsent($L, k -> new $T<>()).put($S, $L.get($S).asString())",
                    targetVar,
                    java.util.HashMap.class,
                    getPropertyName(field),
                    valueSource, getPropertyName(field));
            return builder.build();
        } else {
            // Standard converter: convert immediately, reading the value as the converter's graph type
            CodeBlock.Builder builder = CodeBlock.builder()
                    .addStatement("$T $L = new $T()", converterClass, converterVar, converterClass);
            builder.addStatement("$L.$L($L.toEntityAttribute($L))",
                    targetVar,
                    resolveSetterName(field),
                    converterVar,
                    readGraphValue(graphType(converterType, typeUtils, elementUtils),
                            CodeBlock.of("$L.get($S)", valueSource, getPropertyName(field)), typeUtils)
                            .orElseThrow());
            return builder.build();
        }
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        TypeMirror converterType = getConverterType(field);
        TypeName converterClass = TypeName.get(converterType);
        String converterVar = "_" + field.getSimpleName().toString() + "Converter";
        String getter = resolveGetterName(field);
        String property = getPropertyName(field);
        boolean isContextAware = isContextAwareConverter(converterType);

        CodeBlock.Builder builder = CodeBlock.builder()
                .addStatement("$T $L = new $T()", converterClass, converterVar, converterClass);

        // A null attribute is put as null (an update removes the property); the converter is not called.
        if (isContextAware) {
            // Context-aware converter: pass entity as second parameter
            builder.addStatement("$L.put($S, $L.$L() == null ? null : $L.toGraphProperty($L.$L(), $L))",
                    mapVar, property,
                    entityVar, getter,
                    converterVar, entityVar, getter, entityVar);
        } else {
            // Standard converter: only pass value
            builder.addStatement("$L.put($S, $L.$L() == null ? null : $L.toGraphProperty($L.$L()))",
                    mapVar, property,
                    entityVar, getter,
                    converterVar, entityVar, getter);
        }

        return builder.build();
    }

    @Override
    public CodeBlock generatePostLoadConverterCode(VariableElement field, String entityVar) {
        TypeMirror converterType = getConverterType(field);
        boolean isContextAware = isContextAwareConverter(converterType);

        if (!isContextAware) {
            return null; // Only context-aware converters need post-load conversion
        }

        TypeName converterClass = TypeName.get(converterType);
        String converterVar = field.getSimpleName().toString() + "Converter";
        String setter = resolveSetterName(field);
        String property = getPropertyName(field);

        CodeBlock.Builder builder = CodeBlock.builder();
        builder.addStatement("$T $L = new $T()", converterClass, converterVar, converterClass);
        // Read raw value from per-entity _rawValuesByEntity map
        builder.addStatement("$T<String, Object> _entityRawValues = _rawValuesByEntity.get($L)",
                java.util.Map.class, entityVar);
        builder.addStatement(
                "if (_entityRawValues != null && _entityRawValues.containsKey($S)) $L.$L($L.toEntityAttribute((String) _entityRawValues.get($S), $L))",
                property,
                entityVar, setter,
                converterVar, property, entityVar);

        return builder.build();
    }

    /**
     * The graph type {@code G} of a converter implementing {@code AttributeConverter<X, G>}, resolved
     * through its supertypes; {@code null} if it cannot be determined.
     */
    public static TypeMirror graphType(TypeMirror converterType, Types types, Elements elements) {
        TypeElement attributeConverter = elements.getTypeElement(ATTRIBUTE_CONVERTER);
        if (attributeConverter == null) {
            return null;
        }
        TypeMirror target = types.erasure(attributeConverter.asType());
        java.util.Deque<TypeMirror> queue = new java.util.ArrayDeque<>();
        queue.add(converterType);
        while (!queue.isEmpty()) {
            TypeMirror current = queue.poll();
            if (types.isSameType(types.erasure(current), target)) {
                if (current instanceof DeclaredType declared && declared.getTypeArguments().size() == 2) {
                    TypeMirror graph = declared.getTypeArguments().get(1);
                    return graph.getKind() == javax.lang.model.type.TypeKind.DECLARED
                            || graph.getKind() == javax.lang.model.type.TypeKind.ARRAY ? graph : null;
                }
                return null;
            }
            queue.addAll(types.directSupertypes(current));
        }
        return null;
    }

    /**
     * Reads a graph value as the converter's graph type: {@code String}, the numeric wrappers,
     * {@code Boolean}, the {@code java.time} types the driver supports, {@code byte[]} or {@code Object}.
     * Empty if the graph type is not supported.
     */
    public static java.util.Optional<CodeBlock> readGraphValue(TypeMirror graphType, CodeBlock value, Types types) {
        if (graphType == null) {
            return java.util.Optional.empty();
        }
        if (graphType.getKind() == javax.lang.model.type.TypeKind.ARRAY) {
            return ((javax.lang.model.type.ArrayType) graphType).getComponentType()
                    .getKind() == javax.lang.model.type.TypeKind.BYTE
                            ? java.util.Optional.of(CodeBlock.of("$L.asByteArray()", value))
                            : java.util.Optional.empty();
        }
        String name = rawName(graphType, types);
        if ("java.lang.Object".equals(name)) {
            return java.util.Optional.of(CodeBlock.of("$L.asObject()", value));
        }
        // Types that would need a conversion before the driver accepts them are not supported as graph type.
        if (ValueCodec.write(graphType, value, types).isPresent()) {
            return java.util.Optional.empty();
        }
        return ValueCodec.read(graphType, value, types);
    }

    private static final String ATTRIBUTE_CONVERTER = "de.prgrm.quarkus.neo4j.ogm.runtime.converter.AttributeConverter";

    public static TypeMirror getConverterType(VariableElement field) {
        try {
            field.getAnnotation(Convert.class).value(); // Will throw
            throw new IllegalStateException("Expected MirroredTypeException");
        } catch (MirroredTypeException mte) {
            return mte.getTypeMirror();
        }
    }

    /**
     * Checks if the converter implements ContextAwareAttributeConverter
     */
    private boolean isContextAwareConverter(TypeMirror converterType) {
        if (typeUtils == null || elementUtils == null) {
            return false;
        }

        // Get the ContextAwareAttributeConverter interface type
        TypeElement contextAwareInterface = elementUtils.getTypeElement(
                "de.prgrm.quarkus.neo4j.ogm.runtime.converter.ContextAwareAttributeConverter");

        if (contextAwareInterface == null) {
            return false;
        }

        // Check if converterType implements ContextAwareAttributeConverter
        TypeElement converterElement = (TypeElement) typeUtils.asElement(converterType);
        if (converterElement == null) {
            return false;
        }

        // Check direct implementation
        for (TypeMirror interfaceType : converterElement.getInterfaces()) {
            if (typeUtils.erasure(interfaceType).toString().equals(
                    "de.prgrm.quarkus.neo4j.ogm.runtime.converter.ContextAwareAttributeConverter")) {
                return true;
            }
        }

        // Check superclass (in case it's inherited)
        TypeMirror superclass = converterElement.getSuperclass();
        if (superclass != null && superclass instanceof DeclaredType) {
            return isContextAwareConverter(superclass);
        }

        return false;
    }
}
