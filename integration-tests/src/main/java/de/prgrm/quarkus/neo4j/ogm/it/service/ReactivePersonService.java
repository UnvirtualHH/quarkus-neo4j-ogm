package de.prgrm.quarkus.neo4j.ogm.it.service;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import de.prgrm.quarkus.neo4j.ogm.it.model.Person;
import de.prgrm.quarkus.neo4j.ogm.it.model.PersonBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager;
import io.smallrye.mutiny.Uni;

/**
 * Reactive service layer to test {@link ReactiveTransactionManager#inTransaction}.
 */
@ApplicationScoped
public class ReactivePersonService {

    @Inject
    PersonBaseReactiveRepository personRepository;

    @Inject
    ReactiveTransactionManager txManager;

    public Uni<Void> createTwoPeople(Person a, Person b) {
        return txManager.inTransaction(ctx -> personRepository.create(ctx, a)
                .chain(x -> personRepository.create(ctx, b))
                .replaceWithVoid());
    }

    public Uni<Void> createWithError(Person c, Person d) {
        return txManager.inTransaction(ctx -> personRepository.create(ctx, c)
                .chain(x -> personRepository.create(ctx, d))
                .chain(x -> Uni.createFrom().<Void> failure(new RuntimeException("Simulated failure"))));
    }
}
