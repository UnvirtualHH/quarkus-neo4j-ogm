package de.prgrm.quarkus.neo4j.ogm.processor.types;

import static de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil.*;

import javax.lang.model.element.VariableElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.EnumType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Enumerated;

public class EnumTypeHandler implements TypeHandler {

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        return field.getAnnotation(Enumerated.class) != null;
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        Enumerated enumerated = field.getAnnotation(Enumerated.class);
        ClassName enumType = ClassName.bestGuess(stripAnnotations(field.asType().toString()));

        if (enumerated.value() == EnumType.ORDINAL) {
            return CodeBlock.of(
                    "$L.$L($T.values()[$L.get($S).asInt()]);\n",
                    targetVar,
                    resolveSetterName(field),
                    enumType,
                    valueSource,
                    getPropertyName(field));
        } else {
            return CodeBlock.of(
                    "$L.$L($T.valueOf($L.get($S).asString()));\n",
                    targetVar,
                    resolveSetterName(field),
                    enumType,
                    valueSource,
                    getPropertyName(field));
        }
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        Enumerated enumerated = field.getAnnotation(Enumerated.class);
        String getter = resolveGetterName(field);
        String method = enumerated.value() == EnumType.ORDINAL ? "ordinal" : "name";

        return CodeBlock.of(
                "if ($L.$L() != null) $L.put($S, $L.$L().$L());\n",
                entityVar,
                getter,
                mapVar,
                getPropertyName(field),
                entityVar,
                getter,
                method);
    }

    /** An {@code @Enumerated} field's parameter is passed by name or ordinal, like the field is stored. */
    @Override
    public CodeBlock generateParameterConversion(VariableElement field, String paramName) {
        return conversion(paramName, field.getAnnotation(Enumerated.class).value());
    }

    /**
     * Null-safe conversion of an enum parameter to the value it is stored as; the driver accepts no enums.
     */
    public static CodeBlock conversion(String paramName, EnumType storedAs) {
        String method = storedAs == EnumType.ORDINAL ? "ordinal" : "name";
        return CodeBlock.of("($L == null ? null : $L.$L())", paramName, paramName, method);
    }
}
