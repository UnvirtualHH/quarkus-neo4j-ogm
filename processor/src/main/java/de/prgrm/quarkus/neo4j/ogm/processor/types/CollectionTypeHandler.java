package de.prgrm.quarkus.neo4j.ogm.processor.types;

import java.util.Optional;

import javax.lang.model.element.ElementKind;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandlerRegistry;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil.CollectionKind;

/**
 * {@code List}, {@code Set} and {@code Collection} properties of simple element types (see
 * {@link ValueCodec}), stored as a Neo4j list. Enum elements are stored by name, UUIDs as strings,
 * instants as UTC date-times. A set keeps the stored order ({@code LinkedHashSet}).
 */
public class CollectionTypeHandler implements TypeHandler {

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        TypeMirror type = MapperUtil.typeOf(field);
        if (MapperUtil.collectionKind(type, types, elements) == CollectionKind.NONE) {
            return false;
        }
        return MapperUtil.elementType(type).map(e -> ValueCodec.supports(e, types)).orElse(false);
    }

    private static TypeMirror elementType(VariableElement field) {
        return MapperUtil.elementType(MapperUtil.typeOf(field)).orElseThrow();
    }

    private static CollectionKind kind(VariableElement field) {
        return MapperUtil.collectionKind(MapperUtil.typeOf(field), TypeHandlerRegistry.types(),
                TypeHandlerRegistry.elements());
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        Types types = TypeHandlerRegistry.types();
        TypeMirror element = elementType(field);
        CodeBlock read = ValueCodec.read(element, CodeBlock.of("__v"), types).orElseThrow();
        CodeBlock list = CodeBlock.of("new $T<>($L.asList(__v -> $L))", kind(field).implementation(),
                HandlerSupport.value(field, valueSource), read);
        CodeBlock set = HandlerSupport.set(field, targetVar, list);
        if (types.asElement(element) == null || types.asElement(element).getKind() != ElementKind.ENUM) {
            return set;
        }
        return CodeBlock.builder()
                .beginControlFlow("try")
                .add(set)
                .nextControlFlow("catch ($T e)", IllegalArgumentException.class)
                .addStatement("throw new $T($S + $L + $S, e)", IllegalStateException.class,
                        "Cannot map " + HandlerSupport.describe(field) + ": stored value ",
                        HandlerSupport.value(field, valueSource),
                        " contains a value that is not a constant of " + MapperUtil.displayName(element))
                .endControlFlow()
                .build();
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        return HandlerSupport.put(field, entityVar, mapVar, toGraph(field, HandlerSupport.get(field, entityVar)));
    }

    /**
     * The null-safe conversion of a collection to what the driver stores: the collection itself, or a
     * list of converted elements.
     */
    private static CodeBlock toGraph(VariableElement field, CodeBlock collection) {
        Optional<CodeBlock> convert = ValueCodec.write(elementType(field), CodeBlock.of("__e"),
                TypeHandlerRegistry.types());
        if (convert.isEmpty()) {
            return collection;
        }
        return CodeBlock.of("$L == null ? null : $L.stream().map(__e -> __e == null ? null : $L).toList()",
                collection, collection, convert.get());
    }

    @Override
    public CodeBlock generateParameterConversion(VariableElement field, String paramName) {
        CodeBlock converted = toGraph(field, CodeBlock.of("$L", paramName));
        return CodeBlock.of("($L)", converted);
    }
}
