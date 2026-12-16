package de.prgrm.quarkus.neo4j.ogm.processor.types;

import java.util.Optional;

import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;

import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;

/**
 * Reads and writes single values of the simple types a node property (or a list element, or a
 * projection component) can have. Enums are handled by name.
 */
public final class ValueCodec {

    private ValueCodec() {
    }

    /**
     * An expression of the given type read from the (non-null) driver value {@code value}, or empty if
     * the type is not supported.
     */
    public static Optional<CodeBlock> read(TypeMirror type, CodeBlock value, Types types) {
        switch (type.getKind()) {
            case BOOLEAN:
                return Optional.of(CodeBlock.of("$L.asBoolean()", value));
            case INT:
                return Optional.of(CodeBlock.of("$L.asInt()", value));
            case LONG:
                return Optional.of(CodeBlock.of("$L.asLong()", value));
            case DOUBLE:
                return Optional.of(CodeBlock.of("$L.asDouble()", value));
            case FLOAT:
                return Optional.of(CodeBlock.of("(float) $L.asDouble()", value));
            case SHORT:
                return Optional.of(CodeBlock.of("(short) $L.asInt()", value));
            case BYTE:
                return Optional.of(CodeBlock.of("(byte) $L.asInt()", value));
            case DECLARED:
                break;
            default:
                return Optional.empty();
        }
        TypeElement element = MapperUtil.asTypeElement(type, types);
        if (element == null) {
            return Optional.empty();
        }
        if (element.getKind() == ElementKind.ENUM) {
            return Optional.of(CodeBlock.of("$T.valueOf($L.asString())", ClassName.get(element), value));
        }
        return switch (element.getQualifiedName().toString()) {
            case "java.lang.String" -> Optional.of(CodeBlock.of("$L.asString()", value));
            case "java.lang.Boolean" -> Optional.of(CodeBlock.of("$L.asBoolean()", value));
            case "java.lang.Integer" -> Optional.of(CodeBlock.of("$L.asInt()", value));
            case "java.lang.Long" -> Optional.of(CodeBlock.of("$L.asLong()", value));
            case "java.lang.Double" -> Optional.of(CodeBlock.of("$L.asDouble()", value));
            case "java.lang.Float" -> Optional.of(CodeBlock.of("(float) $L.asDouble()", value));
            case "java.lang.Short" -> Optional.of(CodeBlock.of("(short) $L.asInt()", value));
            case "java.lang.Byte" -> Optional.of(CodeBlock.of("(byte) $L.asInt()", value));
            case "java.util.UUID" -> Optional.of(CodeBlock.of("$T.fromString($L.asString())", java.util.UUID.class, value));
            case "java.time.LocalDate" -> Optional.of(CodeBlock.of("$L.asLocalDate()", value));
            case "java.time.LocalDateTime" -> Optional.of(CodeBlock.of("$L.asLocalDateTime()", value));
            case "java.time.LocalTime" -> Optional.of(CodeBlock.of("$L.asLocalTime()", value));
            case "java.time.OffsetDateTime" -> Optional.of(CodeBlock.of("$L.asOffsetDateTime()", value));
            case "java.time.ZonedDateTime" -> Optional.of(CodeBlock.of("$L.asZonedDateTime()", value));
            case "java.time.Instant" -> Optional.of(CodeBlock.of("$L.asZonedDateTime().toInstant()", value));
            default -> Optional.empty();
        };
    }

    /**
     * Converts the (non-null) value {@code expr} of the given type into a value the driver accepts, or
     * empty if it can be passed as it is.
     */
    public static Optional<CodeBlock> write(TypeMirror type, CodeBlock expr, Types types) {
        if (type.getKind() != TypeKind.DECLARED) {
            return Optional.empty();
        }
        TypeElement element = MapperUtil.asTypeElement(type, types);
        if (element == null) {
            return Optional.empty();
        }
        if (element.getKind() == ElementKind.ENUM) {
            return Optional.of(CodeBlock.of("$L.name()", expr));
        }
        return switch (element.getQualifiedName().toString()) {
            case "java.util.UUID" -> Optional.of(CodeBlock.of("$L.toString()", expr));
            case "java.time.Instant" -> Optional.of(CodeBlock.of("$T.ofInstant($L, $T.UTC)",
                    java.time.ZonedDateTime.class, expr, java.time.ZoneOffset.class));
            default -> Optional.empty();
        };
    }

    /**
     * True if values of the type can be read and written by this codec.
     */
    public static boolean supports(TypeMirror type, Types types) {
        return read(type, CodeBlock.of("v"), types).isPresent();
    }
}
