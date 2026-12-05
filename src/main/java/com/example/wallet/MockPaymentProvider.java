package com.example.wallet;

import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** Local-only provider simulator. It never contacts a network or handles credentials. */
@Component
public class MockPaymentProvider {
    private final JdbcTemplate jdbc;
    public MockPaymentProvider(JdbcTemplate jdbc){this.jdbc=jdbc;}

    @Transactional
    public String startPayment(UUID attemptId, Outcome outcome) {
        String reference = "mock-pay-" + attemptId;
        jdbc.update("INSERT INTO mock_provider_operations(provider_reference,operation_type,outcome) VALUES (?,'PAYMENT',?)",
                reference,outcome.name());
        return reference;
    }

    @Transactional
    public String startRefund(UUID refundId, Outcome outcome) {
        String reference = "mock-refund-" + refundId;
        jdbc.update("INSERT INTO mock_provider_operations(provider_reference,operation_type,outcome) VALUES (?,'REFUND',?)",
                reference,outcome.name());
        return reference;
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
}
