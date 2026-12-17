package de.prgrm.quarkus.neo4j.ogm.processor;

import static com.google.common.truth.Truth.assertThat;
import static com.google.testing.compile.CompilationSubject.assertThat;

import javax.tools.JavaFileObject;

import org.junit.jupiter.api.Test;

import com.google.testing.compile.Compilation;

/**
 * Relationship fields: collection kinds, targets and ambiguities.
 */
class RelationshipCompileTest extends ProcessorTestSupport {

    private static JavaFileObject target(String name, String repositoryType) {
        return source(name, """
                @NodeEntity
                @GenerateRepository(RepositoryType.%s)
                public class %s {
                    @NodeId private String id;
                """.formatted(repositoryType, name) + accessors("String", "id") + "}");
    }

    @Test
    void setCollectionAndWildcardRelationships() {
        JavaFileObject src = source("Hub", """
                @NodeEntity
                public class Hub {
                    @NodeId private String id;
                    @Relationship(type = "HAS_SET") private Set<Spoke> set;
                    @Relationship(type = "HAS_COLLECTION") private Collection<Spoke> collection;
                    @Relationship(type = "HAS_LIST") private List<? extends Spoke> wildcard;
                    @Relationship(type = "HAS_DESIGN", mode = RelationshipMode.DESIGN_ONLY) private Set<Spoke> design;
                """ + accessors("String", "id") + accessors("Set<Spoke>", "set")
                + accessors("Collection<Spoke>", "collection") + accessors("List<? extends Spoke>", "wildcard")
                + accessors("Set<Spoke>", "design") + "}");
        Compilation compilation = compile(src, target("Spoke", "BOTH"));
        assertCompilesCleanly(compilation);
        String mapper = generated(compilation, "HubMapper");
        assertThat(mapper).contains("entity.setSet(new LinkedHashSet<>());");
        assertThat(mapper).contains("entity.setCollection(new ArrayList<>());");
        assertThat(mapper).contains("ArrayList<Spoke> _items = entity.getWildcard() == null");
        assertThat(mapper).contains("LinkedHashSet<Spoke> _relItems = new LinkedHashSet<>();");
        String loader = generated(compilation, "HubRelationLoader");
        assertThat(loader).contains("entity.setSet(new LinkedHashSet<>(items));");
        assertThat(loader).contains("entity.setCollection(new ArrayList<>(items));");
        assertThat(loader).contains("entity.setWildcard(new ArrayList<>(items));");
        assertThat(generated(compilation, "HubReactiveRelationLoader")).contains("queryRelated(");
    }

    @Test
    void ambiguousRelationshipMapping() {
        JavaFileObject src = source("Twice", """
                @NodeEntity
                public class Twice {
                    @NodeId private String id;
                    @Relationship(type = "LIKES") private List<Spoke> first;
                    @Relationship(type = "LIKES") private Spoke second;
                """ + accessors("String", "id") + accessors("List<Spoke>", "first") + accessors("Spoke", "second")
                + "}");
        Compilation compilation = compile(src, target("Spoke", "BOTH"));
        assertThat(compilation).hadErrorContaining("Ambiguous relationship mapping")
                .inFile(src).onLineContaining("private Spoke second;");
    }

    @Test
    void sameTypeDifferentDirectionIsFine() {
        JavaFileObject src = source("Node", """
                @NodeEntity
                public class Node {
                    @NodeId private String id;
                    @Relationship(type = "PARENT", direction = Direction.OUTGOING) private Node parent;
                    @Relationship(type = "PARENT", direction = Direction.INCOMING) private List<Node> children;
                """ + accessors("String", "id") + accessors("Node", "parent") + accessors("List<Node>", "children")
                + "}");
        assertCompilesCleanly(compile(src));
    }

    @Test
    void targetMustBeANodeEntity() {
        JavaFileObject src = source("Owner", """
                @NodeEntity
                public class Owner {
                    @NodeId private String id;
                    @Relationship(type = "OWNS") private List<String> things;
                """ + accessors("String", "id") + accessors("List<String>", "things") + "}");
        assertThat(compile(src)).hadErrorContaining("java.lang.String of relationship field 'things' is not a @NodeEntity")
                .inFile(src).onLineContaining("private List<String> things;");
    }

    @Test
    void targetMustProvideTheRepositoryKind() {
        JavaFileObject src = source("Blocking", """
                @NodeEntity
                @GenerateRepository(RepositoryType.BLOCKING)
                public class Blocking {
                    @NodeId private String id;
                    @Relationship(type = "USES") private ReactiveOnly target;
                """ + accessors("String", "id") + accessors("ReactiveOnly", "target") + "}");
        Compilation compilation = compile(src, target("ReactiveOnly", "REACTIVE"));
        assertThat(compilation).hadErrorContaining("needs a blocking repository of ReactiveOnly")
                .inFile(src).onLineContaining("private ReactiveOnly target;");
    }

    @Test
    void bothNeedsBothKinds() {
        JavaFileObject src = source("Dual", """
                @NodeEntity
                public class Dual {
                    @NodeId private String id;
                    @Relationship(type = "USES") private Set<BlockingOnly> targets;
                    @Relationship(type = "SEES", mode = RelationshipMode.DESIGN_ONLY) private BlockingOnly seen;
                """ + accessors("String", "id") + accessors("Set<BlockingOnly>", "targets")
                + accessors("BlockingOnly", "seen") + "}");
        Compilation compilation = compile(src, target("BlockingOnly", "BLOCKING"));
        assertThat(compilation).hadErrorContaining("needs a reactive repository of BlockingOnly")
                .inFile(src).onLineContaining("private Set<BlockingOnly> targets;");
        assertThat(compilation).hadErrorCount(1); // DESIGN_ONLY needs no repository
    }

    @Test
    void rawCollectionIsAnError() {
        JavaFileObject src = source("Raw", """
                @NodeEntity
                public class Raw {
                    @NodeId private String id;
                    @SuppressWarnings("rawtypes")
                    @Relationship(type = "X") private List items;
                """ + accessors("String", "id") + accessors("List", "items") + "}");
        assertThat(compile(src)).hadErrorContaining("Cannot determine the target entity of relationship field 'items'")
                .inFile(src).onLineContaining("private List items;");
    }

    @Test
    void otherContainerIsAnError() {
        JavaFileObject src = source("Queued", """
                @NodeEntity
                public class Queued {
                    @NodeId private String id;
                    @Relationship(type = "X") private ArrayList<Queued> items;
                """ + accessors("String", "id") + accessors("ArrayList<Queued>", "items") + "}");
        assertThat(compile(src)).hadErrorContaining("use List, Set or Collection")
                .inFile(src).onLineContaining("private ArrayList<Queued> items;");
    }

    @Test
    void relationshipListsAreNeverProperties() {
        JavaFileObject src = source("Person", """
                @NodeEntity
                public class Person {
                    @NodeId private String id;
                    @Relationship(type = "KNOWS") private List<Person> friends;
                """ + accessors("String", "id") + accessors("List<Person>", "friends") + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        assertThat(generated(compilation, "PersonMapper")).doesNotContain("properties.put(\"friends\"");
    }

    @Test
    void undirectedLoadsAreDistinct() {
        JavaFileObject src = source("Peer", """
                @NodeEntity
                public class Peer {
                    @NodeId private String id;
                    @Relationship(type = "PEER", direction = Direction.BOTH) private List<Peer> peers;
                    @Relationship(type = "LINK", direction = Direction.UNDIRECTED) private List<Peer> links;
                    @Relationship(type = "NEXT") private Peer next;
                """ + accessors("String", "id") + accessors("List<Peer>", "peers") + accessors("List<Peer>", "links")
                + accessors("Peer", "next") + "}");
        Compilation compilation = compile(src);
        assertCompilesCleanly(compilation);
        String loader = generated(compilation, "PeerRelationLoader");
        assertThat(loader)
                .contains("MATCH (n:Peer)-[:PEER]-(m:Peer) WHERE n.id IN $ids RETURN DISTINCT 0 AS __f, n.id AS __src");
        assertThat(loader)
                .contains("MATCH (n:Peer)-[:LINK]-(m:Peer) WHERE n.id IN $ids RETURN DISTINCT 1 AS __f, n.id AS __src");
        assertThat(loader).contains("MATCH (n:Peer)-[:NEXT]->(m:Peer) WHERE n.id IN $ids RETURN 2 AS __f, n.id AS __src");
        // all fields of a level in one query
        assertThat(loader).contains("queryRelated(runner, queries, ids)");
    }
}
