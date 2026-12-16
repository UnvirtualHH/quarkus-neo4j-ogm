package de.prgrm.quarkus.neo4j.ogm.processor.types;

import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;

/**
 * {@code byte[]}, stored as a Neo4j byte array.
 */
public class ByteArrayTypeHandler implements TypeHandler {

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        TypeMirror type = MapperUtil.typeOf(field);
        return type.getKind() == TypeKind.ARRAY
                && ((ArrayType) type).getComponentType().getKind() == TypeKind.BYTE;
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        return HandlerSupport.set(field, targetVar,
                CodeBlock.of("$L.asByteArray()", HandlerSupport.value(field, valueSource)));
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        return HandlerSupport.put(field, entityVar, mapVar, HandlerSupport.get(field, entityVar));
    }
}
