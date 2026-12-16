package de.prgrm.quarkus.neo4j.ogm.runtime.tx;

import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

/**
 * Runs methods annotated with this extension's {@link Transactional} in one Neo4j transaction; see
 * {@link TransactionScope} for the semantics.
 *
 * <p>
 * Bound to a single annotation on purpose: an interceptor with several bindings only applies to methods
 * carrying all of them. {@code jakarta.transaction.Transactional} is handled by
 * {@link JtaTransactionalInterceptor}.
 */
@Interceptor
@Transactional
@Priority(Interceptor.Priority.APPLICATION + 10)
public class TransactionalInterceptor {

    @Inject
    TransactionManager txManager;

    @AroundInvoke
    public Object manageTransaction(InvocationContext ctx) throws Exception {
        return TransactionScope.proceed(txManager, ctx);
    }
}
