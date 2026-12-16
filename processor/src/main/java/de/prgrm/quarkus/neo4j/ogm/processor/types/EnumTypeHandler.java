package de.prgrm.quarkus.neo4j.ogm.processor.types;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandlerRegistry;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.EnumType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Enumerated;

public class EnumTypeHandler implements TypeHandler {

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        // Enum fields without @Enumerated are stored by name, the @Enumerated default.
        Element type = types.asElement(MapperUtil.typeOf(field));
        return type != null && type.getKind() == ElementKind.ENUM;
    }

    /**
     * How the field is stored: as given by {@code @Enumerated}, by name if the annotation is absent.
     */
    public static EnumType storedAs(VariableElement field) {
        Enumerated enumerated = field.getAnnotation(Enumerated.class);
        return enumerated == null ? EnumType.STRING : enumerated.value();
    }

    /**
     * A stored name or ordinal that matches no constant fails with an {@link IllegalStateException} naming
     * the entity, the field and the stored value.
     */
    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        ClassName enumType = ClassName.get(
                (TypeElement) TypeHandlerRegistry.types().asElement(MapperUtil.typeOf(field)));
        String local = "_" + field.getSimpleName();
        String target = HandlerSupport.describe(field);
        CodeBlock value = HandlerSupport.value(field, valueSource);
        CodeBlock.Builder code = CodeBlock.builder();
        if (storedAs(field) == EnumType.ORDINAL) {
            code.addStatement("int $L = $L.asInt()", local, value)
                    .beginControlFlow("if ($L < 0 || $L >= $T.values().length)", local, local, enumType)
                    .addStatement("throw new $T($S + $L + $S)", IllegalStateException.class,
                            "Cannot map " + target + ": stored ordinal ", local,
                            " is not an ordinal of " + enumType.canonicalName())
                    .endControlFlow()
                    .add(HandlerSupport.set(field, targetVar, CodeBlock.of("$T.values()[$L]", enumType, local)));
        } else {
            code.addStatement("String $L = $L.asString()", local, value)
                    .beginControlFlow("try")
                    .add(HandlerSupport.set(field, targetVar, CodeBlock.of("$T.valueOf($L)", enumType, local)))
                    .nextControlFlow("catch ($T e)", IllegalArgumentException.class)
                    .addStatement("throw new $T($S + $L + $S, e)", IllegalStateException.class,
                            "Cannot map " + target + ": stored value '", local,
                            "' is not a constant of " + enumType.canonicalName())
                    .endControlFlow();
        }
        return code.build();
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        String method = storedAs(field) == EnumType.ORDINAL ? "ordinal" : "name";
        return HandlerSupport.put(field, entityVar, mapVar, HandlerSupport.nullSafe(field, entityVar,
                CodeBlock.of("$L.$L()", HandlerSupport.get(field, entityVar), method)));
    }

    /** An enum field's parameter is passed by name or ordinal, like the field is stored. */
    @Override
    public CodeBlock generateParameterConversion(VariableElement field, String paramName) {
        return conversion(paramName, storedAs(field));
    }

    /**
     * Null-safe conversion of an enum parameter to the value it is stored as; the driver accepts no enums.
     */
    public static CodeBlock conversion(String paramName, EnumType storedAs) {
        String method = storedAs == EnumType.ORDINAL ? "ordinal" : "name";
        return CodeBlock.of("($L == null ? null : $L.$L())", paramName, paramName, method);
    }
}
