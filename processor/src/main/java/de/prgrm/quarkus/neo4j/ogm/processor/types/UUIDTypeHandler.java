package de.prgrm.quarkus.neo4j.ogm.processor.types;

import java.util.UUID;

import javax.lang.model.element.VariableElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GeneratedValue;

/**
 * {@code UUID}, stored as its string form. A {@code @GeneratedValue} UUID is generated on the first
 * {@code toDb} of an entity without one.
 */
public class UUIDTypeHandler implements TypeHandler {

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        return MapperUtil.isOfType(field, "java.util.UUID", types, elements);
    }

    @Override
    public boolean supportsType(String fqcn) {
        return "java.util.UUID".equals(fqcn);
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        return HandlerSupport.set(field, targetVar,
                CodeBlock.of("$T.fromString($L.asString())", UUID.class, HandlerSupport.value(field, valueSource)));
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        CodeBlock getter = HandlerSupport.get(field, entityVar);
        CodeBlock.Builder code = CodeBlock.builder();
        // No local variables: an entity may have several UUID fields.
        if (field.getAnnotation(GeneratedValue.class) != null) {
            code.beginControlFlow("if ($L == null)", getter)
                    .addStatement("$L.$L($T.randomUUID())", entityVar, MapperUtil.resolveSetterName(field), UUID.class)
                    .endControlFlow();
        }
        return code.add(HandlerSupport.put(field, entityVar, mapVar,
                HandlerSupport.nullSafe(field, entityVar, CodeBlock.of("$L.toString()", getter)))).build();
    }

    @Override
    public CodeBlock generateParameterConversion(String sourceVar) {
        return CodeBlock.of("($L == null ? null : $L.toString())", sourceVar, sourceVar);
    }
}
