package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.util.List;

/**
 * Projection with a primitive component that may be NULL, an enum component and a list component.
 */
public record ShowcaseView(String id, int count, boolean flag, ShowcaseLevel level, List<String> tags) {
}
