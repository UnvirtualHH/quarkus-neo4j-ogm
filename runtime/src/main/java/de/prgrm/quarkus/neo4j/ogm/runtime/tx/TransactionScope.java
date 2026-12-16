package de.prgrm.quarkus.neo4j.ogm.runtime.tx;

import jakarta.interceptor.InvocationContext;

/**
 * Transaction boundary shared by {@link TransactionalInterceptor} and {@link JtaTransactionalInterceptor}.
 * <ul>
 * <li>The Neo4j transaction is begun lazily, by the first repository operation; a method that never
 * touches Neo4j opens no session.</li>
 * <li>Nested transactional methods join the outermost one.</li>
 * <li>It is committed when the outermost method returns and rolled back when it throws any exception,
 * checked exceptions included.</li>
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
        } catch (Exception e) {
            if (outermost) {
                txManager.rollbackAndClose();
            }
            throw e;
        }
        if (outermost) {
            txManager.commitAndClose();
        }
        return result;
    }
}
