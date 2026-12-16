package de.prgrm.quarkus.neo4j.ogm.runtime.tx;

import org.neo4j.driver.AccessMode;
import org.neo4j.driver.Driver;
import org.neo4j.driver.SessionConfig;

/**
 * Session configuration shared by all repositories and transaction managers.
 *
 * <p>
 * Every session uses the driver's shared bookmark manager. Reads run with {@link AccessMode#READ} and may
 * be routed to followers/read replicas in a cluster; the shared bookmarks make sure such a read still
 * sees every write committed before by this application (causal consistency, "read your own writes").
 * The bookmark manager is the one the driver uses for {@code Driver#executableQuery}, so application code
 * using that API takes part in the same causal chain.
 */
public final class Neo4jSessions {

    private Neo4jSessions() {
    }

    /**
     * Configuration for a session that only reads.
     */
    public static SessionConfig read(Driver driver) {
        return config(driver, AccessMode.READ);
    }

    /**
     * Configuration for a session that writes.
     */
    public static SessionConfig write(Driver driver) {
        return config(driver, AccessMode.WRITE);
    }

    /**
     * Configuration for a session with the given access mode.
     */
    public static SessionConfig config(Driver driver, AccessMode mode) {
        return SessionConfig.builder()
                .withDefaultAccessMode(mode)
                .withBookmarkManager(driver.executableQueryBookmarkManager())
                .build();
    }
}
