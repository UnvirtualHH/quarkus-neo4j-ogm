package de.prgrm.quarkus.neo4j.ogm.processor.types;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import javax.lang.model.element.VariableElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;

/**
 * {@code Instant}, stored as a UTC {@code DateTime}. ISO-8601 strings (written by older versions) are
 * read as well.
 */
public class InstantTypeHandler implements TypeHandler {

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        return MapperUtil.isOfType(field, "java.time.Instant", types, elements);
    }

    @Override
    public boolean supportsType(String fqcn) {
        return "java.time.Instant".equals(fqcn);
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        String local = "_" + field.getSimpleName();
        return CodeBlock.builder()
                .addStatement("var $L = $L", local, HandlerSupport.value(field, valueSource))
                .beginControlFlow("if ($S.equals($L.type().name()))", "STRING", local)
                .add(HandlerSupport.set(field, targetVar, CodeBlock.of("$T.parse($L.asString())", Instant.class, local)))
                .nextControlFlow("else")
                .add(HandlerSupport.set(field, targetVar, CodeBlock.of("$L.asZonedDateTime().toInstant()", local)))
                .endControlFlow()
                .build();
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        return HandlerSupport.put(field, entityVar, mapVar, HandlerSupport.nullSafe(field, entityVar,
                CodeBlock.of("$T.ofInstant($L, $T.UTC)", ZonedDateTime.class, HandlerSupport.get(field, entityVar),
                        ZoneOffset.class)));
    }

    @Override
    public CodeBlock generateParameterConversion(String sourceVar) {
        return CodeBlock.of("($L == null ? null : java.time.ZonedDateTime.ofInstant($L, java.time.ZoneOffset.UTC))",
                sourceVar, sourceVar);
    }
}
