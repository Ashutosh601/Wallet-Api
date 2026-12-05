package com.example.wallet;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.UUID;

/** Local-only provider simulator. It never contacts a network or handles credentials. */
@Component
public class MockPaymentProvider {
    private final ConcurrentMap<String, Outcome> paymentOutcomes = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Outcome> refundOutcomes = new ConcurrentHashMap<>();

    public String startPayment(UUID attemptId, Outcome outcome) {
        String reference = "mock-pay-" + attemptId;
        paymentOutcomes.put(reference, outcome);
        return reference;
    }

    public String startRefund(UUID refundId, Outcome outcome) {
        String reference = "mock-refund-" + refundId;
        refundOutcomes.put(reference, outcome);
        return reference;
    }

    public Outcome lookupPayment(String reference) { return paymentOutcomes.getOrDefault(reference, Outcome.TIMEOUT); }
    public Outcome lookupRefund(String reference) { return refundOutcomes.getOrDefault(reference, Outcome.TIMEOUT); }
    public void resolvePayment(String reference, Outcome outcome) { paymentOutcomes.put(reference, outcome); }
    public void resolveRefund(String reference, Outcome outcome) { refundOutcomes.put(reference, outcome); }

    public enum Outcome { SUCCESS, FAILURE, TIMEOUT }
}
