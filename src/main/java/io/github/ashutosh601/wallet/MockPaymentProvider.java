package io.github.ashutosh601.wallet;

import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local-only provider simulator. It never contacts a network or handles credentials. */
@Component
public class MockPaymentProvider {
    private final JdbcTemplate jdbc;
    public MockPaymentProvider(JdbcTemplate jdbc){this.jdbc=jdbc;}

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public String startPayment(UUID attemptId, Outcome outcome) {
        String reference = "mock-pay-" + attemptId;
        jdbc.update("INSERT INTO mock_provider_operations(provider_reference,operation_type,outcome) VALUES (?,'PAYMENT',?) ON CONFLICT(provider_reference) DO NOTHING",
                reference,outcome.name());
        assertOutcome(reference,"PAYMENT",outcome);
        return reference;
    }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public String startRefund(UUID refundId, Outcome outcome) {
        String reference = "mock-refund-" + refundId;
        jdbc.update("INSERT INTO mock_provider_operations(provider_reference,operation_type,outcome) VALUES (?,'REFUND',?) ON CONFLICT(provider_reference) DO NOTHING",
                reference,outcome.name());
        assertOutcome(reference,"REFUND",outcome);
        return reference;
    }

    /** Simulates the remote provider accepting an operation before the local ACID transaction fails. */
    public void failNextLocalPersistenceAfterProviderSuccess(){failNextLocalPersistence.set(true);}
    public void afterProviderAccepted(){if(failNextLocalPersistence.compareAndSet(true,false))throw new SimulatedLocalPersistenceFailure();}
    private final AtomicBoolean failNextLocalPersistence=new AtomicBoolean();
    private void assertOutcome(String reference,String type,Outcome requested){
        Outcome existing=lookup(reference,type);
        if(existing!=requested)throw new IllegalStateException("Provider reference was already used with a different outcome");
    }

    public Outcome lookupPayment(String reference) { return lookup(reference,"PAYMENT"); }
    public Outcome lookupRefund(String reference) { return lookup(reference,"REFUND"); }
    @Transactional public void resolvePayment(String reference, Outcome outcome) { resolve(reference,"PAYMENT",outcome); }
    @Transactional public void resolveRefund(String reference, Outcome outcome) { resolve(reference,"REFUND",outcome); }

    private Outcome lookup(String reference,String type){
        return jdbc.query("SELECT outcome FROM mock_provider_operations WHERE provider_reference=? AND operation_type=?",
                rs->rs.next()?Outcome.valueOf(rs.getString(1)):Outcome.TIMEOUT,reference,type);
    }
    private void resolve(String reference,String type,Outcome outcome){
        if(jdbc.update("UPDATE mock_provider_operations SET outcome=?,updated_at=CURRENT_TIMESTAMP WHERE provider_reference=? AND operation_type=?",
                outcome.name(),reference,type)==0)throw new IllegalArgumentException("Mock provider operation was not found");
    }

    public enum Outcome { SUCCESS, FAILURE, TIMEOUT }
    public static class SimulatedLocalPersistenceFailure extends RuntimeException {
        public SimulatedLocalPersistenceFailure(){super("Injected local database failure after simulated provider acceptance");}
    }
}
