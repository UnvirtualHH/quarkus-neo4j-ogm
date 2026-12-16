package de.prgrm.quarkus.neo4j.ogm.it.mapping;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.Article;
import de.prgrm.quarkus.neo4j.ogm.it.model.ArticleBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.ArticleBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.Topic;
import io.quarkus.test.junit.QuarkusTest;

/**
 * An entity whose {@code @NodeId} and audit fields live in a generic superclass, with a {@code Set}
 * relationship.
 */
@QuarkusTest
public class InheritanceTest {

    @Inject
    ArticleBaseRepository articles;

    @Inject
    ArticleBaseReactiveRepository reactiveArticles;

    @Inject
    Driver driver;

    @BeforeEach
    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n) WHERE n:Article OR n:Topic DETACH DELETE n").consume();
        }
    }

    @Test
    void inheritedFieldsAreStoredAndLoaded() {
        Article a = new Article();
        a.setTitle("Graphs");
        a.setCreatedAt(Instant.parse("2026-12-16T08:00:00Z"));
        a.setCreatedBy("fh");
        a.setTopics(new LinkedHashSet<>(List.of(new Topic("neo4j"), new Topic("java"))));

        Article created = articles.create(a);
        assertNotNull(a.getId(), "@GeneratedValue id from the superclass");
        assertEquals(a.getId(), created.getId());

        try (Session s = driver.session()) {
            var r = s.run("MATCH (n:Article {id: $id}) RETURN n.created_by AS by, n.createdAt AS at",
                    java.util.Map.of("id", a.getId().toString())).single();
            assertEquals("fh", r.get("by").asString());
            assertFalse(r.get("at").isNull());
        }

        Article loaded = articles.findById(a.getId());
        assertEquals("Graphs", loaded.getTitle());
        assertEquals(a.getCreatedAt(), loaded.getCreatedAt());
        assertEquals("fh", loaded.getCreatedBy());
        assertInstanceOf(Set.class, loaded.getTopics());
        assertEquals(Set.of(new Topic("neo4j"), new Topic("java")), loaded.getTopics());

        Article reactive = reactiveArticles.findById(a.getId()).await().indefinitely();
        assertEquals(Set.of(new Topic("neo4j"), new Topic("java")), reactive.getTopics());
    }

    @Test
    void setRelationshipCanShrink() {
        Article a = new Article();
        a.setTitle("Sets");
        a.setTopics(new LinkedHashSet<>(List.of(new Topic("a"), new Topic("b"))));
        articles.create(a);

        Article loaded = articles.findById(a.getId());
        loaded.setTopics(new LinkedHashSet<>(List.of(new Topic("b"))));
        articles.update(loaded);

        assertEquals(Set.of(new Topic("b")), articles.findById(a.getId()).getTopics());
    }
}
