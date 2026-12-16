package de.prgrm.quarkus.neo4j.ogm.runtime.tx;

import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.logging.Logger;
import org.neo4j.driver.*;

@ApplicationScoped
public class TransactionManager {

    private static final Logger LOG = Logger.getLogger(TransactionManager.class);
    private static final ThreadLocal<Transaction> CURRENT_TX = new ThreadLocal<>();
    private static final ThreadLocal<Session> CURRENT_SESSION = new ThreadLocal<>();
    /** Set while a transaction scope (e.g. a {@code @Transactional} method) is active on this thread. */
    private static final ThreadLocal<Boolean> SCOPE = new ThreadLocal<>();

    private final Driver driver;

    public TransactionManager(Driver driver) {
        this.driver = driver;
    }

    /**
     * Returns the current transaction, or creates a new one in WRITE mode.
     */
    public Transaction getOrCreateTransaction() {
        return getOrCreateTransaction(AccessMode.WRITE);
    }

    /**
     * Returns the current transaction, or creates a new one with the given access mode.
     */
    public Transaction getOrCreateTransaction(AccessMode mode) {
        Transaction tx = CURRENT_TX.get();
        if (tx == null) {
            Session session = driver.session(Neo4jSessions.config(driver, mode));
            tx = session.beginTransaction();
            CURRENT_SESSION.set(session);
            CURRENT_TX.set(tx);
            log("BEGIN", mode);
        }
        return tx;
    }

    /**
     * Starts a transaction scope on this thread without opening a session. The transaction is begun
     * lazily by the first {@link #getOrCreateTransaction()} (i.e. the first repository operation), so a
     * transactional method that never touches Neo4j costs nothing. End the scope with
     * {@link #commitAndClose()} or {@link #rollbackAndClose()}.
     */
    public void beginScope() {
        SCOPE.set(Boolean.TRUE);
        log("SCOPE BEGIN");
    }

    /**
     * Whether repository operations on this thread join a surrounding transaction: a transaction scope is
     * active (its transaction may not have been begun yet) or a transaction is open.
     */
    public boolean isTransactionActive() {
        return Boolean.TRUE.equals(SCOPE.get()) || isTransactionStarted();
    }

    /**
     * Whether a transaction has actually been begun on this thread.
     */
    public boolean isTransactionStarted() {
        Transaction tx = CURRENT_TX.get();
        return tx != null && tx.isOpen();
    }

    public void commitAndClose() {
        Transaction tx = CURRENT_TX.get();
        Session session = CURRENT_SESSION.get();

        try {
            if (tx != null && tx.isOpen()) {
                tx.commit();
                log("COMMIT");
            }
        } catch (Exception e) {
            log("COMMIT FAILED → rolling back", e);
            safeRollback(tx);
            throw e;
        } finally {
            cleanup(session);
        }
    }

    public void rollbackAndClose() {
        Transaction tx = CURRENT_TX.get();
        Session session = CURRENT_SESSION.get();

        try {
            safeRollback(tx);
        } finally {
            cleanup(session);
        }
    }

    private void safeRollback(Transaction tx) {
        if (tx != null && tx.isOpen()) {
            try {
                tx.rollback();
                log("ROLLBACK");
            } catch (Exception e) {
                log("ROLLBACK FAILED", e);
            }
        }
    }

    private void cleanup(Session session) {
        Transaction tx = CURRENT_TX.get();

        try {
            // Always remove ThreadLocal first to prevent memory leaks
            CURRENT_TX.remove();
            CURRENT_SESSION.remove();
            SCOPE.remove();

            try {
                if (tx != null && tx.isOpen()) {
                    log("WARNING: TX still open during cleanup");
                    tx.close();
                }
            } catch (Exception e) {
                log("TX CLOSE FAILED", e);
            }

            try {
                if (session != null && session.isOpen()) {
                    session.close();
                    log("SESSION CLOSED");
                }
            } catch (Exception e) {
                log("SESSION CLOSE FAILED", e);
            }
        } catch (Exception e) {
            // Ensure ThreadLocal is cleaned even if remove() fails
            try {
                CURRENT_TX.remove();
                CURRENT_SESSION.remove();
                SCOPE.remove();
            } catch (Exception ignored) {
            }
            throw e;
        }
    }

    private void log(String msg) {
        if (LOG.isDebugEnabled()) {
            LOG.debugf("[TX] %s (Thread: %s)", msg, Thread.currentThread().getName());
        }
    }

    private void log(String msg, Object detail) {
        if (LOG.isDebugEnabled()) {
            LOG.debugf("[TX] %s %s (Thread: %s)", msg, detail, Thread.currentThread().getName());
        }
    }

    /** The failure only as its type: driver messages may contain query data. */
    private void log(String msg, Throwable failure) {
        if (LOG.isDebugEnabled()) {
            LOG.debugf("[TX] %s: %s (Thread: %s)", msg, failure.getClass().getName(), Thread.currentThread().getName());
        }
    }
}
