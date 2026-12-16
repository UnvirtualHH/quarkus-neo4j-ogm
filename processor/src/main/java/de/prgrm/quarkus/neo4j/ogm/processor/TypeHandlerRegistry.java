package de.prgrm.quarkus.neo4j.ogm.processor;

import java.util.List;
import java.util.Optional;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import de.prgrm.quarkus.neo4j.ogm.processor.types.*;

public class TypeHandlerRegistry {

    private static final List<TypeHandler> handlers = List.of(
            // ConverterTypeHandler must be first to check for @Convert annotation
            // before other type-based handlers
            new ConverterTypeHandler(),
            new SimpleValueTypeHandler(),
            new EnumTypeHandler(),
            new CharTypeHandler(),
            new UUIDTypeHandler(),
            new InstantTypeHandler(),
            new CollectionTypeHandler(),
            new GeoPointTypeHandler(),
            new PointTypeHandler(),
            new ByteArrayTypeHandler());

    private static Types types;
    private static Elements elements;

    public static void init(ProcessingEnvironment env) {
        types = env.getTypeUtils();
        elements = env.getElementUtils();
    }

    /** The type utilities of the current processing environment. */
    public static Types types() {
        return types;
    }

    /** The element utilities of the current processing environment. */
    public static Elements elements() {
        return elements;
    }

    public static Optional<TypeHandler> findHandler(VariableElement field, Types types, Elements elements) {
        return handlers.stream().filter(h -> h.supports(field, types, elements)).findFirst();
    }

    public static Optional<TypeHandler> findHandler(VariableElement field) {
        return findHandler(field, types, elements);
    }

    public static Optional<TypeHandler> findHandler(String fqcn) {
        return handlers.stream().filter(h -> h.supportsType(fqcn)).findFirst();
    }
}
