package de.prgrm.quarkus.neo4j.ogm.runtime.tx;

import jakarta.interceptor.InvocationContext;

/**
 * Transaction boundary shared by {@link TransactionalInterceptor} and {@link JtaTransactionalInterceptor}.
 * <ul>
 * <li>The Neo4j transaction is begun lazily, by the first repository operation; a method that never
 * touches Neo4j opens no session.</li>
 * <li>Nested transactional methods join the outermost one.</li>
 * <li>It is committed when the outermost method returns and rolled back when it throws any exception,
 * checked exceptions and errors included.</li>
 * </ul>
 */
final class TransactionScope {

    private TransactionScope() {
    }

    static Object proceed(TransactionManager txManager, InvocationContext ctx) throws Exception {
        boolean outermost = !txManager.isTransactionActive();
        if (outermost) {
            txManager.beginScope();
        }

        Object result;
        try {
            result = ctx.proceed();
        } catch (Throwable t) {
            // Throwable, not Exception: after an Error (StackOverflowError, OutOfMemoryError, ...) the
            // transaction must not stay bound to the pooled thread, or later requests on it would join it.
            if (outermost) {
                txManager.rollbackAndClose();
            }
            throw t;
        }
        if (outermost) {
            txManager.commitAndClose();
        }
        return result;
    }
}
