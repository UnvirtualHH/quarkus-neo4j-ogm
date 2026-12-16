package de.prgrm.quarkus.neo4j.ogm.processor;

import static com.google.common.truth.Truth.assertThat;
import static com.google.testing.compile.CompilationSubject.assertThat;

import javax.tools.JavaFileObject;

import org.junit.jupiter.api.Test;

import com.google.testing.compile.Compilation;

/**
 * Generated {@code @Query} methods.
 */
class QueryCompileTest extends ProcessorTestSupport {

    private static JavaFileObject entity(String queries) {
        return source("Item", """
                @NodeEntity
                @Queries({
                %s
                })
                public class Item {
                    @NodeId private String id;
                    private Kind kind;
                    private long size;
                    public enum Kind { A, B }
                """.formatted(queries) + accessors("String", "id") + accessors("Kind", "kind")
                + accessors("long", "size") + "}");
    }

    @Test
    void javaKeywordsAndInternalNamesAsCypherParameters() {
        Compilation compilation = compile(
                entity("""
                        @Query(name = "byKeywords", cypher = "MATCH (n:Item) WHERE n.a = $class AND n.b = $new AND n.c = $default RETURN n", returnType = ReturnType.LIST),
                        @Query(name = "byInternals", cypher = "MATCH (n:Item) WHERE n.a = $query AND n.b = $r AND n.c = $__cypher AND n.d = $__record RETURN n", returnType = ReturnType.LIST),
                        @Query(name = "countByQuery", cypher = "MATCH (n:Item) WHERE n.a = $query RETURN count(n)", returnType = ReturnType.LONG)
                        """));
        assertCompilesCleanly(compilation);
        String repo = generated(compilation, "ItemBaseRepository");
        assertThat(repo).contains("byKeywords(Object class_, Object new_, Object default_)");
        assertThat(repo).contains("\"class\", class_, \"new\", new_, \"default\", default_");
        assertThat(repo).contains("byInternals(Object query, Object r, Object p__cypher, Object p__record)");
        assertThat(repo).contains("\"__cypher\", p__cypher");
        assertThat(repo).contains("String __cypher = ");
        assertThat(generated(compilation, "ItemBaseReactiveRepository")).contains("Object class_");
    }

    @Test
    void scalarWriteQueriesUseWriteTransactions() {
        Compilation compilation = compile(
                entity("""
                        @Query(name = "touchAll", cypher = "MATCH (n:Item) SET n.touched = true RETURN count(n)", returnType = ReturnType.LONG),
                        @Query(name = "countAll", cypher = "MATCH (n:Item) RETURN count(n)", returnType = ReturnType.LONG),
                        @Query(name = "anyOfKind", cypher = "MATCH (n:Item) WHERE n.kind = $kind RETURN true LIMIT 1", returnType = ReturnType.BOOLEAN),
                        @Query(name = "nameOf", cypher = "MATCH (n:Item {id: $id}) RETURN n.name", returnType = ReturnType.STRING)
                        """));
        assertCompilesCleanly(compilation);
        String repo = generated(compilation, "ItemBaseRepository");
        assertThat(repo).contains("public long touchAll()");
        assertThat(repo).contains(
                "Long __value = executeScalar(__cypher, Map.of(), __record -> __record.get(0).isNull() ? null : __record.get(0).asLong());");
        assertThat(repo).contains("return __value == null ? 0L : __value;");
        assertThat(repo).contains("Long __value = queryScalar(__cypher");
        assertThat(repo).contains("public boolean anyOfKind(Item.Kind kind)");
        assertThat(repo).contains("\"kind\", (kind == null ? null : kind.name())");
        assertThat(repo).contains("return __value == null ? false : __value;");
        assertThat(repo).contains("__record.get(0).isNull() ? null : __record.get(0).asString()");
        String reactive = generated(compilation, "ItemBaseReactiveRepository");
        assertThat(reactive).contains(
                "return executeScalar(__cypher, Map.of(), __record -> __record.get(0).isNull() ? 0L : __record.get(0).asLong()).onItem().ifNull().continueWith(0L);");
    }

    @Test
    void voidQueriesAreExecutedWithoutMapping() {
        Compilation compilation = compile(entity("""
                @Query(name = "countVoid", cypher = "MATCH (n:Item) RETURN count(n)", returnType = ReturnType.VOID),
                @Query(name = "txVoid", cypher = "MATCH (n:Item) RETURN n", returnType = ReturnType.VOID, transactional = true)
                """));
        assertCompilesCleanly(compilation);
        String repo = generated(compilation, "ItemBaseRepository");
        assertThat(repo).contains("public void countVoid() {");
        assertThat(repo).contains("execute(__cypher, Map.of());");
        assertThat(repo).doesNotContain("executeQuery");
        assertThat(generated(compilation, "ItemBaseReactiveRepository")).contains("return execute(__cypher, Map.of());");
    }

    @Test
    void projectionsHandleNullPrimitivesEnumsAndLists() {
        JavaFileObject projection = source("ItemView", """
                public record ItemView(String id, long size, int rank, boolean flag, char initial, Item.Kind kind,
                        List<String> tags, Set<Long> numbers, Double ratio) {}
                """);
        JavaFileObject dto = source("ItemDto", """
                public class ItemDto {
                    private long size;
                    private Item.Kind kind;
                    private List<String> tags;
                """ + accessors("long", "size") + accessors("Item.Kind", "kind") + accessors("List<String>", "tags")
                + "}");
        Compilation compilation = compile(projection, dto,
                entity("""
                        @Query(name = "view", cypher = "MATCH (n:Item) RETURN n.id AS id", resultClass = ItemView.class),
                        @Query(name = "views", cypher = "MATCH (n:Item) RETURN n.id AS id", returnType = ReturnType.LIST, resultClass = ItemView.class),
                        @Query(name = "dto", cypher = "MATCH (n:Item) RETURN n.size AS size", resultClass = ItemDto.class)
                        """));
        assertCompilesCleanly(compilation);
        String repo = generated(compilation, "ItemBaseRepository");
        assertThat(repo).contains("(__record.get(\"size\").isNull() ? 0L : __record.get(\"size\").asLong())");
        assertThat(repo).contains("(__record.get(\"flag\").isNull() ? false : __record.get(\"flag\").asBoolean())");
        assertThat(repo).contains("Item.Kind.valueOf(__record.get(\"kind\").asString())");
        assertThat(repo).contains("new ArrayList<>(__record.get(\"tags\").asList(__v -> __v.asString()))");
        assertThat(repo).contains("new LinkedHashSet<>(__record.get(\"numbers\").asList(__v -> __v.asLong()))");
        assertThat(repo)
                .contains("__result.setSize((__record.get(\"size\").isNull() ? 0L : __record.get(\"size\").asLong()));");
    }

    @Test
    void queryNameClashingWithBaseRepositoryMethod() {
        JavaFileObject src = entity("""
                @Query(name = "count", cypher = "MATCH (n:Item) RETURN count(n)", returnType = ReturnType.LONG)
                """);
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("@Query name 'count' clashes with a method of the generated base repository")
                .inFile(src).onLineContaining("public class Item");
    }

    @Test
    void queryNameClashingWithFindById() {
        JavaFileObject src = entity("""
                @Query(name = "findById", cypher = "MATCH (n:Item {id: $id}) RETURN n")
                """);
        assertThat(compile(src)).hadErrorContaining("@Query name 'findById' clashes");
    }

    @Test
    void duplicateAndInvalidQueryNames() {
        JavaFileObject src = entity("""
                @Query(name = "a", cypher = "MATCH (n:Item) RETURN n"),
                @Query(name = "a", cypher = "MATCH (n:Item) RETURN n"),
                @Query(name = "not valid", cypher = "MATCH (n:Item) RETURN n")
                """);
        Compilation compilation = compile(src);
        assertThat(compilation).hadErrorContaining("Duplicate @Query name 'a'");
        assertThat(compilation).hadErrorContaining("@Query name 'not valid' is not a valid Java method name");
    }
}
