package de.prgrm.quarkus.neo4j.ogm.processor.types;

import javax.lang.model.element.VariableElement;

import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;

/**
 * Code snippets shared by the type handlers.
 */
final class HandlerSupport {

    private HandlerSupport() {
    }

    /** {@code source.get("property")} */
    static CodeBlock value(VariableElement field, String valueSource) {
        return CodeBlock.of("$L.get($S)", valueSource, MapperUtil.getPropertyName(field));
    }

    /** {@code target.setX(expr);} */
    static CodeBlock set(VariableElement field, String targetVar, CodeBlock expr) {
        return CodeBlock.of("$L.$L($L);\n", targetVar, MapperUtil.resolveSetterName(field), expr);
    }

    /** {@code entity.getX()} */
    static CodeBlock get(VariableElement field, String entityVar) {
        return CodeBlock.of("$L.$L()", entityVar, MapperUtil.resolveGetterName(field));
    }

    /**
     * Puts the (null-safe) value expression under the field's property name. A null value is put as
     * well, so that an update ({@code SET n += $props}) removes the property. The id is only put if it is
     * not null: it must never be removed.
     */
    static CodeBlock put(VariableElement field, String entityVar, String mapVar, CodeBlock nullSafeValue) {
        if (MapperUtil.isId(field)) {
            return CodeBlock.of("if ($L != null) $L.put($S, $L);\n", get(field, entityVar), mapVar,
                    MapperUtil.getPropertyName(field), nullSafeValue);
        }
        return CodeBlock.of("$L.put($S, $L);\n", mapVar, MapperUtil.getPropertyName(field), nullSafeValue);
    }

    /**
     * {@code entity.getX() == null ? null : conversion}, where {@code conversion} refers to the value as
     * {@code entity.getX()}.
     */
    static CodeBlock nullSafe(VariableElement field, String entityVar, CodeBlock conversion) {
        return CodeBlock.of("$L == null ? null : $L", get(field, entityVar), conversion);
    }

    /** Name of the entity and field for error messages, e.g. {@code com.example.Person.status}. */
    static String describe(VariableElement field) {
        String owner = MapperUtil.currentEntity() != null
                ? MapperUtil.currentEntity().getQualifiedName().toString()
                : field.getEnclosingElement().toString();
        return owner + "." + field.getSimpleName();
    }
}
