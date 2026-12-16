package de.prgrm.quarkus.neo4j.ogm.processor;

import static com.google.common.truth.Truth.assertThat;
import static com.google.testing.compile.CompilationSubject.assertThat;

import javax.tools.JavaFileObject;

import org.junit.jupiter.api.Test;

import com.google.testing.compile.Compilation;

/**
 * Property types: which are mapped, how, and which are rejected or reported.
 */
class TypeHandlingCompileTest extends ProcessorTestSupport {

    @Test
    void listSetAndCollectionPropertiesAreReadTyped() {
        JavaFileObject src = source("Tagged", """
                @NodeEntity
                public class Tagged {
                    @NodeId private String id;
                    private List<String> names;
                    private List<Long> numbers;
                    private Set<String> tags;
                    private Collection<Integer> counts;
                    private List<Float> ratios;
                    private List<UUID> uuids;
                    private List<Kind> kinds;
                    private List<Instant> instants;
                    public enum Kind { A, B }
                """ + accessors("String", "id") + accessors("List<String>", "names")
                + accessors("List<Long>", "numbers") + accessors("Set<String>", "tags")
                + accessors("Collection<Integer>", "counts") + accessors("List<Float>", "ratios")
                + accessors("List<UUID>", "uuids") + accessors("List<Kind>", "kinds")
                + accessors("List<Instant>", "instants") + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "TaggedMapper");
        assertThat(mapper).contains("new ArrayList<>(nodeValue.get(\"names\").asList(__v -> __v.asString()))");
        assertThat(mapper).contains("asList(__v -> __v.asLong())");
        assertThat(mapper).contains("new LinkedHashSet<>(nodeValue.get(\"tags\").asList(__v -> __v.asString()))");
        assertThat(mapper).contains("asList(__v -> __v.asInt())");
        assertThat(mapper).contains("asList(__v -> (float) __v.asDouble())");
        assertThat(mapper).contains("UUID.fromString(__v.asString())");
        assertThat(mapper).contains("Tagged.Kind.valueOf(__v.asString())");
        assertThat(mapper).contains("properties.put(\"names\", entity.getNames());");
        assertThat(mapper).contains("entity.getKinds().stream().map(__e -> __e == null ? null : __e.name()).toList()");
    }

    @Test
    void mapFieldIsAnError() {
        JavaFileObject src = source("WithMap", """
                @NodeEntity
                public class WithMap {
                    @NodeId private String id;
                    private Map<String, String> attributes;
                """ + accessors("String", "id") + accessors("Map<String, String>", "attributes") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("cannot be stored as a node property")
                .inFile(src).onLineContaining("private Map<String, String> attributes;");
        assertThat(compilation).hadErrorContaining("@Convert");
    }

    @Test
    void transientMapIsFine() {
        JavaFileObject src = source("WithTransientMap", """
                @NodeEntity
                public class WithTransientMap {
                    @NodeId private String id;
                    @Transient private Map<String, String> a;
                    private transient Map<String, String> b;
                """ + accessors("String", "id") + "}");
        assertCompilesCleanly(compile(src));
    }

    @Test
    void unsupportedTypeInImplicitModeIsAWarning() {
        JavaFileObject src = source("WithObject", """
                @NodeEntity
                public class WithObject {
                    @NodeId private String id;
                    private StringBuilder buffer;
                """ + accessors("String", "id") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).succeeded();
        assertThat(compilation).hadWarningContaining(
                "is not persisted: unsupported type java.lang.StringBuilder; annotate with @Transient or @Convert")
                .inFile(src).onLineContaining("private StringBuilder buffer;");
        assertThat(generated(compilation, "WithObjectMapper")).doesNotContain("buffer");
    }

    @Test
    void unsupportedTypeWithPropertyAnnotationIsAnError() {
        JavaFileObject src = source("WithExplicit", """
                @NodeEntity
                public class WithExplicit {
                    @NodeId private String id;
                    @Property(name = "buf") private StringBuilder buffer;
                """ + accessors("String", "id") + accessors("StringBuilder", "buffer") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("unsupported type java.lang.StringBuilder")
                .inFile(src).onLineContaining("private StringBuilder buffer;");
    }

    @Test
    void unsupportedTypeInExplicitModeWithoutAnnotationIsIgnored() {
        JavaFileObject src = source("Explicit", """
                @NodeEntity(fieldMappingStrategy = FieldMappingStrategy.EXPLICIT)
                public class Explicit {
                    @NodeId private String id;
                    private StringBuilder buffer;
                    private String notMapped;
                """ + accessors("String", "id") + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        assertThat(generated(compilation, "ExplicitMapper")).doesNotContain("notMapped");
    }

    @Test
    void twoUuidFieldsCompile() {
        JavaFileObject src = source("TwoUuids", """
                @NodeEntity
                public class TwoUuids {
                    @NodeId @GeneratedValue private UUID id;
                    private UUID other;
                    @GeneratedValue private UUID token;
                """ + accessors("UUID", "id") + accessors("UUID", "other") + accessors("UUID", "token") + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "TwoUuidsMapper");
        assertThat(mapper).contains("if (entity.getId() != null) properties.put(\"id\", ");
        assertThat(mapper)
                .contains("properties.put(\"other\", entity.getOther() == null ? null : entity.getOther().toString());");
        assertThat(mapper).contains("entity.setToken(UUID.randomUUID());");
    }

    @Test
    void staticAndTransientFieldsAreIgnored() {
        JavaFileObject src = source("WithStatics", """
                @NodeEntity
                public class WithStatics implements java.io.Serializable {
                    private static final long serialVersionUID = 1L;
                    public static String DEFAULT_NAME = "x";
                    @NodeId private String id;
                    private transient String cache;
                """ + accessors("String", "id") + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "WithStaticsMapper");
        assertThat(mapper).doesNotContain("serialVersionUID");
        assertThat(mapper).doesNotContain("DEFAULT_NAME");
        assertThat(mapper).doesNotContain("cache");
    }

    @Test
    void booleanIsGettersAndLombokStyleIsFields() {
        JavaFileObject src = source("Flags", """
                @NodeEntity
                public class Flags {
                    @NodeId private String id;
                    private boolean active;
                    private boolean isDeleted;
                    private Boolean visible;
                    private boolean isLegacy;
                    public boolean isActive() { return active; }
                    public void setActive(boolean v) { active = v; }
                    public boolean isDeleted() { return isDeleted; }
                    public void setDeleted(boolean v) { isDeleted = v; }
                    public Boolean getVisible() { return visible; }
                    public void setVisible(Boolean v) { visible = v; }
                    public boolean isIsLegacy() { return isLegacy; }
                    public void setIsLegacy(boolean v) { isLegacy = v; }
                """ + accessors("String", "id") + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "FlagsMapper");
        assertThat(mapper).contains("properties.put(\"active\", entity.isActive());");
        assertThat(mapper).contains("properties.put(\"isDeleted\", entity.isDeleted());");
        assertThat(mapper).contains("instance.setDeleted(");
        assertThat(mapper).contains("properties.put(\"visible\", entity.getVisible());");
        assertThat(mapper).contains("properties.put(\"isLegacy\", entity.isIsLegacy());");
        assertThat(mapper).contains("instance.setIsLegacy(");
    }

    @Test
    void floatShortByteCharAndTimeTypes() {
        JavaFileObject src = source("Numbers", """
                @NodeEntity
                public class Numbers {
                    @NodeId private String id;
                    private float f;
                    private short s;
                    private Byte b;
                    private char c;
                    private ZonedDateTime zoned;
                    private LocalTime time;
                    private OffsetDateTime offset;
                """ + accessors("String", "id") + accessors("float", "f") + accessors("short", "s")
                + accessors("Byte", "b") + accessors("char", "c") + accessors("ZonedDateTime", "zoned")
                + accessors("LocalTime", "time") + accessors("OffsetDateTime", "offset") + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "NumbersMapper");
        assertThat(mapper).contains("instance.setF((float) nodeValue.get(\"f\").asDouble());");
        assertThat(mapper).contains("instance.setS((short) nodeValue.get(\"s\").asInt());");
        assertThat(mapper).contains("instance.setB((byte) nodeValue.get(\"b\").asInt());");
        assertThat(mapper).contains("if (!_c.isEmpty())");
        assertThat(mapper).contains("asZonedDateTime()");
        assertThat(mapper).contains("asLocalTime()");
        assertThat(mapper).contains("instance.setOffset(nodeValue.get(\"offset\").asOffsetDateTime());");
        assertThat(mapper).contains("properties.put(\"offset\", entity.getOffset());");
    }

    @Test
    void nullValuesArePutSoThatUpdatesRemoveThem() {
        JavaFileObject src = source("Nullable", """
                @NodeEntity
                public class Nullable {
                    @NodeId private Long id;
                    private Kind kind;
                    private UUID ref;
                    private de.prgrm.quarkus.neo4j.ogm.runtime.model.GeoPoint location;
                    @Convert(UpperConverter.class) private String code;
                    public enum Kind { A }
                """ + accessors("Long", "id") + accessors("Kind", "kind") + accessors("UUID", "ref")
                + accessors("de.prgrm.quarkus.neo4j.ogm.runtime.model.GeoPoint", "location")
                + accessors("String", "code") + "}");
        JavaFileObject converter = source("UpperConverter", """
                public class UpperConverter implements AttributeConverter<String, String> {
                    public String toGraphProperty(String v) { return v.toUpperCase(); }
                    public String toEntityAttribute(String v) { return v.toLowerCase(); }
                }
                """);
        Compilation compilation = compile(src, converter);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "NullableMapper");
        assertThat(mapper).contains("if (entity.getId() != null) properties.put(\"id\", entity.getId());");
        assertThat(mapper).contains("properties.put(\"kind\", entity.getKind() == null ? null : entity.getKind().name());");
        assertThat(mapper).contains("properties.put(\"ref\", entity.getRef() == null ? null : ");
        assertThat(mapper).contains("properties.put(\"location\", entity.getLocation() == null ? null : ");
        assertThat(mapper).contains("properties.put(\"code\", entity.getCode() == null ? null : ");
    }

    @Test
    void converterWithNonStringGraphType() {
        JavaFileObject src = source("Money", """
                @NodeEntity
                public class Money {
                    @NodeId private String id;
                    @Convert(CentsConverter.class) private java.math.BigDecimal amount;
                    @Convert(FlagConverter.class) private String flag;
                """ + accessors("String", "id") + accessors("java.math.BigDecimal", "amount")
                + accessors("String", "flag") + "}");
        JavaFileObject cents = source("CentsConverter", """
                public class CentsConverter implements AttributeConverter<java.math.BigDecimal, Long> {
                    public Long toGraphProperty(java.math.BigDecimal v) { return v.movePointRight(2).longValue(); }
                    public java.math.BigDecimal toEntityAttribute(Long v) { return java.math.BigDecimal.valueOf(v, 2); }
                }
                """);
        JavaFileObject flag = source("FlagConverter", """
                public class FlagConverter extends BaseFlagConverter {}
                abstract class BaseFlagConverter implements AttributeConverter<String, Boolean> {
                    public Boolean toGraphProperty(String v) { return "y".equals(v); }
                    public String toEntityAttribute(Boolean v) { return v ? "y" : "n"; }
                }
                """);
        Compilation compilation = compile(src, cents, flag);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "MoneyMapper");
        assertThat(mapper).contains("toEntityAttribute(nodeValue.get(\"amount\").asLong())");
        assertThat(mapper).contains("toEntityAttribute(nodeValue.get(\"flag\").asBoolean())");
    }

    @Test
    void converterWithUnsupportedGraphTypeIsAnError() {
        JavaFileObject src = source("Weird", """
                @NodeEntity
                public class Weird {
                    @NodeId private String id;
                    @Convert(BufferConverter.class) private String text;
                """ + accessors("String", "id") + accessors("String", "text") + "}");
        JavaFileObject converter = source("BufferConverter", """
                public class BufferConverter implements AttributeConverter<String, StringBuilder> {
                    public StringBuilder toGraphProperty(String v) { return new StringBuilder(v); }
                    public String toEntityAttribute(StringBuilder v) { return v.toString(); }
                }
                """);
        Compilation compilation = compile(src, converter);
        assertThat(compilation).hadErrorContaining("unsupported graph type java.lang.StringBuilder")
                .inFile(src).onLineContaining("private String text;");
    }

    @Test
    void convertOnNodeIdIsAnError() {
        JavaFileObject src = source("ConvertedId", """
                @NodeEntity
                public class ConvertedId {
                    @NodeId @Convert(UpperConverter.class) private String id;
                """ + accessors("String", "id") + "}");
        JavaFileObject converter = source("UpperConverter", """
                public class UpperConverter implements AttributeConverter<String, String> {
                    public String toGraphProperty(String v) { return v.toUpperCase(); }
                    public String toEntityAttribute(String v) { return v.toLowerCase(); }
                }
                """);
        Compilation compilation = compile(src, converter);
        assertThat(compilation).hadErrorContaining("@Convert is not supported on the @NodeId field 'id'")
                .inFile(src).onLineContaining("private String id;");
    }

    @Test
    void generatedValueOnNonUuidIsAnError() {
        JavaFileObject src = source("LongGenerated", """
                @NodeEntity
                public class LongGenerated {
                    @NodeId @GeneratedValue private Long id;
                """ + accessors("Long", "id") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("only UUID values can be generated")
                .inFile(src).onLineContaining("private Long id;");
    }

    @Test
    void generatedValueOnPrimitiveIdIsAnError() {
        JavaFileObject src = source("PrimitiveGenerated", """
                @NodeEntity
                public class PrimitiveGenerated {
                    @NodeId @GeneratedValue private long id;
                """ + accessors("long", "id") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("@GeneratedValue is not supported on primitive field 'id'")
                .inFile(src).onLineContaining("private long id;");
    }

    @Test
    void sequenceStrategyIsAnError() {
        JavaFileObject src = source("Sequenced", """
                @NodeEntity
                public class Sequenced {
                    @NodeId @GeneratedValue(strategy = GeneratedValue.Strategy.SEQUENCE) private UUID id;
                """ + accessors("UUID", "id") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("@GeneratedValue(strategy = SEQUENCE) is not supported")
                .inFile(src).onLineContaining("private UUID id;");
    }

    @Test
    void enumReadFailuresNameEntityFieldAndValue() {
        JavaFileObject src = source("Coloured", """
                @NodeEntity
                public class Coloured {
                    @NodeId private String id;
                    private Colour colour;
                    @Enumerated(EnumType.ORDINAL) private Colour shade;
                    public enum Colour { RED }
                """ + accessors("String", "id") + accessors("Colour", "colour") + accessors("Colour", "shade")
                + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "ColouredMapper");
        assertThat(mapper)
                .contains("throw new IllegalStateException(\"Cannot map test.Coloured.colour: stored value '\" + _colour");
        assertThat(mapper)
                .contains("throw new IllegalStateException(\"Cannot map test.Coloured.shade: stored ordinal \" + _shade");
    }

    @Test
    void propertyNamesAreGenerated() {
        JavaFileObject src = source("Named", """
                @NodeEntity
                public class Named {
                    @NodeId private String id;
                    @Property(name = "full_name") private String name;
                    @Relationship(type = "KNOWS") private List<Named> friends;
                """ + accessors("String", "id") + accessors("String", "name") + accessors("List<Named>", "friends")
                + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        assertThat(generated(compilation, "NamedMapper")).contains("return Set.of(\"id\", \"full_name\");");
    }
}
