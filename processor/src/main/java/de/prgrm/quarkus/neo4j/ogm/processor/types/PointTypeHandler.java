package de.prgrm.quarkus.neo4j.ogm.processor.types;

import javax.lang.model.element.VariableElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;

/**
 * The driver's {@code Point}, stored as it is.
 */
public class PointTypeHandler implements TypeHandler {

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        return MapperUtil.isOfType(field, "org.neo4j.driver.types.Point", types, elements);
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        return HandlerSupport.set(field, targetVar, CodeBlock.of("$L.asPoint()", HandlerSupport.value(field, valueSource)));
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        return HandlerSupport.put(field, entityVar, mapVar, HandlerSupport.get(field, entityVar));
    }
}
