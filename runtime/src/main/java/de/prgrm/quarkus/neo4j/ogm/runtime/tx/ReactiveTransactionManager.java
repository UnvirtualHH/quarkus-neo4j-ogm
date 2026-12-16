package de.prgrm.quarkus.neo4j.ogm.runtime.tx;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.logging.Logger;
import org.neo4j.driver.Driver;
import org.neo4j.driver.reactive.ReactiveSession;
import org.neo4j.driver.reactive.ReactiveTransaction;

import io.smallrye.mutiny.Uni;

/**
 * Explicit transactions for the reactive repositories.
 *
 * <p>
 * Mutiny has no thread-bound context, so a reactive transaction is passed explicitly: every
 * {@code ReactiveRepository} method has an overload taking the {@link ReactiveTxContext}. Use
 * {@link #inTransaction(Function)}, which commits, rolls back and closes for you:
 *
 * <pre>{@code
 * Uni<Void> result = txManager.inTransaction(ctx -> repo.create(ctx, a)
 *         .chain(() -> repo.create(ctx, b))
 *         .replaceWithVoid());
 * }</pre>
 *
 * Operations without a context run in a transaction of their own.
 */
@ApplicationScoped
public class ReactiveTransactionManager {

    private static final Logger LOG = Logger.getLogger(ReactiveTransactionManager.class);

    private final Driver driver;

    public ReactiveTransactionManager(Driver driver) {
        this.driver = driver;
    }

    /**
     * Runs the work in a new write transaction: commits when its {@link Uni} emits an item, rolls back when it
     * fails or is cancelled, and closes the session in every case. Nothing happens before subscription. The
     * work is not retried: a transient failure is reported as failure.
     *
     * @param work the work; must use the given context for every repository call that belongs to the
     *        transaction
     * @return the item of the work, emitted after the commit succeeded
     */
    public <T> Uni<T> inTransaction(Function<ReactiveTxContext, Uni<T>> work) {
        return begin().chain(ctx -> Uni.createFrom().deferred(() -> work.apply(ctx))
                .onItemOrFailure().transformToUni((item, failure) -> failure == null
                        ? commit(ctx).replaceWith(item)
                        : rollback(ctx).onItemOrFailure().transformToUni((ignored, e) -> Uni.createFrom().<T> failure(failure)))
                .onCancellation().call(() -> rollback(ctx)));
    }

    /**
     * Begins a write transaction. The caller must {@link #commit(ReactiveTxContext) commit} or
     * {@link #rollback(ReactiveTxContext) roll back} it; prefer {@link #inTransaction(Function)}.
     */
    public Uni<ReactiveTxContext> begin() {
        return Uni.createFrom().deferred(() -> {
            ReactiveSession session = driver.session(ReactiveSession.class, Neo4jSessions.write(driver));
            return Uni.createFrom().publisher(session.beginTransaction())
                    .map(tx -> new ReactiveTxContext(UUID.randomUUID(), session, tx, true))
                    .onFailure().call(() -> closeQuietly(session));
        });
    }

    /**
     * Commits and closes the transaction. The session is closed also if the commit fails; the failure is
     * propagated. Has no effect if the transaction was already finished.
     */
    public Uni<Void> commit(ReactiveTxContext ctx) {
        if (ctx == null || !ctx.isOwner() || !ctx.finished.compareAndSet(false, true)) {
            return Uni.createFrom().voidItem();
        }
        return Uni.createFrom().publisher(ctx.tx.commit())
                .replaceWithVoid()
                .onItemOrFailure().call((ignored, failure) -> closeQuietly(ctx.session));
    }

    /**
     * Rolls back and closes the transaction. Never fails: a failing rollback is logged, the session is closed
     * in any case. Has no effect if the transaction was already finished.
     */
    public Uni<Void> rollback(ReactiveTxContext ctx) {
        if (ctx == null || !ctx.isOwner() || !ctx.finished.compareAndSet(false, true)) {
            return Uni.createFrom().voidItem();
        }
        return Uni.createFrom().publisher(ctx.tx.rollback())
                .replaceWithVoid()
                .onFailure().invoke(t -> LOG.debug("Rollback of a reactive transaction failed", t))
                .onFailure().recoverWithNull()
                .call(() -> closeQuietly(ctx.session));
    }

    private Uni<Void> closeQuietly(ReactiveSession session) {
        return Uni.createFrom().publisher(session.close())
                .replaceWithVoid()
                .onFailure().invoke(t -> LOG.debug("Closing a reactive session failed", t))
                .onFailure().recoverWithNull();
    }

    // ----------------------------------------------------
    // Context object
    // ----------------------------------------------------
    public static class ReactiveTxContext {
        private final UUID id;
        final ReactiveSession session;
        final ReactiveTransaction tx;
        private final boolean owner;
        final AtomicBoolean finished = new AtomicBoolean();

        public ReactiveTxContext(UUID id, ReactiveSession session, ReactiveTransaction tx, boolean owner) {
            this.id = id;
            this.session = session;
            this.tx = tx;
            this.owner = owner;
        }

        public UUID getId() {
            return id;
        }

        public boolean isOwner() {
            return owner;
        }

        public ReactiveTransaction getTx() {
            return tx;
        }

        public ReactiveSession getSession() {
            return session;
        }
    }
}
