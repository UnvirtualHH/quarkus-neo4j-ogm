package de.prgrm.quarkus.neo4j.ogm.processor.types;

import javax.lang.model.element.VariableElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;

/**
 * {@code GeoPoint}, stored as a WGS-84 point (SRID 4326).
 */
public class GeoPointTypeHandler implements TypeHandler {

    private static final ClassName GEO_POINT = ClassName.get("de.prgrm.quarkus.neo4j.ogm.runtime.model", "GeoPoint");
    private static final ClassName VALUES = ClassName.get("org.neo4j.driver", "Values");

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        return MapperUtil.isOfType(field, GEO_POINT.canonicalName(), types, elements);
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        String local = "_" + field.getSimpleName();
        return CodeBlock.builder()
                .addStatement("$T $L = $L.asPoint()", ClassName.get("org.neo4j.driver.types", "Point"), local,
                        HandlerSupport.value(field, valueSource))
                .add(HandlerSupport.set(field, targetVar,
                        CodeBlock.of("new $T($L.y(), $L.x())", GEO_POINT, local, local)))
                .build();
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        CodeBlock getter = HandlerSupport.get(field, entityVar);
        return HandlerSupport.put(field, entityVar, mapVar, HandlerSupport.nullSafe(field, entityVar,
                CodeBlock.of("$T.point(4326, $L.getLongitude(), $L.getLatitude()).asPoint()", VALUES, getter, getter)));
    }
}
