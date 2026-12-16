package de.prgrm.quarkus.neo4j.ogm.processor.types;

import java.util.Set;

import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.TypeHandlerRegistry;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;

/**
 * Properties the driver stores and reads as they are: {@code boolean}, the integral and floating point
 * primitives and their wrappers, {@code String}, {@code LocalDate}, {@code LocalDateTime},
 * {@code LocalTime}, {@code OffsetDateTime} (offset preserved) and {@code ZonedDateTime} (zone
 * preserved). Integral types are stored as Neo4j integers, {@code float} as a Neo4j float.
 */
public class SimpleValueTypeHandler implements TypeHandler {

    private static final Set<String> DECLARED = Set.of(
            "java.lang.String", "java.lang.Boolean", "java.lang.Integer", "java.lang.Long", "java.lang.Double",
            "java.lang.Float", "java.lang.Short", "java.lang.Byte", "java.time.LocalDate", "java.time.LocalDateTime",
            "java.time.LocalTime", "java.time.OffsetDateTime", "java.time.ZonedDateTime");

    @Override
    public boolean supports(VariableElement field, Types types, Elements elements) {
        TypeMirror type = MapperUtil.typeOf(field);
        return switch (type.getKind()) {
            case BOOLEAN, INT, LONG, DOUBLE, FLOAT, SHORT, BYTE -> true;
            case DECLARED -> {
                TypeElement element = MapperUtil.asTypeElement(type, types);
                yield element != null && DECLARED.contains(element.getQualifiedName().toString());
            }
            default -> false;
        };
    }

    @Override
    public CodeBlock generateSetterCode(VariableElement field, String targetVar, String valueSource) {
        CodeBlock read = ValueCodec.read(MapperUtil.typeOf(field), HandlerSupport.value(field, valueSource),
                TypeHandlerRegistry.types())
                .orElseThrow();
        return HandlerSupport.set(field, targetVar, read);
    }

    @Override
    public CodeBlock generateToDbCode(VariableElement field, String entityVar, String mapVar) {
        // The driver accepts all of these types (boxed or not) as they are; a null wrapper is put as null.
        TypeKind kind = MapperUtil.typeOf(field).getKind();
        CodeBlock value = HandlerSupport.get(field, entityVar);
        if (kind.isPrimitive() && MapperUtil.isId(field)) {
            return CodeBlock.of("$L.put($S, $L);\n", mapVar, MapperUtil.getPropertyName(field), value);
        }
        return HandlerSupport.put(field, entityVar, mapVar, value);
    }
}
