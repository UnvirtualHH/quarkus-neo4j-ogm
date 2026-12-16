package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.util.concurrent.atomic.AtomicBoolean;

import org.neo4j.driver.exceptions.TransientException;

import de.prgrm.quarkus.neo4j.ogm.runtime.converter.AttributeConverter;

/**
 * Test converter that throws a retryable {@link TransientException} once for the value {@link #TRIGGER},
 * simulating a transient failure (e.g. a deadlock or leader switch) in the middle of a transaction.
 */
public class FailOnceConverter implements AttributeConverter<String, String> {

    public static final String TRIGGER = "fail-once";

    private static final AtomicBoolean FAIL_ON_WRITE = new AtomicBoolean();
    private static final AtomicBoolean FAIL_ON_READ = new AtomicBoolean();

    public static void failNextWrite() {
        FAIL_ON_WRITE.set(true);
    }

    public static void failNextRead() {
        FAIL_ON_READ.set(true);
    }

    public static void disarm() {
        FAIL_ON_WRITE.set(false);
        FAIL_ON_READ.set(false);
    }

    /**
     * @return {@code true} if an armed failure is still pending (i.e. it was never triggered)
     */
    public static boolean pending() {
        return FAIL_ON_WRITE.get() || FAIL_ON_READ.get();
    }

    @Override
    public String toGraphProperty(String value) {
        if (TRIGGER.equals(value) && FAIL_ON_WRITE.compareAndSet(true, false)) {
            throw new TransientException("Neo.TransientError.Transaction.DeadlockDetected", "simulated (write)");
        }
        return value;
    }

    @Override
    public String toEntityAttribute(String value) {
        if (TRIGGER.equals(value) && FAIL_ON_READ.compareAndSet(true, false)) {
            throw new TransientException("Neo.TransientError.Transaction.DeadlockDetected", "simulated (read)");
        }
        return value;
    }
}
