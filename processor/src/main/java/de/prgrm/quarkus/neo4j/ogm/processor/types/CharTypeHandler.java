package de.prgrm.quarkus.neo4j.ogm.processor.types;

import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;

/**
 * {@code char} and {@code Character}, stored as a string of length one. An empty string is treated as
 * no value: the field keeps its default.
 */
public class CharTypeHandler implements TypeHandler {

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        return MapperUtil.typeOf(field).getKind() == TypeKind.CHAR
                || MapperUtil.isOfType(field, "java.lang.Character", types, elements);
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        String local = "_" + field.getSimpleName();
        return CodeBlock.builder()
                .addStatement("String $L = $L.asString()", local, HandlerSupport.value(field, valueSource))
                .beginControlFlow("if (!$L.isEmpty())", local)
                .add(HandlerSupport.set(field, targetVar, CodeBlock.of("$L.charAt(0)", local)))
                .endControlFlow()
                .build();
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        CodeBlock value = MapperUtil.typeOf(field).getKind() == TypeKind.CHAR
                ? CodeBlock.of("$T.valueOf($L)", String.class, HandlerSupport.get(field, entityVar))
                : HandlerSupport.nullSafe(field, entityVar,
                        CodeBlock.of("$T.valueOf($L.charValue())", String.class, HandlerSupport.get(field, entityVar)));
        if (MapperUtil.isId(field) && MapperUtil.typeOf(field).getKind() == TypeKind.CHAR) {
            return CodeBlock.of("$L.put($S, $L);\n", mapVar, MapperUtil.getPropertyName(field), value);
        }
        return HandlerSupport.put(field, entityVar, mapVar, value);
    }
}
