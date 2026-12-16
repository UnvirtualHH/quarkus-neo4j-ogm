package de.prgrm.quarkus.neo4j.ogm.it.service;

import java.util.function.LongSupplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import de.prgrm.quarkus.neo4j.ogm.it.model.Person;
import de.prgrm.quarkus.neo4j.ogm.it.model.PersonBaseRepository;

/**
 * Service using {@code jakarta.transaction.Transactional} (as in applications that also use JPA).
 */
@ApplicationScoped
public class JtaAnnotatedService {

    @Inject
    PersonBaseRepository repository;

    /**
     * Does not touch Neo4j; returns what the probe observes while the method runs.
     */
    @Transactional
    public long withoutNeo4j(LongSupplier probe) {
        return probe.getAsLong();
    }

    @Transactional
    public void createBoth(Person first, Person second) {
        repository.create(first);
        repository.create(second);
    }

    @Transactional
    public void createBothThenFail(Person first, Person second) {
        repository.create(first);
        repository.create(second);
        throw new IllegalStateException("fail after both creates");
    }
}
