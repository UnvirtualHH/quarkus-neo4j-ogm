package de.prgrm.quarkus.neo4j.ogm.runtime.config;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * Configuration of the Neo4j OGM extension.
 */
@ConfigMapping(prefix = "quarkus.neo4j-ogm")
@ConfigRoot(phase = ConfigPhase.RUN_TIME)
public interface Neo4jOgmConfig {

    /**
     * Whether to create a unique constraint on the {@code @NodeId} property of every {@code @NodeEntity} at
     * startup ({@code CREATE CONSTRAINT ... IF NOT EXISTS}).
     * <p>
     * The constraint guarantees that two nodes with the same label never share an id, also when they are
     * created concurrently, and its backing index makes every lookup by id (find, update, delete,
     * relationship loading) an index seek instead of a label scan.
     * <p>
     * Existing constraints are left as they are. Startup fails if a constraint cannot be created, e.g. because
     * the database already contains duplicate ids or the user lacks the privilege to change the schema; disable
     * this option if the schema is managed elsewhere (e.g. by migrations).
     * <p>
     * The constraints are named {@code <label>.<property>_unique}.
     */
    @WithDefault("true")
    boolean createIdConstraints();

    /**
     * Whether relationships load in one query with their entities where the model allows it (the types reachable
     * through the relationships form no cycle): {@code findById}, {@code findAll} and the paged finds then need one
     * query, a query of your own one more. Disabled, relationships load level by level, one query per traversal
     * depth; both load the same.
     * <p>
     * The single query returns an entity reached on several paths once per path, the level-by-level queries once
     * per depth: if many loaded entities share large related subgraphs (e.g. a {@code findAll} of thousands of
     * entities that all reach the same deep graph), loading level by level can be faster.
     */
    @WithDefault("true")
    boolean loadRelationshipsInOneQuery();
}
