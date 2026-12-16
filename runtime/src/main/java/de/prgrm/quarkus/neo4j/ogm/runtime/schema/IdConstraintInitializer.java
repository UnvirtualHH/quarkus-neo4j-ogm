package de.prgrm.quarkus.neo4j.ogm.runtime.schema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;

import org.jboss.logging.Logger;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;

import de.prgrm.quarkus.neo4j.ogm.runtime.config.Neo4jOgmConfig;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapper;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.CypherIdentifier;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.Neo4jSessions;
import io.quarkus.arc.All;
import io.quarkus.runtime.StartupEvent;

/**
 * Creates a unique constraint on the id property of every entity at startup, if
 * {@code quarkus.neo4j-ogm.create-id-constraints} is enabled.
 * <p>
 * Labels and id properties come from the generated mappers ({@link EntityMapper#getNodeLabel()},
 * {@link EntityMapper#getNodeIdPropertyName()}); no reflection is involved.
 */
@ApplicationScoped
public class IdConstraintInitializer {

    private static final Logger LOG = Logger.getLogger(IdConstraintInitializer.class);

    @Inject
    Neo4jOgmConfig config;

    @Inject
    Driver driver;

    @Inject
    @All
    List<EntityMapper<?>> mappers;

    /**
     * Runs before application startup observers (default priority), so that they already find the
     * constraints in place.
     */
    void onStart(@Observes @Priority(Interceptor.Priority.LIBRARY_AFTER) StartupEvent event) {
        if (config.createIdConstraints()) {
            createConstraints();
        }
    }

    /**
     * Creates the missing constraints and returns the statements that were run.
     */
    public List<String> createConstraints() {
        List<String> statements = List.copyOf(statements(mappers).values());
        try (Session session = driver.session(Neo4jSessions.write(driver))) {
            for (String statement : statements) {
                // Schema commands must not share a transaction with other statements: one managed
                // transaction per constraint, retried on transient errors (e.g. a leader switch).
                session.executeWriteWithoutResult(tx -> tx.run(statement).consume());
                LOG.debugf("Ensured constraint: %s", statement);
            }
        } catch (RuntimeException e) {
            throw new IllegalStateException("Could not create the unique constraints on the entity ids "
                    + "(quarkus.neo4j-ogm.create-id-constraints). Duplicate ids in the database or a missing "
                    + "schema privilege are the usual causes.", e);
        }
        LOG.infof("Ensured %d unique id constraint(s)", statements.size());
        return statements;
    }

    /**
     * One statement per distinct label and id property, in mapper order.
     */
    static Map<String, String> statements(List<EntityMapper<?>> mappers) {
        Map<String, String> statements = new LinkedHashMap<>();
        for (EntityMapper<?> mapper : mappers) {
            String label = mapper.getNodeLabel();
            if (label == null) {
                continue; // not a node entity (or a hand-written mapper)
            }
            String property = mapper.getNodeIdPropertyName();
            CypherIdentifier.requireValidIdentifier(label);
            CypherIdentifier.requireValidIdentifier(property);
            // '.' cannot occur in a label or property, so the name is unique per label and property
            String name = label + "." + property + "_unique";
            statements.putIfAbsent(label + ":" + property,
                    "CREATE CONSTRAINT `" + name + "` IF NOT EXISTS FOR (n:`" + label + "`) REQUIRE n.`" + property
                            + "` IS UNIQUE");
        }
        return statements;
    }
}
