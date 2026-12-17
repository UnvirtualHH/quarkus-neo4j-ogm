package de.prgrm.quarkus.neo4j.ogm.it.relationship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.it.model.tree.TreeA;
import de.prgrm.quarkus.neo4j.ogm.it.model.tree.TreeABaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.tree.TreeABaseRepository;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;

/**
 * With {@code quarkus.neo4j-ogm.load-relationships-in-one-query=false} relationships load level by level, also
 * where they could load in one query, and load the same.
 */
@QuarkusTest
@TestProfile(RelationTreeDisabledTest.Disabled.class)
class RelationTreeDisabledTest {

    public static class Disabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("quarkus.neo4j-ogm.load-relationships-in-one-query", "false");
        }
    }

    @Inject
    Driver driver;

    @Inject
    TreeABaseRepository as;

    @Inject
    TreeABaseReactiveRepository reactiveAs;

    @AfterEach
    void clean() {
        try (Session s = driver.session()) {
            s.run("MATCH (n) WHERE n:TreeA OR n:TreeB OR n:TreeC OR n:TreeD OR n:TreeE DETACH DELETE n").consume();
        }
    }

    @Test
    void relationshipsLoadLevelByLevel() {
        assertNotNull(as.getRelationLoader().relationTree(), "the model would allow one query");
        assertFalse(as.loadsRelationshipsInOneQuery());
        assertFalse(reactiveAs.loadsRelationshipsInOneQuery());

        try (Session s = driver.session()) {
            s.run("CREATE (a:TreeA {id: 'a', name: 'a'})-[:HAS]->(b:TreeB {id: 'b'})-[:HAS]->(c:TreeC {id: 'c'}), "
                    + "(b)-[:DEEP]->(d:TreeD {id: 'd'})-[:HAS]->(:TreeE {id: 'e'}), (c)-[:HAS]->(d), "
                    + "(c)-[:POINTS]->(a), (a)-[:LINKED]->(c)<-[:LINKED]-(a)").consume();
        }
        TreeA a = as.findById("a");
        TreeA reactive = reactiveAs.findById("a").await().indefinitely();
        for (TreeA loaded : List.of(a, reactive)) {
            assertEquals("b", loaded.getBs().getFirst().getId());
            assertEquals("e", loaded.getBs().getFirst().getD().getEs().getFirst().getId(), "D at depth 2 is expanded");
            assertEquals(1, loaded.getCs().size(), "the undirected relationship, both directions, once");
            assertEquals("e", loaded.getCs().iterator().next().getDs().getFirst().getEs().getFirst().getId(),
                    "C is expanded at depth 1");
            assertEquals(null, loaded.getBs().getFirst().getCs().getFirst().getDs(),
                    "and not again at depth 2, below B");
            assertEquals("c", loaded.getPointedBy().getId());
        }
    }
}
