package de.prgrm.quarkus.neo4j.ogm.runtime.tx;

import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

/**
 * Runs methods annotated with {@code jakarta.transaction.Transactional} in one Neo4j transaction, so that
 * applications can use the standard annotation; see {@link TransactionScope} for the semantics.
 *
 * <p>
 * Only the default {@code TxType.REQUIRED} is handled ({@code value} is a binding member of the
 * annotation); {@code rollbackOn} / {@code dontRollbackOn} are not evaluated: the Neo4j transaction is
 * rolled back on any exception. In an application that also uses JTA (e.g. Hibernate ORM), the JTA
 * transaction and the Neo4j transaction are independent; the Neo4j transaction is only begun when the
 * method uses Neo4j.
 */
@Interceptor
@jakarta.transaction.Transactional
@Priority(Interceptor.Priority.APPLICATION + 10)
public class JtaTransactionalInterceptor {

    @Inject
    TransactionManager txManager;

    @AroundInvoke
    public Object manageTransaction(InvocationContext ctx) throws Exception {
        return TransactionScope.proceed(txManager, ctx);
    }
}
