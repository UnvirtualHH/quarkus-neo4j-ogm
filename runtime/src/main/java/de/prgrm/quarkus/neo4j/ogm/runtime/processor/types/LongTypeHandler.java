package de.prgrm.quarkus.neo4j.ogm.runtime.processor.types;

public class LongTypeHandler extends AbstractSimpleTypeHandler {
    @Override
    protected String getSupportedType() {
        return "java.lang.Long";
    }

    @Override
    protected String readMethod() {
        return "asLong";
    }
}
