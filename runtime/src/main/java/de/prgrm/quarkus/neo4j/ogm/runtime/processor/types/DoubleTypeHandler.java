package de.prgrm.quarkus.neo4j.ogm.runtime.processor.types;

public class DoubleTypeHandler extends AbstractSimpleTypeHandler {
    @Override
    protected String getSupportedType() {
        return "java.lang.Double";
    }

    @Override
    protected String readMethod() {
        return "asDouble";
    }
}
