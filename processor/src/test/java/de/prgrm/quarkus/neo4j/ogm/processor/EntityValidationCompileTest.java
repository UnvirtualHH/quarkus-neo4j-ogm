package de.prgrm.quarkus.neo4j.ogm.processor;

import static com.google.common.truth.Truth.assertThat;
import static com.google.testing.compile.CompilationSubject.assertThat;

import javax.tools.JavaFileObject;

import org.junit.jupiter.api.Test;

import com.google.testing.compile.Compilation;

/**
 * Entity shapes the processor rejects with a diagnostic on the offending element, and inheritance.
 */
class EntityValidationCompileTest extends ProcessorTestSupport {

    @Test
    void missingNodeId() {
        JavaFileObject src = source("NoId", """
                @NodeEntity
                public class NoId {
                    private String name;
                """ + accessors("String", "name") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("has no @NodeId field").inFile(src).onLineContaining("public class NoId");
    }

    @Test
    void twoNodeIds() {
        JavaFileObject src = source("TwoIds", """
                @NodeEntity
                public class TwoIds {
                    @NodeId private String id;
                    @NodeId private String otherId;
                """ + accessors("String", "id") + accessors("String", "otherId") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("More than one @NodeId field")
                .inFile(src).onLineContaining("private String otherId;");
    }

    @Test
    void recordIsRejected() {
        JavaFileObject src = source("Rec", """
                @NodeEntity
                public record Rec(@NodeId String id) {}
                """);
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("@NodeEntity is not supported on a record")
                .inFile(src).onLineContaining("public record Rec");
    }

    @Test
    void interfaceIsRejected() {
        JavaFileObject src = source("Iface", """
                @NodeEntity
                public interface Iface {}
                """);
        assertThat(compile(src)).hadErrorContaining("@NodeEntity is not supported on an interface")
                .inFile(src).onLineContaining("public interface Iface");
    }

    @Test
    void enumIsRejected() {
        JavaFileObject src = source("En", """
                @NodeEntity
                public enum En { A }
                """);
        assertThat(compile(src)).hadErrorContaining("@NodeEntity is not supported on an enum")
                .inFile(src).onLineContaining("public enum En");
    }

    @Test
    void abstractClassIsRejected() {
        JavaFileObject src = source("Abstract", """
                @NodeEntity
                public abstract class Abstract {
                    @NodeId private String id;
                """ + accessors("String", "id") + "}");
        assertThat(compile(src)).hadErrorContaining("must not be abstract")
                .inFile(src).onLineContaining("public abstract class Abstract");
    }

    @Test
    void missingNoArgConstructor() {
        JavaFileObject src = source("NoCtor", """
                @NodeEntity
                public class NoCtor {
                    @NodeId private String id;
                    public NoCtor(String id) { this.id = id; }
                """ + accessors("String", "id") + "}");
        assertThat(compile(src)).hadErrorContaining("needs a non-private no-arg constructor")
                .inFile(src).onLineContaining("public class NoCtor");
    }

    @Test
    void privateNoArgConstructor() {
        JavaFileObject src = source("PrivateCtor", """
                @NodeEntity
                public class PrivateCtor {
                    @NodeId private String id;
                    private PrivateCtor() {}
                """ + accessors("String", "id") + "}");
        assertThat(compile(src)).hadErrorContaining("needs a non-private no-arg constructor");
    }

    @Test
    void missingGetter() {
        JavaFileObject src = source("NoGetter", """
                @NodeEntity
                public class NoGetter {
                    @NodeId private String id;
                    private String name;
                    public void setName(String name) { this.name = name; }
                """ + accessors("String", "id") + "}");
        assertThat(compile(src)).hadErrorContaining("Missing getter for field 'name'")
                .inFile(src).onLineContaining("private String name;");
    }

    @Test
    void missingSetter() {
        JavaFileObject src = source("NoSetter", """
                @NodeEntity
                public class NoSetter {
                    @NodeId private String id;
                    private String name;
                    public String getName() { return name; }
                """ + accessors("String", "id") + "}");
        assertThat(compile(src)).hadErrorContaining("Missing setter for field 'name'")
                .inFile(src).onLineContaining("private String name;");
    }

    @Test
    void privateSetterIsMissing() {
        JavaFileObject src = source("PrivateSetter", """
                @NodeEntity
                public class PrivateSetter {
                    @NodeId private String id;
                    private String name;
                    public String getName() { return name; }
                    private void setName(String n) { name = n; }
                """ + accessors("String", "id") + "}");
        assertThat(compile(src)).hadErrorContaining("Missing setter for field 'name'");
    }

    @Test
    void lombokAnnotatedEntitiesAreNotCheckedForAccessors() {
        JavaFileObject lombok = JavaFileObjects("lombok.Data", """
                package lombok;
                public @interface Data {}
                """);
        JavaFileObject src = source("LombokEntity", """
                @lombok.Data
                @NodeEntity
                public class LombokEntity {
                    @NodeId private String id;
                    public String getId() { return id; }
                    public void setId(String id) { this.id = id; }
                    private boolean isActive;
                    public boolean isActive() { return isActive; }
                    public void setActive(boolean a) { isActive = a; }
                }
                """);
        assertCompilesCleanly(compile(lombok, src));
    }

    private static JavaFileObject JavaFileObjects(String name, String body) {
        return com.google.testing.compile.JavaFileObjects.forSourceString(name, body);
    }

    @Test
    void generatedClassNameCollision() {
        JavaFileObject a = source("A", """
                public class A {
                    @NodeEntity(label = "AItem")
                    public static class Item {
                        @NodeId private String id;
                """ + accessors("String", "id") + "}}");
        JavaFileObject b = source("B", """
                public class B {
                    @NodeEntity(label = "BItem")
                    public static class Item {
                        @NodeId private String id;
                """ + accessors("String", "id") + "}}");
        Compilation compilation = compile(a, b);
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("clash with those of test.");
    }

    @Test
    void staticNestedEntityCompiles() {
        JavaFileObject a = source("Outer", """
                public class Outer {
                    @NodeEntity
                    public static class Inner {
                        @NodeId private String id;
                        @Relationship(type = "NEXT") private Inner next;
                """ + accessors("String", "id") + accessors("Inner", "next") + "}}");
        assertCompilesCleanly(compile(a));
    }

    @Test
    void invalidLabel() {
        JavaFileObject src = source("BadLabel", """
                @NodeEntity(label = "Bad Label")
                public class BadLabel {
                    @NodeId private String id;
                """ + accessors("String", "id") + "}");
        assertThat(compile(src)).hadErrorContaining("Invalid label 'Bad Label'")
                .inFile(src).onLineContaining("public class BadLabel");
    }

    @Test
    void invalidRelationshipType() {
        JavaFileObject src = source("BadRel", """
                @NodeEntity
                public class BadRel {
                    @NodeId private String id;
                    @Relationship(type = "KNOWS}]->(x) DETACH DELETE x //") private BadRel friend;
                """ + accessors("String", "id") + accessors("BadRel", "friend") + "}");
        assertThat(compile(src)).hadErrorContaining("Invalid relationship type")
                .inFile(src).onLineContaining("private BadRel friend;");
    }

    @Test
    void invalidPropertyName() {
        JavaFileObject src = source("BadProp", """
                @NodeEntity
                public class BadProp {
                    @NodeId private String id;
                    @Property(name = "first-name") private String name;
                """ + accessors("String", "id") + accessors("String", "name") + "}");
        assertThat(compile(src)).hadErrorContaining("Invalid property name 'first-name'")
                .inFile(src).onLineContaining("private String name;");
    }

    @Test
    void duplicatePropertyName() {
        JavaFileObject src = source("DupProp", """
                @NodeEntity
                public class DupProp {
                    @NodeId private String id;
                    @Property(name = "name") private String first;
                    @Property(name = "name") private String second;
                """ + accessors("String", "id") + accessors("String", "first") + accessors("String", "second")
                + "}");
        assertThat(compile(src)).hadErrorContaining("are both stored as property 'name'")
                .inFile(src).onLineContaining("private String second;");
    }

    @Test
    void inheritedFieldsAreMapped() {
        JavaFileObject base = source("BaseEntity", """
                public abstract class BaseEntity<ID> {
                    @NodeId private ID id;
                    private Instant createdAt;
                    @Relationship(type = "CREATED_BY") private Author createdBy;
                    public ID getId() { return id; }
                    public void setId(ID id) { this.id = id; }
                """ + accessors("Instant", "createdAt") + accessors("Author", "createdBy") + "}");
        JavaFileObject author = source("Author", """
                @NodeEntity
                public class Author extends BaseEntity<String> {
                    private String name;
                """ + accessors("String", "name") + "}");
        JavaFileObject article = source("Article", """
                @NodeEntity
                public class Article extends BaseEntity<UUID> {
                    private String title;
                    private String createdAt; // shadows nothing mapped twice: subclass field wins
                """ + accessors("String", "title") + "}");
        Compilation compilation = compile(base, author, article);
        assertThat(compilation).failed(); // Article.createdAt shadows with a different type but has no accessors
        assertThat(compilation).hadErrorContaining("Missing getter for field 'createdAt'")
                .inFile(article).onLineContaining("private String createdAt;");

        JavaFileObject article2 = source("Article", """
                @NodeEntity
                public class Article extends BaseEntity<UUID> {
                    private String title;
                """ + accessors("String", "title") + "}");
        compilation = compile(base, author, article2);
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "ArticleMapper");
        assertThat(mapper).contains("instance.setId(UUID.fromString(nodeValue.get(\"id\").asString()));");
        assertThat(mapper).contains("instance.setCreatedAt(");
        assertThat(mapper).contains("return Set.of(\"id\", \"createdAt\", \"title\");");
        assertThat(mapper).contains("registry.get(Author.class).toDb(");
        assertThat(mapper).contains("return entity.getId() != null ? entity.getId().toString() : null;");
        assertThat(generated(compilation, "ArticleRelationLoader")).contains("MATCH (n:Article)-[:CREATED_BY]->(m:Author)");
        assertThat(generated(compilation, "AuthorMapper")).contains("instance.setId(nodeValue.get(\"id\").asString());");
    }

    @Test
    void processorNeverCrashesOnBrokenSources() {
        // An unresolvable field type must produce javac's error, not a processor exception.
        JavaFileObject src = source("Broken", """
                @NodeEntity
                public class Broken {
                    @NodeId private String id;
                    @Relationship(type = "X") private DoesNotExist other;
                """ + accessors("String", "id") + "}");
        Compilation compilation = compile(src);
        assertThat(compilation).failed();
        assertThat(compilation.errors().stream().map(d -> d.getMessage(null)).toList().toString())
                .doesNotContain("Internal error");
    }
}
