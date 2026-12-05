package io.github.ashutosh601.wallet;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class FinancialMetrics {
    private final MeterRegistry registry;
    public FinancialMetrics(MeterRegistry registry){this.registry=registry;}
    public void transactionPosted(String type,long amountPaise){
        Runnable record=()->{
        registry.counter("wallet.financial.transactions", "type", type).increment();
        registry.summary("wallet.financial.amount.paise", "type", type).record(amountPaise);
        };
        if(TransactionSynchronizationManager.isSynchronizationActive())TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){record.run();}
        });else record.run();
    }
    public void webhookHandled(String outcome){
        Runnable record=()->registry.counter("wallet.webhooks.processed","outcome",outcome).increment();
        if(TransactionSynchronizationManager.isSynchronizationActive())TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){record.run();}
        });else record.run();
    }
}
