package de.prgrm.quarkus.neo4j.ogm.test;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import de.prgrm.quarkus.neo4j.ogm.runtime.tx.TransactionManager;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.Transactional;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * With a JTA extension present (as in every application using Hibernate ORM), both this extension's
 * {@code @Transactional} and {@code jakarta.transaction.Transactional} must open a Neo4j transaction
 * scope. Previously a single interceptor carried both bindings, and CDI applies an interceptor only to
 * methods carrying all of its bindings: with JTA present, neither annotation worked.
 * <p>
 * The scope is begun lazily, so no Neo4j server is needed here.
 */
public class TransactionalBindingWithJtaTest {

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(OwnAnnotationService.class, JtaAnnotationService.class))
            .overrideConfigKey("quarkus.neo4j.devservices.enabled", "false")
            .overrideConfigKey("quarkus.transaction-manager.object-store.directory", "target/ObjectStore");

    @Inject
    OwnAnnotationService own;

    @Inject
    JtaAnnotationService jta;

    @Inject
    TransactionManager txManager;

    @Test
    void ownAnnotationOpensScope() {
        assertTrue(own.scopeActive());
        assertFalse(txManager.isTransactionActive(), "scope is closed after the method");
    }

    @Test
    void jakartaAnnotationOpensScope() {
        assertTrue(jta.scopeActive());
        assertFalse(txManager.isTransactionActive(), "scope is closed after the method");
    }

    @Test
    void transactionIsBegunLazily() {
        assertFalse(own.transactionStarted(), "no Neo4j transaction without a repository operation");
        assertFalse(jta.transactionStarted(), "no Neo4j transaction without a repository operation");
    }

    @ApplicationScoped
    public static class OwnAnnotationService {

        @Inject
        TransactionManager txManager;

        @Transactional
        public boolean scopeActive() {
            return txManager.isTransactionActive();
        }

        @Transactional
        public boolean transactionStarted() {
            return txManager.isTransactionStarted();
        }
    }

    @ApplicationScoped
    public static class JtaAnnotationService {

        @Inject
        TransactionManager txManager;

        @jakarta.transaction.Transactional
        public boolean scopeActive() {
            return txManager.isTransactionActive();
        }

        @jakarta.transaction.Transactional
        public boolean transactionStarted() {
            return txManager.isTransactionStarted();
        }
    }
}
